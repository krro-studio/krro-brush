package top.kzre.krro.brush;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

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

    public static Bounds fromDab(PixelBlock pb, int cx, int cy) {
        int halfW = pb.width / 2;
        int halfH = pb.height / 2;
        return new Bounds(
                cx - halfW, cy - halfH,
                cx + halfW, cy + halfH
        );
    }

    /**
     * 把重叠的 Bounds 划分成不重叠的集合。
     *
     * <p><b>语义</b>：输出矩形的并集必须覆盖输入并集；输出之间互不重叠；
     * 允许某些输出格覆盖到输入并集之外的区域（冗余）。</p>
     *
     * <p><b>算法</b>：自适应网格分解。先求输入并集 AABB，再按输入数量与
     * AABB 长宽比选取 {@code nx × ny} 网格，然后对每个格子判断是否与
     * 任一个输入矩形相交，相交则输出该格。输出格子天然互不重叠；
     * 任一输入像素都落在某个与它相交的格子中，故并集完整覆盖。</p>
     *
     * <p><b>坐标约定</b>：全部为半开区间 {@code [minX, maxX) × [minY, maxY)}，
     * 与 {@link #fromDab} 及 {@code StrokeUtil.stampDab} 的剪裁语义一致。</p>
     */
    public static List<Bounds> arrange(List<Bounds> bounds) {
        if (bounds == null || bounds.isEmpty()) return Collections.emptyList();

        // ── 1. 过滤无效项，同时求 AABB ──
        int aabbMinX = Integer.MAX_VALUE, aabbMinY = Integer.MAX_VALUE;
        int aabbMaxX = Integer.MIN_VALUE, aabbMaxY = Integer.MIN_VALUE;
        int validCount = 0;
        for (Bounds b : bounds) {
            if (b == null) continue;
            if (b.maxX <= b.minX || b.maxY <= b.minY) continue;
            aabbMinX = Math.min(aabbMinX, b.minX);
            aabbMinY = Math.min(aabbMinY, b.minY);
            aabbMaxX = Math.max(aabbMaxX, b.maxX);
            aabbMaxY = Math.max(aabbMaxY, b.maxY);
            validCount++;
        }
        if (validCount == 0) return Collections.emptyList();

        // 单输入直接返回一份拷贝（调用方可能不希望共享引用）
        if (validCount == 1) {
            for (Bounds b : bounds) {
                if (b != null && b.maxX > b.minX && b.maxY > b.minY) {
                    return Collections.singletonList(new Bounds(b.minX, b.minY, b.maxX, b.maxY));
                }
            }
            return Collections.emptyList();
        }

        int totalW = aabbMaxX - aabbMinX;
        int totalH = aabbMaxY - aabbMinY;

        // ── 2. 自适应网格数：使 nx * ny ≈ validCount ──
        // 按长宽比分配，避免长条场景下退化成一维。
        double aspect = (double) totalW / (double) totalH;
        int nx = Math.max(1, (int) Math.round(Math.sqrt(validCount * aspect)));
        int ny = Math.max(1, (int) Math.round(Math.sqrt(validCount / aspect)));
        // 至少保证网格数不超过输入数 × 4（防止过切带来过多格子）
        int maxCells = validCount * 4;
        while ((long) nx * ny > maxCells) {
            if (nx >= ny && nx > 1) nx--;
            else if (ny > 1) ny--;
            else break;
        }

        int cellW = Math.max(1, (totalW + nx - 1) / nx);
        int cellH = Math.max(1, (totalH + ny - 1) / ny);

        // ── 3. 网格扫描 ──
        List<Bounds> out = new ArrayList<>((int) Math.min((long) nx * ny, 1_000_000));
        for (int cy = aabbMinY; cy < aabbMaxY; cy += cellH) {
            int cy1 = Math.min(cy + cellH, aabbMaxY);
            for (int cx = aabbMinX; cx < aabbMaxX; cx += cellW) {
                int cx1 = Math.min(cx + cellW, aabbMaxX);

                boolean intersects = false;
                for (Bounds b : bounds) {
                    if (b == null) continue;
                    if (b.maxX <= b.minX || b.maxY <= b.minY) continue;
                    // 半开区间相交
                    if (b.minX < cx1 && b.maxX > cx
                            && b.minY < cy1 && b.maxY > cy) {
                        intersects = true;
                        break;
                    }
                }
                if (intersects) {
                    out.add(new Bounds(cx, cy, cx1, cy1));
                }
            }
        }
        return out;
    }
}