(ns top.kzre.krro.brush.stroke
  "笔触构建与渲染：完全基于 TiledCanvas。集成 mix 模块，支持动态混色。"
  (:require
   [taoensso.timbre :as log]
   [top.kzre.krro.brush.dab :as dab]
   [top.kzre.krro.brush.mix :as mix]
   [top.kzre.krro.brush.post :as post]
   [top.kzre.krro.core.resources :as resources])
  (:import
    (java.util List Set)
    (java.util.concurrent ConcurrentHashMap ForkJoinTask RecursiveAction)
    (top.kzre.colorutils.color RGB)
    (top.kzre.krro.brush
      Bounds
      PixelBlock
      PixelPostprocessor
      Stroke
      StrokeUtil)
    (top.kzre.krro.util.tile TiledCanvas)))

(def ^:private black-color (RGB/rgba 0 0 0 1))

(defn- ensure-float-array [v]
  (if (instance? resources/float-array-class v)
    v
    (float-array v)))

;; ── 渲染辅助 ─────────────────────────────────────
(defn- process-dab-point [params]
  (-> params
      (update :x #(int (Math/round (double %))))
      (update :y #(int (Math/round (double %))))))

(defn- process-brush-spec [brush-spec]
  (update brush-spec
          :color
          (fn [c]
            (if c
              (ensure-float-array c)
              black-color))))

(defn make-post-processor
  [dab-mask brush-spec dab-point ^TiledCanvas canvas]
  (reify PixelPostprocessor
    (process [_ rgba]
      (post/apply-post-pipeline
        rgba canvas brush-spec
        dab-mask dab-point))))

;; ── 单个 dab 渲染（直接操作 TiledCanvas） ─────────
(defn- render-dab!
  [^TiledCanvas out-canvas brush dab-point fg-color]
  (let [point (process-dab-point dab-point)
        ^PixelBlock dab-mask (dab/gen-dab brush point)
        blend-mode (:blend-mode brush :normal)
        dab-opacity (:opacity brush 1.0)
        post-processor (make-post-processor dab-mask brush point out-canvas)
        ;; 直接调用 Stroke 的新方法，由 Java 侧处理拷贝与合并
        dirty-set
        (StrokeUtil/stampDab
          out-canvas
          dab-mask
          (int (:x point)) (int (:y point))
          fg-color
          (name blend-mode)
          (float dab-opacity)
          post-processor)]
    (set dirty-set)))

(defn- render-dab-mixed!
  [out-canvas brush-spec stroke-v]
  (let [[dirty-tiles _mix-state]
        (reduce (fn [[dirty mix-state] dab-point]
                  (let [[fg-color mix-state']
                        (mix/mix brush-spec dab-point mix-state out-canvas)
                        dab-dirty
                        (render-dab! out-canvas brush-spec dab-point fg-color)]
                    [(into dirty dab-dirty) mix-state']))
                [#{} {}]
                stroke-v)]
    [out-canvas dirty-tiles]))

(defn- gen-dab
  [out-canvas brush-spec dab-point]
  (try
    (let [point (process-dab-point dab-point)
          dab-mask (dab/gen-dab brush-spec point)
          post-processor (make-post-processor dab-mask brush-spec point out-canvas)
          cx (int (:x point))
          cy (int (:y point))
          bounds (Bounds/fromDab dab-mask cx cy)]
      {:dab-mask dab-mask
       :dab-point point
       :cx cx
       :cy cy
       :post-processor post-processor
       :bounds bounds})
    (catch Exception e
      (log/error "failed to gen dab" e)
      nil)))

(defn- stamp-block!
  [out-canvas bounds
   {:keys [dab-mask post-processor
           cx cy]}
   {:keys [color blend-mode opacity]}]
  (let [dab-opacity (or opacity 1.0)]
    (StrokeUtil/stampDab
      out-canvas
      dab-mask
      cx cy
      color
      (name blend-mode)
      (float dab-opacity)
      post-processor
      bounds)))

(defn- render-dab-par!
  [^TiledCanvas out-canvas brush-spec stroke-v]
  (if (empty? stroke-v)
    [out-canvas #{}]
    (let [dabs      (keep #(gen-dab out-canvas brush-spec %) stroke-v)
          bounds-v  (mapv :bounds dabs)
          cells     (Bounds/arrange bounds-v)
          dirty-set (ConcurrentHashMap/newKeySet)
          tasks
          (mapv
            (fn [^Bounds bounds]
              (proxy [RecursiveAction] []
                (compute []
                  (doseq [dab dabs]
                    (try
                      (let [s (stamp-block!
                                out-canvas bounds
                                dab brush-spec)]
                        (when s (.addAll ^Set dirty-set s)))
                      (catch Exception e
                        (log/error e "failed to stamp dab")))))))
            cells)]
      (ForkJoinTask/invokeAll ^List tasks)
      [out-canvas (set dirty-set)])))

(defn render-stroke
  [^TiledCanvas canvas ^Stroke stroke]
  (let [out-canvas (.copy canvas)
        brush-spec  (process-brush-spec (.getBrushSpec stroke))
        stroke-v (.getStroke stroke)]
    (if (mix/no-mix? brush-spec)
      ;; 没有mix的话，就能进行并行加速
      (render-dab-par! out-canvas brush-spec stroke-v)
      (render-dab-mixed! out-canvas brush-spec stroke-v))))