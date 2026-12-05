package top.kzre.krro.brush;

/**
 * 像素堆积
 */
public enum BuildupMode {
    /**
     * 冲染，本次笔触不重复写入
     */
    WASH,
    /**
     * 堆积，笔触会重复写入，这种时候spacing的控制就很重要了
     */
    BUILDUP,
}
