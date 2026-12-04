(ns top.kzre.krro.brush.post
  "后处理器：基于 color-utils 的 float[] 颜色。
   直接操作画布数组 data。"
  (:require [top.kzre.krro.brush.util :as util])
  (:import (top.kzre.colorutils.color RGB)
           (top.kzre.krro.brush PixelBlock)
           (top.kzre.krro.util.math KMath)))

(defmulti apply-post-effect
          (fn [effect
               _pixel _canvas _brush-spec
               _dab-mask  _dab-point]
            (:type effect)))

;; ── 水彩边缘效果 ──────────────────────────────────────
(defmethod apply-post-effect :watercolor-edge
  [effect
   pixel _canvas _brush-spec
   ^PixelBlock dab-mask dab-point]
  (let [intensity (float (or (:intensity effect) 0.5))
        alpha     (RGB/alpha pixel)          ;; float
        px        (:x dab-point)
        py        (:y dab-point)]
    (if (and dab-mask (> alpha 0.01) (< alpha 0.99))
      (let [w (.-width dab-mask)
            h (.-height dab-mask)
            data (.-data dab-mask)
            left   (if (> px 0) (aget data (+ (dec px) (* py w))) alpha)
            right  (if (< px (dec w)) (aget data (+ (inc px) (* py w))) alpha)
            up     (if (> py 0) (aget data (+ px (* (dec py) w))) alpha)
            down   (if (< py (dec h)) (aget data (+ px (* (inc py) w))) alpha)
            grad (float (Math/sqrt (+ (Math/pow (- right left) 2)
                                      (Math/pow (- down up) 2))))
            raw-factor (* grad 5.0 intensity alpha)
            edge-factor (KMath/clamp01 raw-factor)
            r (aget pixel 0)
            g (aget pixel 1)
            b (aget pixel 2)
            ;; 向黑色混合
            darken (fn [c] (* c (- 1.0 edge-factor)))]
        (RGB/rgba (darken r) (darken g) (darken b) alpha))
      pixel)))

;; ── 纸纹合成效果 ──────────────────────────────────────
(defmethod apply-post-effect :paper-texture
  [effect
   pixel _canvas brush-spec
   _dab-mask dab-point]
  (let [strength (float (or (:strength effect) 0.2))
        paper-texture (util/get-or :texture effect brush-spec)
        x (:x dab-point)
        y (:y dab-point)
        paper (or paper-texture {:width 0 :height 0 :data (float-array 0)})
        pw (:width paper) ph (:height paper)
        pdata (:data paper)
        tx (mod x pw)
        ty (mod y ph)
        tex-val (if (and (>= tx 0) (< tx pw) (>= ty 0) (< ty ph))
                  (aget pdata (+ tx (* ty pw)))
                  0.5)
        factor (- 1.0 (* strength tex-val))
        r (aget pixel 0)
        g (aget pixel 1)
        b (aget pixel 2)
        ;; TODO HDR 支持
        new-r (KMath/clamp01 (* r factor))
        new-g (KMath/clamp01 (* g factor))
        new-b (KMath/clamp01 (* b factor))]
    (RGB/rgba new-r new-g new-b (RGB/alpha pixel))))

;; ── 默认直通 ──────────────────────────────────────────
(defmethod apply-post-effect :default
  [_ pixel _ _ _ _]
  pixel)

;; ── 管线驱动 ──────────────────────────────────────────
(defn apply-post-pipeline
  "按顺序应用后处理效果。
   rgba     - 当前 RGBA 数组 float[4]
   canvas      - 画布
   dab-mask  - dab 遮罩 {:width :height :canvas}
   brush-spec - 笔刷定义
   dab-point    - 当前 dab 参数，包含 :x, :y"
  [rgba canvas brush-spec
   dab-mask dab-point]
  (let [post-spec (:post-spec brush-spec)]
    (reduce (fn [pixel effect]
              (apply-post-effect
                effect
                pixel canvas brush-spec dab-mask dab-point))
            rgba
            post-spec)))