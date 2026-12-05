package top.kzre.krro.brush;

import top.kzre.colorutils.blend.Blend;
import top.kzre.colorutils.color.RGB;
import top.kzre.krro.util.math.KMath;
import top.kzre.krro.util.pool.*;
import top.kzre.krro.util.tile.Canvas;
import top.kzre.krro.util.tile.RandomAccessIterator;
import top.kzre.krro.util.tile.TiledCanvas;

import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

public final class DabStamper {

    private static final FloatsPool poolf4;
    private static final IntsPool pooli4;
    static {
        FloatsHolder fHolder = PoolManagers.floats().getHolder();
        poolf4 = fHolder.getPool(4);
        IntsHolder iHolder = PoolManagers.ints().getHolder();
        pooli4 = iHolder.getPool(4);
    }

    /** 临时层 / mask 空白像素：RGBA 全 0（透明）。 */
    private static final float[] EMPTY_PIXEL = RGB.rgba(0, 0, 0, 0);

    private final Canvas canvas;
    private final PixelBlock dab;
    private final int cx;
    private final int cy;
    private final float[] fgColor;
    private final String blendMode;
    /** 笔触整体不透明度，最终合成时乘一次。 */
    private final float opacity;
    /** 每个 dab 的覆盖强度（流量），控制累积速度。 */
    private final float flow;
    private final PixelPostprocessor postProcessor;
    private final Bounds bounds;
    private final boolean antiAlias;
    private final BuildupMode buildupMode;

    /** Wash 模式专用：本笔触的临时 RGBA 层（Alpha Darken 累积）。Build-up 下为 null。 */
    private final Canvas strokeCanvas;

    public static Canvas createStrokeCanvas(int tileSize) {
        return new TiledCanvas(tileSize, EMPTY_PIXEL);
    }

    public DabStamper(Canvas canvas, PixelBlock dab, int cx, int cy,
                      float[] fgColor, String blendMode,
                      float opacity, float flow,
                      PixelPostprocessor postProcessor, Bounds bounds,
                      boolean antiAlias, BuildupMode buildupMode, Canvas strokeCanvas) {
        this.canvas = canvas;
        this.dab = dab;
        this.cx = cx;
        this.cy = cy;
        this.fgColor = fgColor;
        this.blendMode = blendMode;
        this.opacity = opacity;
        this.flow = flow;
        this.postProcessor = postProcessor;
        this.bounds = bounds;
        this.antiAlias = antiAlias;
        this.buildupMode = buildupMode;
        this.strokeCanvas = strokeCanvas;
    }

    // =====================================================================
    // 入口
    // =====================================================================

    /**
     * 打一个 dab。
     *
     * <p>Wash：主画布被视为“笔触开始前的干净备份”，本方法先把 dab 按 flow
     * 累积到 strokeCanvas，再把 <b>整个 strokeCanvas</b> 按 opacity 合成回主画布。
     * 因此主画布上始终是“干净背景 + 整笔累积”的正确结果。</p>
     *
     * <p>Build-up：直接把 dab 混合到主画布（主画布由调用方持久维护）。</p>
     *
     * @return 主画布上被修改的 dirty tile 集合
     */
    public Set<Long> stamp() {
        final int maskW = dab.width;
        final int maskH = dab.height;
        final int halfW = maskW / 2;
        final int halfH = maskH / 2;

        final int minX = bounds.minX, minY = bounds.minY;
        final int maxX = bounds.maxX, maxY = bounds.maxY;

        // AABB 早退
        boolean outOfBounds =
                (cx + halfW + 1 < minX && cy + halfH + 1 < minY)
                        || (cx - halfW - 1 >= maxX && cy - halfH - 1 >= maxY);

        if (buildupMode == BuildupMode.WASH) {
            // 1) 本次 dab 按 flow 累积到临时层
            if (!outOfBounds) {
                accumulateDabToStroke();
            }
            // 2) 整个临时层按 opacity 合成回干净主画布
            return compositeStrokeToCanvas();
        } else {
            if (outOfBounds) {
                return Collections.emptySet();
            }
            // Build-up：直接写主画布
            return stampBuildup();
        }
    }

    // =====================================================================
    // Wash：dab -> strokeCanvas（Alpha Darken，只处理本次 dab 覆盖到的像素）
    // =====================================================================

