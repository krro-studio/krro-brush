package top.kzre.krro.brush;

import clojure.lang.*;

import java.util.IdentityHashMap;

/**
 * 抽象笔触，根据笔刷配置转换笔触参数
 */
public abstract class AbstractStroke implements Stroke {
    private final DynamicsMapper mapper = DynamicsMapper.instance();

    private final IPersistentMap brushSpec;
    protected final IdentityHashMap<PointerEvent, IPersistentMap> paramsCache;
    protected AbstractStroke(IPersistentMap brushSpec,
                             IdentityHashMap<PointerEvent, IPersistentMap> paramsCache) {
        this.brushSpec = brushSpec;
        this.paramsCache = paramsCache;
    }

    @Override
    public IPersistentCollection getStroke() {
        int n = this.size();
        int start = 0;
        return getStroke(start, n);
    }

    public IPersistentCollection getStroke(int start, int end) {
        IPersistentCollection result = PersistentVector.create();
        for (int i = start; i < end; i++) {
            PointerEvent e = this.getEvent(i);
            result = RT.conj(result, getStrokeEvent(e));
        }
        return result;
    }

    public IPersistentMap getStrokeEvent(PointerEvent e) {
        return paramsCache.computeIfAbsent(e, k -> mapper.map(k, brushSpec, this));
    }

    @Override
    public IPersistentMap getBrushSpec(){
        return this.brushSpec;
    }

    public Stroke last(int n) {
        return StrokeView.last(this, n);
    }

    public Stroke last() {
        return StrokeView.last(this, 1);
    }

    public Stroke first(int n) {
        return StrokeView.first(this, n);
    }

    public Stroke first() {
        return StrokeView.first(this, 1);
    }
}
