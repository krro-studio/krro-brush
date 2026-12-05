package top.kzre.krro.brush;

import top.kzre.colorutils.blend.Blend;
import top.kzre.colorutils.color.RGB;
import top.kzre.krro.util.pool.*;
import top.kzre.krro.util.tile.Canvas;
import top.kzre.krro.util.tile.RandomAccessIterator;
import top.kzre.krro.util.tile.TiledCanvas;

import java.util.HashSet;
import java.util.Set;

public final class WashDabStamper extends AbstractDabStamper {

    private static final FloatsPool poolf4;

    static {
        FloatsHolder fHolder = PoolManagers.floats().getHolder();
        poolf4 = fHolder.getPool(4);
    }

    /**
     * 临时层 / mask 空白像素：RGBA 全 0（透明）。
     */
    private static final float[] EMPTY_PIXEL = RGB.rgba(0, 0, 0, 0);

    /**
     * Wash 模式专用：本笔触的临时 RGBA 层（Alpha Darken 累积）。Build-up 下为 null。
     */
    private final Canvas strokeCanvas;

    private WashDabStamper(
            Canvas canvas,
            PixelBlock dab,
            int cx, int cy,
            float[] fgColor,
            String blendMode,
            float opacity,
            float flow,
            PixelPostprocessor postProcessor,
            Bounds bounds,
            boolean antiAlias,
            Canvas strokeCanvas) {
        super(canvas, dab, cx, cy, fgColor, blendMode, opacity, flow, postProcessor, bounds, antiAlias);
        this.strokeCanvas = strokeCanvas;
    }

    public static Canvas createStrokeCanvas(int tileSize) {
        return new TiledCanvas(tileSize, EMPTY_PIXEL);
    }

    protected Set<Long> doStamp() {
        accumulateDabToStroke();
        return compositeStrokeToCanvas();
    }

    // =====================================================================
    // Wash：dab -> strokeCanvas（Alpha Darken，只处理本次 dab 覆盖到的像素）
    // =====================================================================

    private void accumulateDabToStroke() {
        final int maskW = dab.width;
        final int maskH = dab.height;
        final float[] maskData = dab.data;
        final int halfW = dab.getHalfW();
        final int halfH = dab.getHalfH();

        final int minX = bounds.minX, minY = bounds.minY;
        final int maxX = bounds.maxX + 1, maxY = bounds.maxY + 1;

        RandomAccessIterator strokeIt = strokeCanvas.createRandomAccessIterator(true);

        for (int py = 0; py < maskH; py++) {
            int canvasY = cy - halfH + py;
            if (canvasY < minY || canvasY >= maxY) continue;

            for (int px = 0; px < maskW; px++) {
                int canvasX = cx - halfW + px;
                if (canvasX < minX || canvasX >= maxX) continue;

                float maskAlpha;
                if (!antiAlias) {
                    maskAlpha = maskData[py * maskW + px];
                } else {
                    float m00 = dab.sampleMaskBilinear(px + 0.25f, py + 0.25f);
                    float m10 = dab.sampleMaskBilinear(px + 0.75f, py + 0.25f);
                    float m01 = dab.sampleMaskBilinear(px + 0.25f, py + 0.75f);
                    float m11 = dab.sampleMaskBilinear(px + 0.75f, py + 0.75f);
                    if (m00 <= 0f && m10 <= 0f && m01 <= 0f && m11 <= 0f) {
                        continue;
                    }
                    // 临时层单像素单 alpha，取 4 子采样平均；
                    // fade 梯度已在 dab 生成阶段完成，最终合成不再做 SSAA。
                    maskAlpha = (m00 + m10 + m01 + m11) * 0.25f;
                }
                if (maskAlpha <= 0f) continue;

                // flow 控制累积速度
                float coverage = maskAlpha * flow;
                accumulateStrokePixel(strokeIt, canvasX, canvasY, coverage);
            }
        }
    }

    /**
     * Alpha Darken 累积到临时层：alpha 取 max，颜色直接用前景色。
     * 不在此处应用 postProcessor / opacity。
     *
     * @param coverage 本 dab 在该像素的覆盖度（已乘 flow）
     */
    private void accumulateStrokePixel(RandomAccessIterator strokeIt,
                                       int x, int y, float coverage) {
        if (coverage <= 0f) return;

        strokeIt.moveTo(x, y);
        float[] dst = poolf4.acquire();
        try {
            strokeIt.getPixel(dst);
            if (coverage <= dst[3]) {
                return; // 已被本笔触更高覆盖度的 dab 占据，阻止加深
            }

            float[] out = poolf4.acquire();
            try {
                out[0] = fgColor[0];
                out[1] = fgColor[1];
                out[2] = fgColor[2];
                out[3] = coverage;
                strokeIt.setPixel(out);
            } finally {
                poolf4.release(out);
            }
        } finally {
            poolf4.release(dst);
        }
    }

    // =====================================================================
    // Wash：整个 strokeCanvas -> 干净主画布
    // =====================================================================

