(ns top.kzre.krro.brush.stroke
  "笔触构建与渲染：完全基于 TiledCanvas。集成 mix 模块，支持动态混色。"
  (:require
   [taoensso.timbre :as log]
   [taoensso.tufte :as p]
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
      BuildupMode DabStamper
      PixelBlock PixelPostprocessor
      Stroke Utils)
    (top.kzre.krro.util.tile TiledCanvas)))

(defn- kw->build-mode [kw]
  (case kw
    :buildup BuildupMode/BUILDUP
    BuildupMode/WASH))

(defn- make-stroke-layer
  "Stamp 遮罩画布"
  [^TiledCanvas canvas]
  (DabStamper/createStrokeCanvas (.getTileSize canvas)))

(defn get-stroke-canvas [state]
  (:stroke-canvas state))

(defn- ensure-stroke-canvas [state canvas]
  (if (get-stroke-canvas state)
    state
    (assoc state :stroke-canvas (make-stroke-layer canvas))))

(defn- process-state [state brush-spec canvas]
  (let [state (or state {})]
    (cond->
      state
      ;; 堆积模式为 wash 时候确保maskCanvas
      (= :wash (brush.spec/get-buildup-mode brush-spec))
      (ensure-stroke-canvas canvas))))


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
  [^TiledCanvas canvas brush-spec dab-point fg-color state]
  (let [point (process-dab-point dab-point)
        ^PixelBlock dab-mask (dab/gen-dab brush-spec point)
        post-processor (make-post-processor dab-mask brush-spec point canvas)
        dirty-set
        (-> (DabStamper/builder)
            (.canvas canvas)
            (.dab dab-mask)
            (.color fg-color)
            (.center (int (:x point)) (int (:y point)))
            (.bounds Bounds/UNBOUNDED)
            (.blendMode (name (brush.spec/get-blend-mode brush-spec)))
            (.opacity (float (brush.spec/get-opacity brush-spec)))
            (.flow (float (brush.spec/get-flow brush-spec)))
            (.postProcessor post-processor)
            (.antiAlias (boolean (brush.spec/get-antialias brush-spec)))
            (.buildupMode (kw->build-mode (brush.spec/get-buildup-mode brush-spec)))
            (.strokeCanvas (get-stroke-canvas state))
            (.build)
            (.stamp))]
    (set dirty-set)))

(defn- render-dab-mixed!
  [out-canvas brush-spec dab-points
   {:keys [mix-state]
    :or {mix-state {}}
    :as state}]
  (let [[dirty-tiles mix-state]
        (reduce (fn [[dirty mix-state] dab-point]
                  (let [[fg-color mix-state']
                        (mix/mix brush-spec dab-point mix-state out-canvas)
                        dab-dirty
                        (render-dab! out-canvas brush-spec dab-point fg-color state)]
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
   brush-spec state]
  (-> (DabStamper/builder)
      (.canvas out-canvas)
      (.dab dab-mask)
      (.center (int cx) (int cy))
      (.bounds bounds)
      (.color (brush.spec/get-color brush-spec))
      (.blendMode (name (brush.spec/get-blend-mode brush-spec)))
      (.opacity (float (brush.spec/get-opacity brush-spec)))
      (.flow (float (brush.spec/get-flow brush-spec)))
      (.postProcessor post-processor)
      (.antiAlias (boolean (brush.spec/get-antialias brush-spec)))
      (.buildupMode (kw->build-mode (brush.spec/get-buildup-mode brush-spec)))
      (.strokeCanvas (get-stroke-canvas state))
      (.build)
      (.stamp)))

(defn- stamp-block* [& params]
  (p/p :stamp-block
       (apply stamp-block! params)))

;; ── 并行路径（无 mix） ───────────────────────────
(defn- render-dab-par!
  [^TiledCanvas out-canvas brush-spec dab-points state]
  (if (empty? dab-points)
    [out-canvas #{}]
    (let [dabs      (keep #(gen-dab out-canvas brush-spec %) dab-points)
          cells    (-> (mapv :bounds dabs)
                       (Utils/toMutableList)
                       (Bounds/collectCanvasBounds (get-stroke-canvas state))
                       (Bounds/arrange 1))
          dirty-set (ConcurrentHashMap/newKeySet)
          tasks
          (mapv
            (fn [^Bounds bounds]
              (proxy [RecursiveAction] []
                (compute []
                  (doseq [dab dabs]
                    (try
                      (let [s (stamp-block* out-canvas bounds dab brush-spec state)]
                        (when s (.addAll ^Set dirty-set s)))
                      (catch Exception e
                        (log/error e "failed to stamp dab")))))))
            cells)]
      (p/p
        :render-blocks
        (ForkJoinTask/invokeAll ^List tasks))
      ;; 没有需要继承的状态
      {:dirty-tiles (set dirty-set)})))

;; TODO 工作画布，备份画布解决 全量合成的性能问题
(defn- render-stroke*
  [^TiledCanvas canvas ^Stroke stroke state]
  (let [out-canvas (.copy canvas)
        brush-spec (process-brush-spec (.getBrushSpec stroke))
        state (process-state state brush-spec out-canvas)
        dab-points   (taper/taper-events
                       (.getStroke stroke)
                       ;; taper 参数带前缀，直接用顶级scope
                       brush-spec)
        result
        (if (mix/no-mix? brush-spec)
          (render-dab-par! out-canvas brush-spec dab-points state)
          (render-dab-mixed! out-canvas brush-spec dab-points state))]
    (-> state
        (merge result)
        (assoc :canvas out-canvas))))

(defn render-stroke
  "返回{:keys [dirty-tiles canvas mix-state}"
  [& params]
  (p/profile
    {:id :render-stroke}
    (p/p :render-stroke
         (apply render-stroke* params))))