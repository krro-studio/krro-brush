package top.kzre.krro.brush;

import top.kzre.krro.util.tile.CanvasUtils;

import java.util.Set;

/**
 * 像素块
 */
public final class PixelBlock {
    public final int width;
    public final int height;
    public final float[] data;
    private final int halfW;
    private final int halfH;
    public PixelBlock(int width, int height, float[] data) {
        this.width = width;
        this.height = height;
        this.data = data;
        this.halfW = width / 2;
        this.halfH = height / 2;
    }

    public static PixelBlock square(int edge, float[] data) {
        return new PixelBlock(edge, edge, data);
    }

    public float sampleMaskBilinear(float x, float y) {
        float u = x - 0.5f, v = y - 0.5f;
        int x0 = (int) Math.floor(u), y0 = (int) Math.floor(v);
        float fx = u - x0, fy = v - y0;
        float v00 = getMask(data, width, height, x0, y0);
        float v10 = getMask(data, width, height, x0 + 1, y0);
        float v01 = getMask(data, width, height, x0, y0 + 1);
        float v11 = getMask(data, width, height, x0 + 1, y0 + 1);
        float top = v00 + (v10 - v00) * fx;
        float bot = v01 + (v11 - v01) * fx;
        return top + (bot - top) * fy;
    }

    private float getMask(float[] data, int w, int h, int x, int y) {
        int cx = x < 0 ? 0 : (x >= w ? w - 1 : x);
        int cy = y < 0 ? 0 : (y >= h ? h - 1 : y);
        return data[cy * w + cx];
    }

    public Set<Long> getTileBounds(int tileSize, int cx, int cy) {
        return CanvasUtils.aabbTiles(tileSize,
                cx - halfW, cy - halfH,
                cx + halfW, cy + halfH);
    }

    public int getHalfW() {
        return halfW;
    }

    public int getHalfH() {
        return halfH;
    }
}
