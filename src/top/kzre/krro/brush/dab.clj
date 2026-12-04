(ns top.kzre.krro.brush.dab
  "笔尖生成器：内部用 ShapeGen 生成 ShapeMask，立刻转成 PixelBlock 返回。
   边缘 fade / mask-type 已在生成阶段烘焙进 data，下游只认 PixelBlock。"
  (:require
    [top.kzre.krro.brush.util :as util])
  (:import
    (java.util.function Function)
    (top.kzre.colorutils.blend Blend)
    (top.kzre.colorutils.color RGB)
    (top.kzre.krro.brush PixelBlock)
    (top.kzre.krro.brush.util FIFOCache)
    (top.kzre.pixelshape
      CircleGen CircleParams
      EllipseGen EllipseParams
      PolygonGen PolygonParams
      StarGen StarParams
      RectangleGen RectangleParams
      DiamondGen DiamondParams
      TrapezoidGen TrapezoidParams
      TeardropGen TeardropParams
      CrescentGen CrescentParams
      MaskType
      PixelShape
      ShapeMask)))

(defonce ^:private ^FIFOCache dab-cache (FIFOCache. 256))


(defn- kw->mask-type [kw]
  (case kw
    :hard     MaskType/HARD
    :soft     MaskType/SOFT
    :gaussian MaskType/GAUSSIAN
    MaskType/SOFT))

(defn get-mask-type
  "默认走hard+边缘虚化"
  [dab-spec]
  (get dab-spec :mask-type :hard))

(defn get-edge-fade
  "默认是启用边缘虚化的"
  [dab-spec]
  (get dab-spec :edge-fade 2))

(defn get-blend-mode
  "dab 生成如果是多图形缓和，默认走 multiply 正片叠底"
  [dab-spec]
  (get dab-spec :blend-mode :multiply))

(defn get-radius
  "先从 dap-point 下手，可能存在 map，或者taper 的覆盖值"
  [dab-point brush-spec]
  (or (:radius dab-point)
      (:radius brush-spec)
      10))

;; ── ShapeMask → PixelBlock（唯一的转换点） ──────────
(defn- mask->block
  ^PixelBlock  [^ShapeMask m]
  (let [w (.getWidth m)
        h (.getHeight m)]
    (PixelBlock. w h (.getData m))))

