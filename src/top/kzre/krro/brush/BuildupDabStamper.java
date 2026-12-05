package top.kzre.krro.brush;

import top.kzre.colorutils.blend.Blend;
import top.kzre.colorutils.color.RGB;
import top.kzre.krro.util.pool.*;
import top.kzre.krro.util.tile.Canvas;
import top.kzre.krro.util.tile.RandomAccessIterator;
import top.kzre.krro.util.tile.TiledCanvas;

import java.util.HashSet;
import java.util.Set;

/**
 * 堆积模式 stamper
 */
public final class BuildupDabStamper extends AbstractDabStamper {
    private static final FloatsPool poolf4;

    static {
        FloatsHolder fHolder = PoolManagers.floats().getHolder();
        poolf4 = fHolder.getPool(4);
    }

    private BuildupDabStamper(Canvas canvas,
                                PixelBlock dab,
                                int cx, int cy,
                                float[] fgColor,
                                String blendMode,
                                float opacity,
                                float flow,
                                PixelPostprocessor postProcessor,
                                Bounds bounds,
                                boolean antiAlias) {
        super(canvas, dab, cx, cy, fgColor, blendMode, opacity, flow, postProcessor, bounds, antiAlias);
    }


    // =====================================================================
    // Build-up：直接写主画布（主画布由调用方持久维护）
    // =====================================================================

    @Override
    protected Set<Long> doStamp() {
        final int maskW = dab.width;
        final int maskH = dab.height;
        final float[] maskData = dab.data;
        final int halfW = maskW / 2;
        final int halfH = maskH / 2;

        final int minX = bounds.minX, minY = bounds.minY;
        final int maxX = bounds.maxX + 1, maxY = bounds.maxY + 1;

        Set<Long> dirtySet = new HashSet<>();
        int tileSize = canvas.getTileSize();
        RandomAccessIterator canvasIt = canvas.createRandomAccessIterator(true);

        float baseAlpha = RGB.alpha(fgColor);
        float perDabAlphaScale = flow * opacity; // Krita build-up：flow 与 opacity 都参与每个 dab

        float[] backdrop = poolf4.acquire();
        float[] source = poolf4.acquire();
        float[] blended = poolf4.acquire();
        float[] ssaaAvg = antiAlias ? poolf4.acquire() : null;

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
                        float m00 = dab.sampleMaskBilinear(px + 0.25f, py + 0.25f);
                        float m10 = dab.sampleMaskBilinear(px + 0.75f, py + 0.25f);
                        float m01 = dab.sampleMaskBilinear(px + 0.25f, py + 0.75f);
                        float m11 = dab.sampleMaskBilinear(px + 0.75f, py + 0.75f);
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
                                sumR += blended[0];
                                sumG += blended[1];
                                sumB += blended[2];
                                sumA += blended[3];
                            } else {
                                sumR += backdrop[0];
                                sumG += backdrop[1];
                                sumB += backdrop[2];
                                sumA += backdrop[3];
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

    public static Builder builder() {
        return new Builder();
    }

    public static class Builder extends BuilderBase {

        @Override
        public BuildupDabStamper doBuild() {
            return new BuildupDabStamper(canvas, dab, cx, cy, color, blendMode,
                    opacity, flow, postProcessor, bounds, antiAlias);
        }
    }
}