    private void accumulateDabToStroke() {
        final int maskW = dab.width;
        final int maskH = dab.height;
        final float[] maskData = dab.data;
        final int halfW = maskW / 2;
        final int halfH = maskH / 2;

        final int minX = bounds.minX, minY = bounds.minY;
        final int maxX = bounds.maxX, maxY = bounds.maxY;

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
                    float m00 = sampleMaskBilinear(maskData, maskW, maskH,
                            px + 0.25f, py + 0.25f);
                    float m10 = sampleMaskBilinear(maskData, maskW, maskH,
                            px + 0.75f, py + 0.25f);
                    float m01 = sampleMaskBilinear(maskData, maskW, maskH,
                            px + 0.25f, py + 0.75f);
                    float m11 = sampleMaskBilinear(maskData, maskW, maskH,
                            px + 0.75f, py + 0.75f);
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
        final int bMaxX = bounds.maxX, bMaxY = bounds.maxY;

        RandomAccessIterator canvasIt = canvas.createRandomAccessIterator(true);

        float[] strokePixel = poolf4.acquire();
        float[] backdrop    = poolf4.acquire();
        float[] source      = poolf4.acquire();
        float[] blended     = poolf4.acquire();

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

    // =====================================================================
    // Build-up：直接写主画布（主画布由调用方持久维护）
    // =====================================================================

    private Set<Long> stampBuildup() {
        final int maskW = dab.width;
        final int maskH = dab.height;
        final float[] maskData = dab.data;
        final int halfW = maskW / 2;
        final int halfH = maskH / 2;

        final int minX = bounds.minX, minY = bounds.minY;
        final int maxX = bounds.maxX, maxY = bounds.maxY;

        Set<Long> dirtySet = new HashSet<>();
        int tileSize = canvas.getTileSize();
        RandomAccessIterator canvasIt = canvas.createRandomAccessIterator(true);

        float baseAlpha = RGB.alpha(fgColor);
        float perDabAlphaScale = flow * opacity; // Krita build-up：flow 与 opacity 都参与每个 dab

        float[] backdrop = poolf4.acquire();
        float[] source   = poolf4.acquire();
        float[] blended  = poolf4.acquire();
        float[] ssaaAvg  = antiAlias ? poolf4.acquire() : null;

        try {
            for (int py = 0; py < maskH; py++) {
                int canvasY = cy - halfH + py;
                if (canvasY < minY || canvasY >= maxY) continue;

                for (int px = 0; px < maskW; px++) {
                    int canvasX = cx - halfW + px;
                    if (canvasX < minX || canvasX >= maxX) continue;

                    if (!antiAlias) {
                        float maskAlpha = maskData[py * maskW + px];
                        if (maskAlpha <= 0f) continue;

                        canvasIt.moveTo(canvasX, canvasY);
                        canvasIt.getPixel(backdrop);

                        float a = baseAlpha * maskAlpha * perDabAlphaScale;
                        if (a <= 0f) continue;

                        if (Blend.NORMAL.equals(blendMode)) {
                            float ba = backdrop[3];
                            if (ba <= 0f) {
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
                        dirtySet.add(TiledCanvas.t(
                                TiledCanvas.tile(canvasX, tileSize),
                                TiledCanvas.tile(canvasY, tileSize)));
                    } else {
                        float m00 = sampleMaskBilinear(maskData, maskW, maskH,
                                px + 0.25f, py + 0.25f);
                        float m10 = sampleMaskBilinear(maskData, maskW, maskH,
                                px + 0.75f, py + 0.25f);
                        float m01 = sampleMaskBilinear(maskData, maskW, maskH,
                                px + 0.25f, py + 0.75f);
                        float m11 = sampleMaskBilinear(maskData, maskW, maskH,
                                px + 0.75f, py + 0.75f);
                        if (m00 <= 0f && m10 <= 0f && m01 <= 0f && m11 <= 0f) {
                            continue;
                        }

                        canvasIt.moveTo(canvasX, canvasY);
                        canvasIt.getPixel(backdrop);

                        float sumR = 0f, sumG = 0f, sumB = 0f, sumA = 0f;
                        for (int k = 0; k < 4; k++) {
                            float m = (k == 0) ? m00 : (k == 1) ? m10
                                                       : (k == 2) ? m01 : m11;
                            if (m > 0f) {
                                accumulate(backdrop, blendMode, perDabAlphaScale,
                                        postProcessor, source, blended, baseAlpha, m);
                                sumR += blended[0]; sumG += blended[1];
                                sumB += blended[2]; sumA += blended[3];
                            } else {
                                sumR += backdrop[0]; sumG += backdrop[1];
                                sumB += backdrop[2]; sumA += backdrop[3];
                            }
                        }
                        ssaaAvg[0] = sumR * 0.25f;
                        ssaaAvg[1] = sumG * 0.25f;
                        ssaaAvg[2] = sumB * 0.25f;
                        ssaaAvg[3] = sumA * 0.25f;
                        canvasIt.setPixel(ssaaAvg);
                        dirtySet.add(TiledCanvas.t(
                                TiledCanvas.tile(canvasX, tileSize),
                                TiledCanvas.tile(canvasY, tileSize)));
                    }
                }
            }
        } finally {
            poolf4.release(backdrop);
            poolf4.release(source);
            poolf4.release(blended);
            if (ssaaAvg != null) poolf4.release(ssaaAvg);
        }

        return dirtySet;
    }

    // =====================================================================
    // 工具
    // =====================================================================

    private static void accumulate(float[] backdrop, String blendMode, float alphaScale,
                                   PixelPostprocessor postProcessor,
                                   float[] source, float[] blended,
                                   float baseAlpha, float maskAlpha) {
        source[3] = baseAlpha * (maskAlpha * alphaScale);
        Blend.blendWithAlpha(blendMode, blended, backdrop, source);
        if (postProcessor != null) {
            float[] r = postProcessor.process(blended);
            if (r != blended) System.arraycopy(r, 0, blended, 0, 4);
        }
    }

    private static float sampleMaskBilinear(float[] mask, int w, int h, float x, float y) {
        float u = x - 0.5f, v = y - 0.5f;
        int x0 = (int) Math.floor(u), y0 = (int) Math.floor(v);
        float fx = u - x0, fy = v - y0;
        float v00 = getMask(mask, w, h, x0,     y0);
        float v10 = getMask(mask, w, h, x0 + 1, y0);
        float v01 = getMask(mask, w, h, x0,     y0 + 1);
        float v11 = getMask(mask, w, h, x0 + 1, y0 + 1);
        float top = v00 + (v10 - v00) * fx;
        float bot = v01 + (v11 - v01) * fx;
        return top + (bot - top) * fy;
    }

    private static float getMask(float[] mask, int w, int h, int x, int y) {
        int cx = x < 0 ? 0 : (x >= w ? w - 1 : x);
        int cy = y < 0 ? 0 : (y >= h ? h - 1 : y);
        return mask[cy * w + cx];
    }

    public static Builder builder() { return new Builder(); }

    public static class Builder {
        private Canvas canvas;
        private PixelBlock dab;
        private Integer cx, cy;
        private float[] color;
        private String blendMode = Blend.NORMAL;
        private float opacity = 1.0f;
        private float flow = 1.0f;
        private PixelPostprocessor postProcessor;
        private Bounds bounds = Bounds.UNBOUNDED;
        private boolean antiAlias = false;
        private BuildupMode buildupMode = BuildupMode.WASH;
        private Canvas strokeCanvas;

        private Builder() {}

        public Builder canvas(Canvas c) { this.canvas = c; return this; }
        public Builder dab(PixelBlock d) { this.dab = d; return this; }
        public Builder center(int cx, int cy) { this.cx = cx; this.cy = cy; return this; }
        public Builder color(float[] c) { this.color = c; return this; }
        public Builder blendMode(String m) { this.blendMode = m; return this; }

        /** 笔触整体不透明度，取值 [0,1]，默认 1。 */
        public Builder opacity(float o) { this.opacity = o; return this; }

        /** 每个 dab 的流量/覆盖强度，控制累积速度，取值 [0,1]，默认 1。 */
        public Builder flow(float f) { this.flow = f; return this; }

        public Builder postProcessor(PixelPostprocessor p) { this.postProcessor = p; return this; }
        public Builder bounds(Bounds b) { this.bounds = b; return this; }
        public Builder antiAlias(boolean a) { this.antiAlias = a; return this; }
        public Builder buildupMode(BuildupMode m) { this.buildupMode = m; return this; }
        /** Wash 模式必须提供本笔触的临时层（每笔新建，见 createStrokeCanvas）。 */
        public Builder strokeCanvas(Canvas s) { this.strokeCanvas = s; return this; }

        public DabStamper build() {
            if (canvas == null) throw new IllegalStateException("canvas 未设置");
            if (dab == null) throw new IllegalStateException("dab 未设置");
            if (cx == null || cy == null) throw new IllegalStateException("center 未设置");
            if (color == null || color.length < 4) throw new IllegalStateException("fgColor 非法");
            if (blendMode == null || blendMode.trim().isEmpty()) throw new IllegalStateException("blendMode 未设置");
            if (bounds == null) throw new IllegalStateException("bounds 未设置");
            if (dab.width <= 0 || dab.height <= 0 || dab.data == null
                    || dab.data.length < (long) dab.width * dab.height)
                throw new IllegalStateException("dab 尺寸或数据非法");
            if (buildupMode == BuildupMode.WASH && strokeCanvas == null)
                throw new IllegalArgumentException("Wash 模式需提供 strokeCanvas（createStrokeCanvas）");

            opacity = KMath.clamp01(opacity);
            flow = KMath.clamp01(flow);
            return new DabStamper(canvas, dab, cx, cy, color, blendMode,
                    opacity, flow, postProcessor, bounds, antiAlias, buildupMode, strokeCanvas);
        }
    }
}