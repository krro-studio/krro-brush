package top.kzre.krro.brush;

/**
 * 像素块
 */
public final class PixelBlock {
    public final int width;
    public final int height;
    public final float[] data;

    public PixelBlock(int width, int height, float[] data) {
        this.width = width;
        this.height = height;
        this.data = data;
    }

    public static PixelBlock square(int edge, float[] data) {
        return new PixelBlock(edge, edge, data);
    }
}
