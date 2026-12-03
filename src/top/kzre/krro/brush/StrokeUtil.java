package top.kzre.krro.brush;

import top.kzre.colorutils.color.RGB;
import top.kzre.colorutils.blend.Blend;
import top.kzre.krro.util.pool.FloatsHolder;
import top.kzre.krro.util.pool.FloatsPool;
import top.kzre.krro.util.pool.PoolManagers;
import top.kzre.krro.util.pool.PoolsHolder;
import top.kzre.krro.util.tile.Canvas;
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
            TiledCanvas canvas,
            PixelBlock dab,
            int cx, int cy,
            float[] fgColor,
            String blendMode, float dabOpacity,
            PixelPostprocessor postProcessor) {
       return stampDab(canvas, dab,
                cx, cy, fgColor, blendMode, dabOpacity,
                postProcessor,
                Bounds.UNBOUNDED);
    }

    /**
     *
     * @param canvas        目标画布（或其视图）
     * @param cx            dab 中心世界 X 坐标
     * @param cy            dab 中心世界 Y 坐标
     * @param fgColor       前景色 RGBA
     * @param blendMode     混合模式
     * @param dabOpacity  额外不透明度
     * @param postProcessor 像素后处理器（可为 null）
     * @return 受影响的瓦片键集合
     */
    public static Set<Long> stampDab(
            TiledCanvas canvas,
            PixelBlock dab,
            int cx, int cy,
            float[] fgColor,
            String blendMode, float dabOpacity,
            PixelPostprocessor postProcessor,
            Bounds bounds) {
        int maskW = dab.width;
        int maskH = dab.height;
        float[] maskData = dab.data;
        int halfW = maskW / 2;
        int halfH = maskH / 2;

        int minX = bounds.minX;
        int minY = bounds.minY;
        int maxX = bounds.maxX;
        int maxY = bounds.maxY;


        // 完全在圈外
        if ((cx + halfW < minX && cy + halfH < minY)
        || (cx - halfW >= maxX && cy - halfH >= maxY)) {
            return Collections.emptySet();
        }
        Set<Long> dirtySet = new HashSet<>();
        int tileSize = canvas.getTileSize();
        RandomAccessIterator it = canvas.createRandomAccessIterator(true); // 可写

        float baseAlpha = RGB.alpha(fgColor);
        float[] backdrop = poolf4.acquire();
        float[] source =  poolf4.acquire();
        float[] blended = poolf4.acquire();
        try{
            for (int py = 0; py < maskH; py++) {
                int canvasY = cy - halfH + py;
                // 不超界
                if (canvasY < minY || canvasY >= maxY) {
                    continue;
                }
                int ty = TiledCanvas.tile(canvasY, tileSize);
                for (int px = 0; px < maskW; px++) {
                    int canvasX = cx - halfW + px;
                    // 不超界
                    if (canvasX < minX || canvasX >= maxX) {
                        continue;
                    }
                    float maskAlpha = maskData[py * maskW + px];
                    if (maskAlpha <= 0.0) continue;

                    int tx = TiledCanvas.tile(canvasX, tileSize);

                    it.moveTo(canvasX, canvasY);
                    it.getPixel(backdrop);

                    float pixelAlpha = maskAlpha * dabOpacity;
                    RGB.withAlpha(fgColor, baseAlpha * pixelAlpha, source);
                    Blend.blendWithAlpha(blendMode, blended, backdrop, source);

                    if (postProcessor != null) {
                        blended = postProcessor.process(blended);
                    }

                    it.setPixel(blended);
                    dirtySet.add(TiledCanvas.t(tx, ty));
                }
            }
        }finally {
            poolf4.release(backdrop);
            poolf4.release(source);
            poolf4.release(blended);
        }

        return dirtySet;
    }
}