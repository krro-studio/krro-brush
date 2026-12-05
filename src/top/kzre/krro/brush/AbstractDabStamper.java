package top.kzre.krro.brush;

import top.kzre.colorutils.blend.Blend;
import top.kzre.krro.util.math.KMath;
import top.kzre.krro.util.tile.Canvas;

import java.util.Collections;
import java.util.Set;

public abstract class AbstractDabStamper {
    protected final Canvas canvas;
    protected final PixelBlock dab;
    protected final int cx;
    protected final int cy;
    protected final float[] fgColor;
    protected final String blendMode;
    /** 笔触整体不透明度，最终合成时乘一次。 */
    protected final float opacity;
    /** 每个 dab 的覆盖强度（流量），控制累积速度。 */
    protected final float flow;
    protected final PixelPostprocessor postProcessor;
    protected final Long tile;
    protected final boolean antiAlias;
    protected final Bounds bounds;
    protected final int tileSize;
    protected AbstractDabStamper(Canvas canvas, PixelBlock dab, int cx, int cy,
                             float[] fgColor, String blendMode,
                             float opacity, float flow,
                             PixelPostprocessor postProcessor, Long tile,
                             boolean antiAlias) {
        this.canvas = canvas;
        this.dab = dab;
        this.cx = cx;
        this.cy = cy;
        this.fgColor = fgColor;
        this.blendMode = blendMode;
        this.opacity = opacity;
        this.flow = flow;
        this.postProcessor = postProcessor;
        this.tile = tile;
        this.antiAlias = antiAlias;
        this.tileSize = canvas.getTileSize();
        this.bounds = Bounds.fromTile(tile, tileSize);
    }


    /**
     * 打一个 dab。
     *
     * <p>Wash：主画布被视为“笔触开始前的干净备份”，本方法先把 dab 按 flow
     * 累积到 strokeCanvas，再把 <b>整个 strokeCanvas</b> 按 opacity 合成回主画布。
     * 因此主画布上始终是“干净背景 + 整笔累积”的正确结果。</p>
     *
     * <p>Build-up：直接把 dab 混合到主画布（主画布由调用方持久维护）。</p>
     *
     */
    public void stamp() {
        if (isOutOfBounds()) {
            return ;
        }
        if (opacity <= 0 || flow <= 0){
            return;
        }
        // Build-up：直接写主画布
         doStamp();
    }

    protected abstract void doStamp();



    protected boolean isOutOfBounds() {
        final int maskW = dab.width;
        final int maskH = dab.height;
        final int halfW = maskW / 2;
        final int halfH = maskH / 2;

        final int minX = bounds.minX, minY = bounds.minY;
        final int maxX = bounds.maxX + 1, maxY = bounds.maxY + 1;

        // AABB 早退
        return (cx + halfW + 1 < minX && cy + halfH + 1 < minY)
                || (cx - halfW - 1 >= maxX && cy - halfH - 1 >= maxY);
    }

    public static abstract class BuilderBase {
        protected Canvas canvas;
        protected PixelBlock dab;
        protected Integer cx, cy;
        protected float[] color;
        protected String blendMode = Blend.NORMAL;
        protected float opacity = 1.0f;
        protected float flow = 1.0f;
        protected PixelPostprocessor postProcessor;
        protected Long tile;
        protected boolean antiAlias = false;


        protected BuilderBase() {
        }

        public BuilderBase canvas(Canvas c) {
            this.canvas = c;
            return this;
        }

        public BuilderBase dab(PixelBlock d) {
            this.dab = d;
            return this;
        }

        public BuilderBase center(int cx, int cy) {
            this.cx = cx;
            this.cy = cy;
            return this;
        }

        public BuilderBase color(float[] c) {
            this.color = c;
            return this;
        }

        public BuilderBase blendMode(String m) {
            this.blendMode = m;
            return this;
        }

        /**
         * 笔触整体不透明度，取值 [0,1]，默认 1。
         */
        public BuilderBase opacity(float o) {
            this.opacity = o;
            return this;
        }

        /**
         * 每个 dab 的流量/覆盖强度，控制累积速度，取值 [0,1]，默认 1。
         */
        public BuilderBase flow(float f) {
            this.flow = f;
            return this;
        }

        public BuilderBase postProcessor(PixelPostprocessor p) {
            this.postProcessor = p;
            return this;
        }

        public BuilderBase tile(Long b) {
            this.tile = b;
            return this;
        }

        public BuilderBase antiAlias(boolean a) {
            this.antiAlias = a;
            return this;
        }

        public AbstractDabStamper build() {
            if (canvas == null) throw new IllegalStateException("canvas 未设置");
            if (dab == null) throw new IllegalStateException("dab 未设置");
            if (cx == null || cy == null) throw new IllegalStateException("center 未设置");
            if (color == null || color.length < 4) throw new IllegalStateException("fgColor 非法");
            if (blendMode == null || blendMode.trim().isEmpty()) throw new IllegalStateException("blendMode 未设置");
            if (tile == null) throw new IllegalStateException("tile 未设置");
            if (dab.width <= 0 || dab.height <= 0 || dab.data == null
                    || dab.data.length < (long) dab.width * dab.height)
                throw new IllegalStateException("dab 尺寸或数据非法");

            opacity = KMath.clamp01(opacity);
            flow = KMath.clamp01(flow);
           return doBuild();
        }

        protected abstract AbstractDabStamper doBuild();
    }
}
