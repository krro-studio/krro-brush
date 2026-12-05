package top.kzre.krro.brush;

import top.kzre.colorutils.blend.Blend;
import top.kzre.colorutils.color.RGB;
import top.kzre.krro.util.pool.*;
import top.kzre.krro.util.tile.Canvas;
import top.kzre.krro.util.tile.TiledCanvas;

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
    private final TiledCanvas strokeCanvas;

    private WashDabStamper(
            Canvas canvas,
            PixelBlock dab,
            int cx, int cy,
            float[] fgColor,
            String blendMode,
            float opacity,
            float flow,
            PixelPostprocessor postProcessor,
            Long tile,
            boolean antiAlias,
            TiledCanvas strokeCanvas) {
        super(canvas, dab, cx, cy, fgColor, blendMode, opacity, flow, postProcessor, tile, antiAlias);
        this.strokeCanvas = strokeCanvas;
    }

    public static Canvas createStrokeCanvas(int tileSize) {
        return new TiledCanvas(tileSize, EMPTY_PIXEL);
    }

    protected void doStamp() {
        final int maskW = dab.width;
        final int maskH = dab.height;
        final float[] maskData = dab.data;
        final int halfW = dab.getHalfW();
        final int halfH = dab.getHalfH();

        final int minX = bounds.minX, minY = bounds.minY;
        final int maxX = bounds.maxX + 1, maxY = bounds.maxY + 1;


        float[] tileData = strokeCanvas.ensureTile(tile).getPixelsForWrite();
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

                accumulateStrokePixel(tileData, canvasX - minX, canvasY - minY, coverage);
            }
        }
    }

    /**
     * Alpha Darken 累积到临时层：alpha 取 max，颜色直接用前景色。
     * 不在此处应用 postProcessor / opacity。
     *
     * @param coverage 本 dab 在该像素的覆盖度（已乘 flow）
     */
    private void accumulateStrokePixel(float[] tileData,
                                       int localX, int localY, float coverage) {
        if (coverage <= 0f) return;
        int pixelBase = TiledCanvas.offset(localX, localY, tileSize, 4);
        if (coverage <=
                tileData[pixelBase + 3]) {
            return; // 已被本笔触更高覆盖度的 dab 占据，阻止加深
        }

        tileData[pixelBase] = fgColor[0];
        tileData[pixelBase + 1] = fgColor[1];
        tileData[pixelBase + 2] = fgColor[2];
        tileData[pixelBase + 3] = coverage;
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
    public void compositeStrokeToCanvas() {
        Set<Long> strokeTiles = strokeCanvas.getTiles();
        if (strokeTiles.isEmpty()) {
            return ;
        }

        final int minX = bounds.minX, minY = bounds.minY;
        final int maxX = bounds.maxX + 1, maxY = bounds.maxY + 1;

        float[] strokePixel = poolf4.acquire();
        float[] backdrop = poolf4.acquire();
        float[] source = poolf4.acquire();
        float[] blended = poolf4.acquire();

        final float baseAlpha = RGB.alpha(fgColor);
        final boolean isNormal = Blend.NORMAL.equals(blendMode);

        try {
            for (int y = minY; y < maxY; y++) {
                for (int x = minX; x < maxX; x++) {
                    strokeCanvas.getPixel(x, y, strokePixel);
                    // 修正：alpha 需要乘 baseAlpha，否则半透明颜色在 Wash 下会失真
                    float a = strokePixel[3] * opacity * baseAlpha;
                    if (a <= 0f) continue;

                    canvas.getPixel(x, y, backdrop);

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
                        canvas.setPixel(x, y, blended);
                    } else {
                        RGB.withAlpha(fgColor, a, source);
                        Blend.blendWithAlpha(blendMode, blended, backdrop, source);
                        if (postProcessor != null) {
                            float[] r = postProcessor.process(blended);
                            if (r != blended) System.arraycopy(r, 0, blended, 0, 4);
                        }
                        canvas.setPixel(x, y, blended);
                    }
                }
            }
        } finally {
            poolf4.release(strokePixel);
            poolf4.release(backdrop);
            poolf4.release(source);
            poolf4.release(blended);
        }
    }


    public static Builder builder() {
        return new Builder();
    }

    public static class Builder extends BuilderBase {

        private TiledCanvas strokeCanvas;

        /**
         * Wash 模式必须提供本笔触的临时层（每笔新建，见 createStrokeCanvas）。
         */
        public Builder strokeCanvas(TiledCanvas s) {
            this.strokeCanvas = s;
            return this;
        }

        @Override
        public WashDabStamper doBuild() {
            if (strokeCanvas == null){
                throw new IllegalStateException("Can't build WashDabStamper without canvas");
            }

            return new WashDabStamper(canvas, dab, cx, cy, color, blendMode,
                    opacity, flow, postProcessor, tile, antiAlias, strokeCanvas);
        }
    }
}