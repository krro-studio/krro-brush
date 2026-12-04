package top.kzre.krro.brush;

import top.kzre.pixelshape.ShapeMask;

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
     * ShapeMask 版本。外扩 1px 覆盖生成阶段 fade 在 mask 边界外的软化。
     */
    public static Bounds fromDab(ShapeMask mask, int cx, int cy) {
        int halfW = mask.getWidth() / 2;
        int halfH = mask.getHeight() / 2;
        return new Bounds(cx - halfW - 1, cy - halfH - 1,
                cx + halfW + 1, cy + halfH + 1);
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
        return arrange(bounds, 2);
    }

    /**
     * 带边缘拓展的 {@link #arrange(List)}，用于支持抗锯齿。
     *
     * <p>在原有网格分解之后增加两轮拓展，为每个输出格向外“呼吸”出一段余量，
     * 供笔触软边/AA 采样到相邻区域：</p>
     *
     * <ol>
     *   <li><b>AABB 外扩</b>：网格建立在向外扩张 {@code margin} 像素的 AABB 之上，
     *   使整体外缘自带一圈 {@code margin} 的冗余覆盖。</li>
     *   <li><b>水平拓展</b>：每个格子以“原始 y 区间有重叠”的其他格子为挡板，
     *   向左/右扩到与最近挡板边缘之间的<b>中点</b>；该方向上没有挡板时，
     *   直接扩到外扩 AABB 的边界。</li>
     *   <li><b>垂直拓展</b>：同样的规则应用于 y 方向，挡板判断使用水平拓展
     *   之后的 x 区间。</li>
     * </ol>
     *
     * <p><b>为何不重叠</b>：相邻两格相向拓展时，双方计算的是同一对原始边缘
     * 的中点，因此扩展后的边界至多在中点处<b>相接</b>而不会交叉
     * （半开区间相接不算重叠）；斜对角的两格在第二轮中互为挡板，
     * 同样被中点规则隔开。由于拓展只会把格子变大、不会缩小，
     * 覆盖性保持不变。输出格可能超出输入并集，语义上这是允许的冗余。</p>
     *
     * @param bounds 输入矩形集合，半开区间
     * @param margin 外扩余量（像素），通常取抗锯齿半径；为 0 时行为与
     *               {@link #arrange(List)} 完全一致
     */
    public static List<Bounds> arrange(List<Bounds> bounds, int margin) {
        if (bounds == null || bounds.isEmpty()) return Collections.emptyList();
        margin = Math.max(0, margin);

        // ── 1. 过滤无效项，收集有效输入并求 AABB ──
        List<Bounds> valid = new ArrayList<>(bounds.size());
        int aabbMinX = Integer.MAX_VALUE, aabbMinY = Integer.MAX_VALUE;
        int aabbMaxX = Integer.MIN_VALUE, aabbMaxY = Integer.MIN_VALUE;
        for (Bounds b : bounds) {
            if (b == null || b.maxX <= b.minX || b.maxY <= b.minY) continue;
            valid.add(b);
            aabbMinX = Math.min(aabbMinX, b.minX);
            aabbMinY = Math.min(aabbMinY, b.minY);
            aabbMaxX = Math.max(aabbMaxX, b.maxX);
            aabbMaxY = Math.max(aabbMaxY, b.maxY);
        }
        if (valid.isEmpty()) return Collections.emptyList();

        // 所有派生坐标都钳制在 ±MAX/2 内，保证后续 edge+edge 与
        // totalW + nx - 1 等运算不会发生 int 溢出
        final int LO = Integer.MIN_VALUE / 2;
        final int HI = Integer.MAX_VALUE / 2;

        // ── 2. AABB 外扩 margin（抗锯齿余量）──
        int gMinX = (int) clamp(aabbMinX - (long) margin, LO, HI);
        int gMinY = (int) clamp(aabbMinY - (long) margin, LO, HI);
        int gMaxX = (int) clamp(aabbMaxX + (long) margin, LO, HI);
        int gMaxY = (int) clamp(aabbMaxY + (long) margin, LO, HI);

        // 单输入：整体外扩即可，天然无重叠
        if (valid.size() == 1) {
            return Collections.singletonList(new Bounds(gMinX, gMinY, gMaxX, gMaxY));
        }

        int totalW = gMaxX - gMinX;
        int totalH = gMaxY - gMinY;

        // ── 3. 自适应网格数：使 nx * ny ≈ validCount ──
        // 按长宽比分配，避免长条场景下退化成一维。
        double aspect = (double) totalW / (double) totalH;
        int nx = Math.max(1, (int) Math.round(Math.sqrt(valid.size() * aspect)));
        int ny = Math.max(1, (int) Math.round(Math.sqrt(valid.size() / aspect)));
        // 至少保证网格数不超过输入数 × 4（防止过切带来过多格子）
        int maxCells = valid.size() * 4;
        while ((long) nx * ny > maxCells) {
            if (nx >= ny && nx > 1) nx--;
            else if (ny > 1) ny--;
            else break;
        }

        int cellW = Math.max(1, (totalW + nx - 1) / nx);
        int cellH = Math.max(1, (totalH + ny - 1) / ny);

        // ── 4. 网格扫描：收集与输入相交的格子 ──
        List<Bounds> cells = new ArrayList<>((int) Math.min((long) nx * ny, 1_000_000));
        for (int cy = gMinY; cy < gMaxY; cy += cellH) {
            int cy1 = Math.min(cy + cellH, gMaxY);
            for (int cx = gMinX; cx < gMaxX; cx += cellW) {
                int cx1 = Math.min(cx + cellW, gMaxX);

                boolean intersects = false;
                for (Bounds b : valid) {
                    // 半开区间相交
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
        if (cells.isEmpty()) return Collections.emptyList(); // 理论上不会成立
        if (cells.size() == 1) {
            // 单格：直接占满整个外扩 AABB
            return Collections.singletonList(new Bounds(gMinX, gMinY, gMaxX, gMaxY));
        }

        // ── 5. 第一轮：水平方向拓展 ──
        // 以“原始 y 区间有重叠”的格子为挡板；向右扩到与最近挡板左边缘的
        // 中点，向左同理；无挡板则扩到外扩 AABB 边界。中点规则保证相邻两格
        // 扩展后至多相接、不会重叠（双方计算的是同一对原始边缘的中点）。
        List<Bounds> tmp = new ArrayList<>(cells.size());
        for (Bounds r : cells) {
            int nearestL = Integer.MIN_VALUE; // 左侧最近挡板的右边缘
            int nearestR = Integer.MAX_VALUE; // 右侧最近挡板的左边缘
            for (Bounds o : cells) {
                if (o == r) continue;
                if (o.minY >= r.maxY || o.maxY <= r.minY) continue; // 无原始 y 重叠
                if (o.maxX <= r.minX) nearestL = Math.max(nearestL, o.maxX);
                else if (o.minX >= r.maxX) nearestR = Math.min(nearestR, o.minX);
            }
            int nMinX = (nearestL == Integer.MIN_VALUE) ? gMinX : mid(nearestL, r.minX);
            int nMaxX = (nearestR == Integer.MAX_VALUE) ? gMaxX : mid(r.maxX, nearestR);
            tmp.add(new Bounds(nMinX, r.minY, nMaxX, r.maxY));
        }

        // ── 6. 第二轮：垂直方向拓展 ──
        // 挡板判断使用第一轮之后的 x 区间；斜对角格子此时会互为挡板，
        // 同样被中点规则隔开。
        List<Bounds> out = new ArrayList<>(tmp.size());
        for (Bounds r : tmp) {
            int nearestU = Integer.MIN_VALUE; // 上方最近挡板的下边缘
            int nearestD = Integer.MAX_VALUE; // 下方最近挡板的上边缘
            for (Bounds o : tmp) {
                if (o == r) continue;
                if (o.minX >= r.maxX || o.maxX <= r.minX) continue; // 无当前 x 重叠
                if (o.maxY <= r.minY) nearestU = Math.max(nearestU, o.maxY);
                else if (o.minY >= r.maxY) nearestD = Math.min(nearestD, o.minY);
            }
            int nMinY = (nearestU == Integer.MIN_VALUE) ? gMinY : mid(nearestU, r.minY);
            int nMaxY = (nearestD == Integer.MAX_VALUE) ? gMaxY : mid(r.maxY, nearestD);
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