    /**
     * 把整个 strokeCanvas 按 opacity 和用户混合模式合成到干净主画布。
     *
     * <p>主画布是本笔触开始前的备份，所以每次都要重新合成整个
     * strokeCanvas，而不是只合成本次 dab 碰到的像素。</p>
     *
     * <p>性能：只遍历 strokeCanvas 的非空 tile，并跳过像素级空白；
     * NORMAL 模式内联 W3C 合成，避免 Blend 内部临时数组分配。</p>
     */
    private Set<Long> compositeStrokeToCanvas() {
        Set<Long> dirty = new HashSet<>();

        Set<Long> strokeTiles = strokeCanvas.getTiles();
        if (strokeTiles.isEmpty()) {
            return dirty;
        }

        final int tileSize = canvas.getTileSize();
        final int bMinX = bounds.minX, bMinY = bounds.minY;
        final int bMaxX = bounds.maxX + 1, bMaxY = bounds.maxY + 1;

        RandomAccessIterator canvasIt = canvas.createRandomAccessIterator(true);

        float[] strokePixel = poolf4.acquire();
        float[] backdrop = poolf4.acquire();
        float[] source = poolf4.acquire();
        float[] blended = poolf4.acquire();

        final float baseAlpha = RGB.alpha(fgColor);
        final boolean isNormal = Blend.NORMAL.equals(blendMode);

        try {
            for (Long tileId : strokeTiles) {
                int tx = TiledCanvas.unpackTx(tileId);
                int ty = TiledCanvas.unpackTy(tileId);
                int x0 = Math.max(TiledCanvas.tileMin(tx, tileSize), bMinX);
                int y0 = Math.max(TiledCanvas.tileMin(ty, tileSize), bMinY);
                int x1 = Math.min(TiledCanvas.tileMax(tx, tileSize) + 1, bMaxX);
                int y1 = Math.min(TiledCanvas.tileMax(ty, tileSize) + 1, bMaxY);
                if (x0 >= x1 || y0 >= y1) continue;

                for (int y = y0; y < y1; y++) {
                    for (int x = x0; x < x1; x++) {
                        strokeCanvas.getPixel(x, y, strokePixel);
                        // 修正：alpha 需要乘 baseAlpha，否则半透明颜色在 Wash 下会失真
                        float a = strokePixel[3] * opacity * baseAlpha;
                        if (a <= 0f) continue;

                        canvasIt.moveTo(x, y);
                        canvasIt.getPixel(backdrop);

                        if (isNormal) {
                            // 内联 W3C 合成：Co = (1-αb)αs·Cs + αb·αs·Cs + (1-αs)αb·Cb
                            // 对 NORMAL 简化为：Co_premul = αs·Cs + (1-αs)αb·Cb
                            float ba = backdrop[3];
                            if (ba <= 0f) {
                                // 透明背景：直接写 straight alpha
                                blended[0] = fgColor[0];
                                blended[1] = fgColor[1];
                                blended[2] = fgColor[2];
                                blended[3] = a;
                            } else {
                                float outA = a + ba * (1f - a);
                                float invOutA = 1f / outA;
                                float k = ba * (1f - a);
                                blended[0] = (fgColor[0] * a + backdrop[0] * k) * invOutA;
                                blended[1] = (fgColor[1] * a + backdrop[1] * k) * invOutA;
                                blended[2] = (fgColor[2] * a + backdrop[2] * k) * invOutA;
                                blended[3] = outA;
                            }
                            if (postProcessor != null) {
                                float[] r = postProcessor.process(blended);
                                if (r != blended) System.arraycopy(r, 0, blended, 0, 4);
                            }
                            canvasIt.setPixel(blended);
                        } else {
                            RGB.withAlpha(fgColor, a, source);
                            Blend.blendWithAlpha(blendMode, blended, backdrop, source);
                            if (postProcessor != null) {
                                float[] r = postProcessor.process(blended);
                                if (r != blended) System.arraycopy(r, 0, blended, 0, 4);
                            }
                            canvasIt.setPixel(blended);
                        }
                    }
                }
                dirty.add(tileId);
            }
        } finally {
            poolf4.release(strokePixel);
            poolf4.release(backdrop);
            poolf4.release(source);
            poolf4.release(blended);
        }

        return dirty;
    }


    public static Builder builder() {
        return new Builder();
    }

    public static class Builder extends BuilderBase {

        private Canvas strokeCanvas;

        /**
         * Wash 模式必须提供本笔触的临时层（每笔新建，见 createStrokeCanvas）。
         */
        public Builder strokeCanvas(Canvas s) {
            this.strokeCanvas = s;
            return this;
        }

        @Override
        public WashDabStamper doBuild() {
            if (strokeCanvas == null){
                throw new IllegalStateException("Can't build WashDabStamper without canvas");
            }

            return new WashDabStamper(canvas, dab, cx, cy, color, blendMode,
                    opacity, flow, postProcessor, bounds, antiAlias, strokeCanvas);
        }
    }
}