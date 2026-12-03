package top.kzre.krro.brush.util;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Function;

/**
 * FIFO 淘汰的并发安全缓存。
 *
 * <h3>淘汰语义</h3>
 * 键按<b>首次写入</b>的顺序被淘汰：容量已满时，最早写入且尚未被移除的键首先出队。
 * 对已存在键的 {@link #put(Object, Object)} 视为「更新值」，不改变其队列位置。
 *
 * <h3>并发语义</h3>
 * <ul>
 *   <li>内部 {@code map} 与 {@code queue} 的<b>所有</b>修改都在同一个监视器内完成，
 *       二者严格一致，不会出现「queue 有 key、map 无 key」或反向的撕裂。</li>
 *   <li>{@link #computeIfAbsent} 的 {@code loader} 在锁外执行。两个线程同时未命中
 *       时可能各自调用一次 loader（幂等结果取先写入者），这是以"极少数重复计算"
 *       换取"不阻塞其它键、支持递归重入"的取舍。</li>
 *   <li>{@link #computeIfAbsent} 允许在其 loader 内部再次调用本缓存方法
 *       （例如复合值由多个子项组成、子项也走同一缓存），因为监视器可重入。</li>
 * </ul>
 *
 * <h3>null 约定</h3>
 * 不支持 null 键或 null 值；{@link #get} 返回 null 即表示未命中。
 */
public class FIFOCache<K, V> {

    private final int maxSize;
    private final Map<K, V> cache = new HashMap<>();
    private final Deque<K> keys = new ArrayDeque<>();

    public FIFOCache(int maxSize) {
        if (maxSize <= 0) {
            throw new IllegalArgumentException("maxSize must be positive: " + maxSize);
        }
        this.maxSize = maxSize;
    }

    public int maxSize() {
        return maxSize;
    }

    /** 只读取；未命中返回 {@code null}。 */
    public synchronized V get(K key) {
        return cache.get(key);
    }

    /** 是否存在。 */
    public synchronized boolean containsKey(K key) {
        return cache.containsKey(key);
    }

    /**
     * 原子地「命中即返回，未命中则计算并写入」。
     * <p>容量已满时先按 FIFO 淘汰最早写入的键，再放入新键。</p>
     * <p>{@code loader} 返回 {@code null} 时不写入缓存，直接返回 {@code null}。</p>
     */
    public V computeIfAbsent(K key, Function<K, V> loader) {
        V hit = get(key);
        if (hit != null) {
            return hit;
        }

        V computed = loader.apply(key);
        if (computed == null) {
            return null;
        }

        synchronized (this) {
            V existing = cache.get(key);
            if (existing != null) {
                return existing;      // 并发下别人先写入，丢弃本次计算
            }
            evictIfFull();
            cache.put(key, computed);
            keys.addLast(key);
            return computed;
        }
    }

    /** 直接写入。键已存在时只更新值，不改变其队列位置。 */
    public synchronized void put(K key, V value) {
        if (value == null) {
            throw new NullPointerException("FIFOCache does not support null values");
        }
        if (cache.containsKey(key)) {
            cache.put(key, value);
            return;
        }
        evictIfFull();
        cache.put(key, value);
        keys.addLast(key);
    }

    /** 显式移除某个键；返回被移除的值或 {@code null}。 */
    public synchronized V remove(K key) {
        V removed = cache.remove(key);
        if (removed != null) {
            keys.remove(key);         // O(n)，仅显式移除用；dab 场景不调
        }
        return removed;
    }

    /** 清空。 */
    public synchronized void clear() {
        cache.clear();
        keys.clear();
    }

    /** 当前条目数。 */
    public synchronized int size() {
        return cache.size();
    }

    // ── 内部 ──

    /** 调用者必须已持有本对象监视器。 */
    private void evictIfFull() {
        while (cache.size() >= maxSize) {
            K oldest = keys.poll();
            if (oldest == null) {
                // 正常不会发生：cache 与 keys 始终同步维护。
                // 万一被并发 remove 撕裂到不同步，直接裁掉一个最老的 cache 条目兜底。
                cache.keySet().stream().findFirst().ifPresent(cache::remove);
                return;
            }
            cache.remove(oldest);
        }
    }
}