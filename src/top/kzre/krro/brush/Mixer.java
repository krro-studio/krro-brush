package top.kzre.krro.brush;

import top.kzre.colorutils.color.RGB;
import top.kzre.krro.util.tile.RandomAccessIterator;
import top.kzre.krro.util.tile.TiledCanvas;

public final class Mixer {
    private Mixer() {}

    /**
     * 执行完整的 colored‑brush 混色，包括背景采样、颜色混合与衰减。
     * @param canvas       目标画布
     * @param brushColor   笔刷颜色 RGBA
     * @param carryColor   当前携带颜色 RGB（不含 Alpha）
     * @param cx, cy       采样中心坐标（世界像素）
     * @param radius       采样半径（0 表示仅单个像素）
     * @param blendRatio   前景与背景的混合比率
     * @param carryDecay   携带颜色衰减系数
     * @param decayExponent 衰减指数
     * @param minCarry     最小衰减值
     * @return             最终混合后的 RGBA 颜色
     */
    public static float[] coloredBrush(
            TiledCanvas canvas,
            float[] brushColor,
            float[] carryColor,
            float cx, float cy, float radius,
            float blendRatio,
            float carryDecay,
            float decayExponent,
            float minCarry) {

        float[] bg = sampleGaussian(canvas, cx, cy, radius);
        float[] fgRgb = RGB.rgbaToRgb(brushColor);
        float[] bgRgb = RGB.rgbaToRgb(bg);
        float[] blended = RGB.mix(fgRgb, bgRgb, blendRatio);

        float effectiveDecay = (float) Math.pow(carryDecay, decayExponent);
        float clampedDecay = Math.max(minCarry, effectiveDecay);
        float[] finalRgb = RGB.mix(carryColor, blended, clampedDecay);

        return RGB.withAlpha(finalRgb, RGB.alpha(brushColor));
    }

    /**
     * Dulling 混色：将背景色与笔刷颜色按比例混合，然后应用额外不透明度。
     * @param canvas        目标画布
     * @param brushColor    笔刷颜色 RGBA
     * @param cx, cy        采样中心坐标
     * @param radius        采样半径（0 表示仅单个像素）
     * @param dullingRatio  背景色占比（0~1）
     * @param dullingOpacity 最终透明度乘子
     * @return              混合后的 RGBA 颜色
     */
    public static float[] dullingBrush(
            TiledCanvas canvas,
            float[] brushColor,
            float cx, float cy, float radius,
            float dullingRatio,
            float dullingOpacity) {

        float[] bg = sampleGaussian(canvas, cx, cy, radius);
        float[] fgRgb = RGB.rgbaToRgb(brushColor);
        float[] bgRgb = RGB.rgbaToRgb(bg);
        float[] dulled = RGB.mix(bgRgb, fgRgb, dullingRatio); // bg 在比例中占主要
        float alpha = RGB.alpha(brushColor) * dullingOpacity;
        return RGB.withAlpha(dulled, alpha);
    }

    /**
     * Smudge 混色：采样指定位置的颜色，然后与笔刷颜色按强度混合。
     * @param canvas         目标画布
     * @param brushColor     笔刷颜色 RGBA
     * @param sampleX, sampleY 采样中心坐标（通常为上一事件的位置）
     * @param smudgeRadius   采样半径
     * @param smudgeStrength 混合强度（0~1，值越大采样颜色越浓）
     * @return               混合后的 RGBA 颜色
     */
    public static float[] smudgeBrush(
            TiledCanvas canvas,
            float[] brushColor,
            float sampleX, float sampleY, float smudgeRadius,
            float smudgeStrength) {

        float[] src = sampleGaussian(canvas, sampleX, sampleY, smudgeRadius);
        float[] fgRgb = RGB.rgbaToRgb(brushColor);
        float[] srcRgb = RGB.rgbaToRgb(src);
        float[] mixed = RGB.mix(fgRgb, srcRgb, smudgeStrength);
        return RGB.withAlpha(mixed, RGB.alpha(brushColor));
    }

    /**
     * 高斯加权采样
     */
    public static float[] sampleGaussian(TiledCanvas canvas,
                                         float cx, float cy, float radius) {
        if (radius <= 0.0f) {
            // 精确采样单个像素
            float[] pixel = new float[4];
            canvas.getPixel(Math.round(cx), Math.round(cy), pixel);
            return pixel;
        }

        final double radius2 = (double) radius * radius;
        final float sigma = radius / 2.0f;
        final float inv2Sigma2 = 1.0f / (2.0f * sigma * sigma);
        final float minWeight = 1e-6f; // 极边缘权重可直接丢弃，减少无效读取

        // 圆形采样区域的整数包围盒
        final int x0 = (int) Math.floor(cx - radius);
        final int x1 = (int) Math.ceil(cx + radius);
        final int y0 = (int) Math.floor(cy - radius);
        final int y1 = (int) Math.ceil(cy + radius);

        float sumR = 0.0f, sumG = 0.0f, sumB = 0.0f, sumA = 0.0f, sumW = 0.0f;

        final float[] pixel = new float[4];
        final RandomAccessIterator it = canvas.createRandomAccessIterator(false);

        for (int y = y0; y <= y1; y++) {
            final double dy = y - cy;
            final double dy2 = dy * dy;
            if (dy2 > radius2) continue;

            // 当前行在圆内的有效 x 区间，省掉逐像素的开方
            final double halfSpan = Math.sqrt(radius2 - dy2);
            int rowX0 = (int) Math.ceil(cx - halfSpan);
            int rowX1 = (int) Math.floor(cx + halfSpan);
            if (rowX0 < x0) rowX0 = x0;
            if (rowX1 > x1) rowX1 = x1;

            for (int x = rowX0; x <= rowX1; x++) {
                final double dx = x - cx;
                final double dist2 = dx * dx + dy2;

                final float weight = (float) Math.exp(-dist2 * inv2Sigma2);
                if (weight < minWeight) continue;

                it.moveTo(x, y);
                it.getPixel(pixel);

                sumR += weight * pixel[0];
                sumG += weight * pixel[1];
                sumB += weight * pixel[2];
                sumA += weight * pixel[3];
                sumW += weight;
            }
        }

        if (sumW <= 0.0f) return RGB.rgba(0, 0, 0, 0);
        final float invW = 1.0f / sumW;
        return RGB.rgba(sumR * invW, sumG * invW, sumB * invW, sumA * invW);
    }

}