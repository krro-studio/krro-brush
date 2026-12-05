package top.kzre.krro.brush;

import top.kzre.krro.util.tile.Canvas;
import top.kzre.krro.util.tile.TiledCanvas;
import top.kzre.pixelshape.ShapeMask;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;

public final class Bounds {
    public final int minX;
    public final int minY;
    public final int maxX;
    public final int maxY;

    public static final Bounds UNBOUNDED = new Bounds(
            Integer.MIN_VALUE, Integer.MIN_VALUE,
            Integer.MAX_VALUE, Integer.MAX_VALUE);

    public Bounds(int minX, int minY, int maxX, int maxY) {
        this.minX = minX;
        this.minY = minY;
        this.maxX = maxX;
        this.maxY = maxY;
    }

    /**
     * dab 的包围盒，<b>外扩 1px</b> 以覆盖 mask 边缘 fade 预处理后
     * 有效覆盖向 mask 边界外延伸的部分。SSAA 的采样点可能落在
     * mask 索引边界外，fade 预处理保证那里不是硬切 0，而是渐隐，
     * 因此 AABB 必须包含这 1px 的余量，否则 stampDab 的入口剪裁
     * 会直接丢掉需要抗锯齿的边缘像素。
     */
    public static Bounds fromDab(PixelBlock pb, int cx, int cy) {
        int halfW = pb.width / 2;
        int halfH = pb.height / 2;
        return new Bounds(
                cx - halfW - 1, cy - halfH - 1,
                cx + halfW + 1, cy + halfH + 1
        );
    }

    /**
     * 收集画布瓦片的bounds
     */
    public static List<Bounds> collectCanvasBounds(List<Bounds> boundsList, Canvas canvas) {
        if (canvas == null){
            return boundsList;
        }

        Set<Long> tiles = canvas.getTiles();
        int tileSize = canvas.getTileSize();
        for (Long tile : tiles) {
            int tx = TiledCanvas.unpackTx(tile);
            int ty = TiledCanvas.unpackTy(tile);
            Bounds tileBounds = new Bounds(
                    TiledCanvas.tileMin(tx, tileSize),
                    TiledCanvas.tileMin(ty, tileSize),
                    TiledCanvas.tileMax(tx, tileSize),
                    TiledCanvas.tileMax(ty, tileSize));
            boundsList.add(tileBounds);
        }

        return boundsList;
    }

    /**
     * 带边缘拓展的区域划分，用于并行处理。
     *
     * <p>与旧实现相比，网格尺寸不再由输入数量决定，而是由输入 bounds 的
     * 平均尺寸决定：每个输入 bounds 平均横跨约 2×2 个网格，因此当输入
     * 本身较大时仍能切出足够多的并行块。</p>
     *
     * @param bounds 输入矩形集合，半开区间
     * @param margin 外扩余量（像素），通常取抗锯齿半径
     */
    public static List<Bounds> arrange(List<Bounds> bounds, int margin) {
        return arrange(bounds, margin, 0);
    }

