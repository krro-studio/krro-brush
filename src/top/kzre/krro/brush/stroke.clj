(ns top.kzre.krro.brush.stroke
  "笔触构建与渲染：完全基于 TiledCanvas。集成 mix 模块，支持动态混色。"
  (:require
   [taoensso.timbre :as log]
   [top.kzre.krro.brush.dab :as dab]
   [top.kzre.krro.brush.mix :as mix]
   [top.kzre.krro.brush.post :as post]
   [top.kzre.krro.brush.spec :as brush.spec]
   [top.kzre.krro.brush.taper :as taper])
  (:import
   (java.util List Set)
   (java.util.concurrent ConcurrentHashMap ForkJoinTask RecursiveAction)
   (top.kzre.krro.brush
    Bounds
    PixelBlock
    PixelPostprocessor
    Stroke
    StrokeUtil)
   (top.kzre.krro.util.tile TiledCanvas)))

;; ── 渲染辅助 ─────────────────────────────────────
(defn- process-dab-point [dab-point]
  (-> dab-point
      (update :x #(int (Math/round (double %))))
      (update :y #(int (Math/round (double %))))))

(defn- process-brush-spec [brush-spec]
  (assoc brush-spec :color (brush.spec/get-color brush-spec)))

(defn make-post-processor
  [^PixelBlock dab-mask brush-spec dab-point ^TiledCanvas canvas]
  (reify PixelPostprocessor
    (process [_ rgba]
      (post/apply-post-pipeline rgba canvas brush-spec dab-mask dab-point))))

;; ── 单 dab 渲染（串行混合路径） ──────────────────
(defn- render-dab!
  [^TiledCanvas canvas brush-spec dab-point fg-color]
  (let [point (process-dab-point dab-point)
        ^PixelBlock dab-mask (dab/gen-dab brush-spec point)
        blend-mode     (brush.spec/get-blend-mode brush-spec)
        ;; 默认不开启抗ssaa锯齿
        antialias?     (brush.spec/get-antialias brush-spec )
        dab-opacity    (brush.spec/get-opacity brush-spec)
        post-processor (make-post-processor dab-mask brush-spec point canvas)
        dirty-set
        (StrokeUtil/stampDab
          canvas dab-mask
          (int (:x point)) (int (:y point))
          fg-color
          (name blend-mode)
          (float dab-opacity)
          post-processor
          (boolean antialias?))]
    (set dirty-set)))

(defn- render-dab-mixed!
  [out-canvas brush-spec dab-points
   {:keys [mix-state]
    :or {mix-state {}}}]
  (let [[dirty-tiles mix-state]
        (reduce (fn [[dirty mix-state] dab-point]
                  (let [[fg-color mix-state']
                        (mix/mix brush-spec dab-point mix-state out-canvas)
                        dab-dirty
                        (render-dab! out-canvas brush-spec dab-point fg-color)]
                    [(into dirty dab-dirty) mix-state']))
                [#{} mix-state]
                dab-points)]
    {:dirty-tiles dirty-tiles
     :mix-state mix-state}))

;; ── dab 预生成 ───────────────────────────────────
(defn- gen-dab
  [^TiledCanvas out-canvas brush-spec dab-point]
  (try
    (let [point (process-dab-point dab-point)
          ^PixelBlock dab-mask (dab/gen-dab brush-spec point)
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
      (log/error e "failed to gen dab")
      nil)))

(defn- stamp-block!
  [^TiledCanvas out-canvas ^Bounds bounds
   {:keys [dab-mask post-processor cx cy]}
   brush]
  (StrokeUtil/stampDab
    out-canvas
    dab-mask
    (int cx) (int cy)
    (brush.spec/get-color brush)
    (name (brush.spec/get-blend-mode brush))
    (float (brush.spec/get-opacity brush))
    post-processor
    bounds
    (boolean (brush.spec/get-antialias brush))))

;; ── 并行路径（无 mix） ───────────────────────────
(defn- render-dab-par!
  [^TiledCanvas out-canvas brush-spec dab-points]
  (if (empty? dab-points)
    [out-canvas #{}]
    (let [dabs      (keep #(gen-dab out-canvas brush-spec %) dab-points)
          bounds-v  (mapv :bounds dabs)
          cells     (Bounds/arrange bounds-v 1)
          dirty-set (ConcurrentHashMap/newKeySet)
          tasks
          (mapv
            (fn [^Bounds c]
              (proxy [RecursiveAction] []
                (compute []
                  (doseq [d dabs]
                    (try
                      (let [s (stamp-block! out-canvas c d brush-spec)]
                        (when s (.addAll ^Set dirty-set s)))
                      (catch Exception e
                        (log/error e "failed to stamp dab")))))))
            cells)]
      (ForkJoinTask/invokeAll ^List tasks)
      ;; 没有需要继承的状态
      {:dirty-tiles (set dirty-set)})))

(defn render-stroke
  "返回{:keys [dirty-tiles canvas mix-state}"
  [^TiledCanvas canvas ^Stroke stroke
   ;; 可选的状态参数
   & [state]]
  (let [out-canvas (.copy canvas)
        brush-spec (process-brush-spec (.getBrushSpec stroke))
        dab-points   (taper/taper-events
                       (.getStroke stroke)
                       ;; taper 参数带前缀，直接用顶级scope
                       brush-spec)
        result
        (if (mix/no-mix? brush-spec)
          (render-dab-par! out-canvas brush-spec dab-points)
          (render-dab-mixed! out-canvas brush-spec dab-points state))]
    (assoc result :canvas out-canvas)))