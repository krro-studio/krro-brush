package top.kzre.krro.brush;

import top.kzre.colorutils.color.RGB;
import top.kzre.colorutils.blend.Blend;
import top.kzre.krro.util.pool.FloatsHolder;
import top.kzre.krro.util.pool.FloatsPool;
import top.kzre.krro.util.pool.PoolManagers;
import top.kzre.krro.util.tile.RandomAccessIterator;
import top.kzre.krro.util.tile.TiledCanvas;

import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

public final class StrokeUtil {

    private StrokeUtil() {}

    private static final FloatsPool poolf4;
    static {
        FloatsHolder holder = PoolManagers.floats().getHolder();
        poolf4 = holder.getPool(4);
    }

    public static Set<Long> stampDab(
            TiledCanvas canvas, PixelBlock dab,
            int cx, int cy, float[] fgColor,
            String blendMode, float dabOpacity,
            PixelPostprocessor postProcessor,
            boolean antiAlias) {
        return stampDab(canvas, dab, cx, cy, fgColor, blendMode, dabOpacity,
                postProcessor, Bounds.UNBOUNDED, antiAlias);
    }

    /**
     * 完整入口。
     *
     * <p><b>边缘虚化已在 dab 生成阶段完成</b>（{@code ShapeGen} 的
     * {@code applyMask}：HARD 做 1px fade，SOFT/GAUSSIAN 走 LUT），
     * 传入的 {@code dab.data} 已是最终 alpha。本方法不再对 mask 做任何
     * 预处理，只负责按 {@code antiAlias} 决定是否走 SSAA2x2。</p>
     *
     * <p>SSAA 之所以能在轴对齐长边和尖端产生抗锯齿，是因为生成阶段的 fade
     * 已经在 mask 边缘造出了 0→1 的梯度；纯硬边 mask 无论采多少子采样，
     * 均匀区域的平均值仍然是 1.0，不会有部分覆盖。</p>
     */
    public static Set<Long> stampDab(
            TiledCanvas canvas,
            PixelBlock dab,
            int cx, int cy,
            float[] fgColor,
            String blendMode, float dabOpacity,
            PixelPostprocessor postProcessor,
            Bounds bounds,
            boolean antiAlias) {

        final int maskW = dab.width;
        final int maskH = dab.height;
        final float[] maskData = dab.data;
        final int halfW = maskW / 2;
        final int halfH = maskH / 2;

        final int minX = bounds.minX;
        final int minY = bounds.minY;
        final int maxX = bounds.maxX;
        final int maxY = bounds.maxY;

        // AABB 早退（±1 余量覆盖生成阶段 fade 的边界外软化）
        if ((cx + halfW + 1 < minX && cy + halfH + 1 < minY)
                || (cx - halfW - 1 >= maxX && cy - halfH - 1 >= maxY)) {
            return Collections.emptySet();
        }

        Set<Long> dirtySet = new HashSet<>();
        int tileSize = canvas.getTileSize();
        RandomAccessIterator it = canvas.createRandomAccessIterator(true);

        float baseAlpha = RGB.alpha(fgColor);
        float[] backdrop = poolf4.acquire();
        float[] source   = poolf4.acquire();
        float[] blended  = poolf4.acquire();
        float[] ssaaAvg  = antiAlias ? poolf4.acquire() : null;

        if (antiAlias) {
            // SSAA 下 source 的 RGB 固定，只有 alpha 逐子采样变化
            RGB.withAlpha(fgColor, baseAlpha, source);
        }

        try {
            for (int py = 0; py < maskH; py++) {
                int canvasY = cy - halfH + py;
                if (canvasY < minY || canvasY >= maxY) continue;

                for (int px = 0; px < maskW; px++) {
                    int canvasX = cx - halfW + px;
                    if (canvasX < minX || canvasX >= maxX) continue;

                    it.moveTo(canvasX, canvasY);
                    it.getPixel(backdrop);

                    if (!antiAlias) {
                        float maskAlpha = maskData[py * maskW + px];
                        if (maskAlpha <= 0.0f) continue;

                        float pixelAlpha = maskAlpha * dabOpacity;
                        RGB.withAlpha(fgColor, baseAlpha * pixelAlpha, source);
                        Blend.blendWithAlpha(blendMode, blended, backdrop, source);

                        float[] result = blended;
                        if (postProcessor != null) {
                            result = postProcessor.process(blended);
                        }

                        it.setPixel(result);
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

                        float sumR = 0f, sumG = 0f, sumB = 0f, sumA = 0f;
                        for (int k = 0; k < 4; k++) {
                            float m = (k == 0) ? m00 : (k == 1) ? m10 : (k == 2) ? m01 : m11;
                            if (m > 0f) {
                                accumulate(backdrop, blendMode, dabOpacity,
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

                        it.setPixel(ssaaAvg);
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
            if (ssaaAvg != null) {
                poolf4.release(ssaaAvg);
            }
        }

        return dirtySet;
    }

    private static void accumulate(
            float[] backdrop, String blendMode, float dabOpacity,
            PixelPostprocessor postProcessor,
            float[] source, float[] blended,
            float baseAlpha, float maskAlpha) {
        source[3] = baseAlpha * (maskAlpha * dabOpacity);
        Blend.blendWithAlpha(blendMode, blended, backdrop, source);
        if (postProcessor != null) {
            float[] r = postProcessor.process(blended);
            if (r != blended) {
                System.arraycopy(r, 0, blended, 0, 4);
            }
        }
    }

    private static float sampleMaskBilinear(float[] mask, int w, int h, float x, float y) {
        float u = x - 0.5f;
        float v = y - 0.5f;
        int x0 = (int) Math.floor(u);
        int y0 = (int) Math.floor(v);
        float fx = u - x0;
        float fy = v - y0;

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
}