    /**
     * @param targetCellSize 目标网格边长（像素）。<=0 表示自动：
     *                       取输入 bounds 平均边长的一半。
     */
    public static List<Bounds> arrange(List<Bounds> bounds, int margin, int targetCellSize) {
        if (bounds == null || bounds.isEmpty()) return Collections.emptyList();
        margin = Math.max(0, margin);

        // ── 1. 过滤无效项，收集有效输入并求 AABB、平均尺寸 ──
        List<Bounds> valid = new ArrayList<>(bounds.size());
        int aabbMinX = Integer.MAX_VALUE, aabbMinY = Integer.MAX_VALUE;
        int aabbMaxX = Integer.MIN_VALUE, aabbMaxY = Integer.MIN_VALUE;
        long sumW = 0, sumH = 0;
        for (Bounds b : bounds) {
            if (b == null || b.maxX <= b.minX || b.maxY <= b.minY) continue;
            valid.add(b);
            aabbMinX = Math.min(aabbMinX, b.minX);
            aabbMinY = Math.min(aabbMinY, b.minY);
            aabbMaxX = Math.max(aabbMaxX, b.maxX);
            aabbMaxY = Math.max(aabbMaxY, b.maxY);
            sumW += b.maxX - b.minX;
            sumH += b.maxY - b.minY;
        }
        if (valid.isEmpty()) return Collections.emptyList();

        final int LO = Integer.MIN_VALUE / 2;
        final int HI = Integer.MAX_VALUE / 2;

        int gMinX = (int) clamp(aabbMinX - (long) margin, LO, HI);
        int gMinY = (int) clamp(aabbMinY - (long) margin, LO, HI);
        int gMaxX = (int) clamp(aabbMaxX + (long) margin, LO, HI);
        int gMaxY = (int) clamp(aabbMaxY + (long) margin, LO, HI);

        int totalW = gMaxX - gMinX;
        int totalH = gMaxY - gMinY;

        if (valid.size() == 1) {
            return Collections.singletonList(new Bounds(gMinX, gMinY, gMaxX, gMaxY));
        }

        // ── 2. 决定目标网格尺寸 ──
        // 默认：输入 bounds 平均边长的一半 → 每个输入平均横跨 2×2 个网格。
        int avgW = (int) Math.max(1, sumW / valid.size());
        int avgH = (int) Math.max(1, sumH / valid.size());

        int cellW, cellH;
        if (targetCellSize > 0) {
            cellW = targetCellSize;
            cellH = targetCellSize;
        } else {
            cellW = Math.max(1, avgW / 2);
            cellH = Math.max(1, avgH / 2);
        }
        // 最小网格边长，避免过多空网格
        cellW = Math.max(8, cellW);
        cellH = Math.max(8, cellH);

        // ── 3. 网格数 ──
        int nx = (int) Math.max(1, ((long) totalW + cellW - 1) / cellW);
        int ny = (int) Math.max(1, ((long) totalH + cellH - 1) / cellH);

        // 硬上限：防止网格数爆炸（内存 / 调度开销）
        final long MAX_GRID = 65536L;
        while ((long) nx * ny > MAX_GRID) {
            cellW *= 2;
            cellH *= 2;
            nx = (int) Math.max(1, ((long) totalW + cellW - 1) / cellW);
            ny = (int) Math.max(1, ((long) totalH + cellH - 1) / cellH);
        }

        // 保证 cell 尺寸覆盖整个 AABB（向上取整）
        cellW = (int) Math.max(1, ((long) totalW + nx - 1) / nx);
        cellH = (int) Math.max(1, ((long) totalH + ny - 1) / ny);

        // ── 4. 网格扫描：收集与输入相交的格子 ──
        List<Bounds> cells = new ArrayList<>();
        for (int cy = gMinY; cy < gMaxY; cy += cellH) {
            int cy1 = Math.min(cy + cellH, gMaxY);
            for (int cx = gMinX; cx < gMaxX; cx += cellW) {
                int cx1 = Math.min(cx + cellW, gMaxX);

                boolean intersects = false;
                for (Bounds b : valid) {
                    if (b.minX < cx1 && b.maxX > cx
                            && b.minY < cy1 && b.maxY > cy) {
                        intersects = true;
                        break;
                    }
                }
                if (intersects) {
                    cells.add(new Bounds(cx, cy, cx1, cy1));
                }
            }
        }
        if (cells.isEmpty()) return Collections.emptyList();

        // 只有一个非空格子：返回该格扩展 margin 后的范围，
        // 而不是整个 AABB（避免不必要的冗余覆盖）。
        if (cells.size() == 1) {
            Bounds c = cells.get(0);
            return Collections.singletonList(new Bounds(
                    Math.max(gMinX, c.minX - margin),
                    Math.max(gMinY, c.minY - margin),
                    Math.min(gMaxX, c.maxX + margin),
                    Math.min(gMaxY, c.maxY + margin)));
        }

        // ── 5. 第一轮：水平方向拓展 ──
        // 有挡板：扩到与最近挡板边缘的中点（保证不重叠）。
        // 无挡板：只向外扩 margin（而不是整个 AABB 边界），
        //         避免中间格子被无谓放大。
        List<Bounds> tmp = new ArrayList<>(cells.size());
        for (Bounds r : cells) {
            int nearestL = Integer.MIN_VALUE;
            int nearestR = Integer.MAX_VALUE;
            for (Bounds o : cells) {
                if (o == r) continue;
                if (o.minY >= r.maxY || o.maxY <= r.minY) continue;
                if (o.maxX <= r.minX) nearestL = Math.max(nearestL, o.maxX);
                else if (o.minX >= r.maxX) nearestR = Math.min(nearestR, o.minX);
            }
            int nMinX = (nearestL == Integer.MIN_VALUE)
                    ? (int) Math.max(gMinX, (long) r.minX - margin)
                    : mid(nearestL, r.minX);
            int nMaxX = (nearestR == Integer.MAX_VALUE)
                    ? (int) Math.min(gMaxX, (long) r.maxX + margin)
                    : mid(r.maxX, nearestR);
            tmp.add(new Bounds(nMinX, r.minY, nMaxX, r.maxY));
        }

        // ── 6. 第二轮：垂直方向拓展 ──
        List<Bounds> out = new ArrayList<>(tmp.size());
        for (Bounds r : tmp) {
            int nearestU = Integer.MIN_VALUE;
            int nearestD = Integer.MAX_VALUE;
            for (Bounds o : tmp) {
                if (o == r) continue;
                if (o.minX >= r.maxX || o.maxX <= r.minX) continue;
                if (o.maxY <= r.minY) nearestU = Math.max(nearestU, o.maxY);
                else if (o.minY >= r.maxY) nearestD = Math.min(nearestD, o.minY);
            }
            int nMinY = (nearestU == Integer.MIN_VALUE)
                    ? (int) Math.max(gMinY, (long) r.minY - margin)
                    : mid(nearestU, r.minY);
            int nMaxY = (nearestD == Integer.MAX_VALUE)
                    ? (int) Math.min(gMaxY, (long) r.maxY + margin)
                    : mid(r.maxY, nearestD);
            out.add(new Bounds(r.minX, nMinY, r.maxX, nMaxY));
        }
        return out;
    }

    /**
     * 两半开边缘之间的中点。调用方保证 {@code a}、{@code b} 已被
     * 钳制在 ±{@code Integer.MAX_VALUE}/2 内，故相加不会溢出。
     */
    private static int mid(int a, int b) {
        return (a + b) / 2;
    }

    private static long clamp(long v, long lo, long hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }
}