;; ── 缓存键：包含 mask-type 与 edge-fade ─────────────
(defn- cache-key
  [dab-spec params]
  (let [dab-type (get dab-spec :type :circle)
        mt       (get-mask-type dab-spec)
        ef       (get-edge-fade dab-spec)]
    (case dab-type
      (:circle :ellipse :star :polygon
        :rectangle :diamond :trapezoid :teardrop :crescent)
      [dab-type
       (get params :radius 10.0)
       mt ef
       (when (#{:ellipse :star :polygon :rectangle :diamond :trapezoid :teardrop :crescent} dab-type)
         (get params :angle 0.0))
       (when (= dab-type :star)
         [(get dab-spec :points 5) (get dab-spec :inner-ratio 0.5)])
       (when (= dab-type :polygon)
         (get dab-spec :sides 6))
       (when (= dab-type :ellipse)
         [(get params :radius-x (get params :radius 10.0))
          (get params :radius-y (get params :radius 10.0))])
       (when (= dab-type :rectangle)
         [(get dab-spec :half-width 10.0)
          (get dab-spec :half-height 10.0)
          (get dab-spec :corner-radius 0.0)])
       (when (= dab-type :diamond)
         [(get dab-spec :half-width 10.0)
          (get dab-spec :half-height 10.0)])
       (when (= dab-type :trapezoid)
         [(get dab-spec :top-half-width 5.0)
          (get dab-spec :bottom-half-width 10.0)
          (get dab-spec :half-height 10.0)])
       (when (= dab-type :teardrop)
         [(get dab-spec :tail-length 20.0)])
       (when (= dab-type :crescent)
         [(get dab-spec :outer-radius 10.0)
          (get dab-spec :inner-radius 5.0)
          (get dab-spec :inner-offset 3.0)])]

      :image
      (let [img (:image-data dab-spec)]
        [dab-type (get params :radius 10.0) mt ef
         (get params :scale-x 1.0) (get params :scale-y 1.0)
         (get params :angle 0.0) (hash img)])

      :custom
      [dab-type (get params :radius 10.0) mt ef (hash (:custom-fn dab-spec))]

      :splatter
      [:splatter (get params :radius 10.0) mt ef
       (get dab-spec :splatter-count 20)
       (get dab-spec :splatter-size 0.3)
       (get dab-spec :seed (hash dab-spec))]

      :dual
      (let [p (get dab-spec :primary)
            s (get dab-spec :secondary)]
        [:dual (cache-key p params) (cache-key s params)
         (get dab-spec :dual-blend :multiply)])

      :texture-stamp
      [dab-type (get params :radius 10.0) mt ef (hash (:texture-data dab-spec))]

      [dab-type (get params :radius 10.0) mt ef dab-spec])))

(defmulti gen-dab*
          (fn [brush-spec _params]
            (get (:dab brush-spec) :type :circle)))

(defn- gen-dab-cached
  [brush-spec params]
  (let [key (cache-key (:dab brush-spec) params)]
    (.computeIfAbsent dab-cache key
                      (reify Function
                        (apply [_ _k]
                          (gen-dab* brush-spec params))))))

;; ── 核心形状：ShapeGen → ShapeMask → PixelBlock ─────

(defmethod gen-dab* :circle [brush-spec dab-point]
  (let [{:keys [dab]} brush-spec
        radius (float (get-radius dab-point brush-spec))
        mt (kw->mask-type (get-mask-type dab))
        ef (get-edge-fade dab)]
    (mask->block (.gen CircleGen/INSTANCE (CircleParams. radius mt ef)))))

(defmethod gen-dab* :ellipse [brush-spec dab-point]
  (let [{:keys [dab]} brush-spec
        rx (float (get dab-point :radius-x (get-radius dab-point brush-spec)))
        ry (float (get dab-point :radius-y (get-radius dab-point brush-spec)))
        angle (float (get dab-point :angle 0.0))
        mt (kw->mask-type (get-mask-type dab))
        ef (get-edge-fade dab)]
    (mask->block (.gen EllipseGen/INSTANCE (EllipseParams. rx ry angle mt ef)))))

(defmethod gen-dab* :polygon [brush-spec dab-point]
  (let [{:keys [dab]} brush-spec
        radius (float (get-radius dab-point brush-spec))
        sides (int (get dab :sides 6))
        angle (float (get dab-point :angle 0.0))
        mt (kw->mask-type (get-mask-type dab))
        ef (get-edge-fade dab)]
    (mask->block (.gen PolygonGen/INSTANCE (PolygonParams. radius sides angle mt ef)))))

(defmethod gen-dab* :star [brush-spec dab-point]
  (let [{:keys [dab]} brush-spec
        radius (float (get-radius dab-point brush-spec))
        points (int (get dab :points 5))
        inner-ratio (float (get dab :inner-ratio 0.5))
        angle (float (get dab-point :angle 0.0))
        mt (kw->mask-type (get-mask-type dab))
        ef (get-edge-fade dab)]
    (mask->block (.gen StarGen/INSTANCE
                   (StarParams. radius points inner-ratio angle mt ef)))))

(defmethod gen-dab* :rectangle [brush-spec dab-point]
  (let [{:keys [dab]} brush-spec
        half-w (float (get dab :half-width 10.0))
        half-h (float (get dab :half-height 10.0))
        corner (float (get dab :corner-radius 0.0))
        angle (float (get dab-point :angle 0.0))
        mt (kw->mask-type (get-mask-type dab))
        ef (get-edge-fade dab)]
    (mask->block (.gen RectangleGen/INSTANCE
                   (RectangleParams. half-w half-h corner angle mt ef)))))

(defmethod gen-dab* :diamond [brush-spec dab-point]
  (let [{:keys [dab]} brush-spec
        half-w (float (get dab :half-width 10.0))
        half-h (float (get dab :half-height 10.0))
        angle (float (get dab-point :angle 0.0))
        mt (kw->mask-type (get-mask-type dab))
        ef (get-edge-fade dab)]
    (mask->block (.gen DiamondGen/INSTANCE
                   (DiamondParams. half-w half-h angle mt ef)))))

(defmethod gen-dab* :trapezoid [brush-spec dab-point]
  (let [{:keys [dab]} brush-spec
        top (float (get dab :top-half-width 5.0))
        bottom (float (get dab :bottom-half-width 10.0))
        half-h (float (get dab :half-height 10.0))
        angle (float (get dab-point :angle 0.0))
        mt (kw->mask-type (get-mask-type dab))
        ef (get-edge-fade dab)]
    (mask->block (.gen TrapezoidGen/INSTANCE
                   (TrapezoidParams. top bottom half-h angle mt ef)))))

(defmethod gen-dab* :teardrop [brush-spec dab-point]
  (let [{:keys [dab]} brush-spec
        radius (float (get-radius dab-point brush-spec))
        tail (float (get dab :tail-length 20.0))
        angle (float (get dab-point :angle 0.0))
        mt (kw->mask-type (get-mask-type dab))
        ef (get-edge-fade dab)]
    (mask->block (.gen TeardropGen/INSTANCE
                   (TeardropParams. radius tail angle mt ef)))))

(defmethod gen-dab* :crescent [brush-spec dab-point]
  (let [{:keys [dab]} brush-spec
        outer (float (get dab :outer-radius 10.0))
        inner (float (get dab :inner-radius 5.0))
        offset (float (get dab :inner-offset 3.0))
        angle (float (get dab-point :angle 0.0))
        mt (kw->mask-type (get-mask-type dab))
        ef (get-edge-fade dab)]
    (mask->block (.gen CrescentGen/INSTANCE
                   (CrescentParams. outer inner offset angle mt ef)))))

;; ── 非 ShapeGen 形状：旧 PixelShape 生成 float[] → ShapeMask → PixelBlock ──

(defmethod gen-dab* :image [brush-spec dab-point]
  (let [{:keys [dab]} brush-spec
        radius (float (get-radius dab-point brush-spec))
        img-data (get dab :image-data)
        scale-x (float (get dab-point :scale-x 1.0))
        scale-y (float (get dab-point :scale-y 1.0))
        angle (float (get dab-point :angle 0.0))
        size (int (* 2 radius))
        ef (get-edge-fade dab)
        arr (if img-data
              (PixelShape/fromImage size (float-array (:data img-data))
                                    (:width img-data) (:height img-data)
                                    scale-x scale-y angle)
              (PixelShape/circle size radius (kw->mask-type (get-mask-type dab))))]
    (mask->block (ShapeMask/edgeFade arr size size ef))))

(defmethod gen-dab* :splatter [brush-spec dab-point]
  (let [{:keys [dab]} brush-spec
        radius (float (get-radius dab-point brush-spec))
        count (int (get dab :splatter-count 20))
        spot-size (float (get dab :splatter-size 0.3))
        seed (long (get dab :seed (hash dab)))
        size (int (* 2 radius))
        mt (kw->mask-type (get-mask-type dab))
        ef (get-edge-fade dab)
        arr (PixelShape/splatter size radius count spot-size mt seed)]
    (mask->block (ShapeMask/edgeFade arr size size ef))))

(defmethod gen-dab* :texture-stamp [brush-spec dab-point]
  (let [{:keys [dab]} brush-spec
        radius (float (get-radius dab-point brush-spec))
        tex-data (get dab :texture-data)
        size (int (* 2 radius))
        mt (kw->mask-type (get-mask-type dab))
        ef (get-edge-fade dab)]
    (if tex-data
      (let [tex-arr (PixelShape/fromImage size (float-array (:data tex-data))
                                          (:width tex-data) (:height tex-data)
                                          1.0 1.0 0.0)
            mask-arr (PixelShape/circle size radius mt)
            n (count tex-arr)
            result (float-array n)]
        (dotimes [i n]
          (aset result i (float (* (aget tex-arr i) (aget mask-arr i)))))
        (mask->block (ShapeMask/edgeFade result size size ef)))
      (gen-dab* (assoc brush-spec :dab (assoc dab :type :circle)) dab-point))))

(defmethod gen-dab* :dual [brush-spec dab-point]
  (let [{:keys [dab]} brush-spec
        primary-spec (:primary dab)
        secondary-spec (:secondary dab)
        blend-mode (get-blend-mode dab)
        ^PixelBlock primary   (gen-dab-cached (assoc brush-spec :dab primary-spec) dab-point)
        ^PixelBlock secondary (gen-dab-cached (assoc brush-spec :dab secondary-spec) dab-point)
        size (.width primary)
        p-data (.data primary)
        s-data (.data secondary)
        data (float-array (* size size))]
    (dotimes [i (* size size)]
      (let [a1 (float (aget p-data i))
            a2 (float (aget s-data i))
            c1 (RGB/rgb a1 a1 a1)
            c2 (RGB/rgb a2 a2 a2)
            blended (Blend/blend (name blend-mode) c1 c2)
            a (aget blended 0)]
        (aset data i a)))
    (PixelBlock/square size data)))

(defmethod gen-dab* :custom [brush-spec dab-point]
  (let [{:keys [dab]} brush-spec
        f (:custom-fn dab)]
    (if f
      (let [size (int (* 2 (float (get-radius dab-point brush-spec))))
            center (/ size 2.0)
            data (float-array (* size size))
            ef (get-edge-fade dab)]
        (doseq [y (range size) x (range size)]
          (let [nx (/ (- x center) center)
                ny (/ (- y center) center)
                alpha (f nx ny)]
            (aset data (+ x (* y size)) (float (max 0.0 (min 1.0 alpha))))))
        (mask->block (ShapeMask/edgeFade data size size ef)))
      (gen-dab* (assoc brush-spec :dab {:type :circle, :mask-type :soft}) dab-point))))

(defmethod gen-dab* :default [brush-spec dab-point]
  (throw (ex-info "Unknown dab type." {:brush brush-spec :params dab-point})))

(defn gen-dab
  "生成 PixelBlock（带缓存）。边缘虚化已烘焙进 data。"
  [brush-spec dab-point]
  (gen-dab-cached brush-spec dab-point))