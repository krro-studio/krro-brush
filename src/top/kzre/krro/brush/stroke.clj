(ns top.kzre.krro.brush.stroke
  "笔触构建与渲染：完全基于 TiledCanvas。集成 mix 模块，支持动态混色。"
  (:require
    [clojure.set :as set]
    [taoensso.timbre :as log]
    [taoensso.tufte :as p]
    [top.kzre.krro.brush.dab :as dab]
    [top.kzre.krro.brush.mix :as mix]
    [top.kzre.krro.brush.post :as post]
    [top.kzre.krro.brush.spec :as brush.spec]
    [top.kzre.krro.brush.taper :as taper])
  (:import
    (java.util List Set)
    (java.util.concurrent ForkJoinTask RecursiveAction)
    (top.kzre.krro.brush
      AbstractDabStamper$BuilderBase Bounds
      BuildupDabStamper WashDabStamper
      PixelBlock PixelPostprocessor
      Stroke WashDabStamper$Builder)
    (top.kzre.krro.util.tile TiledCanvas)))

(defn- make-stroke-layer
  "Stamp 遮罩画布"
  [^TiledCanvas canvas]
  (WashDabStamper/createStrokeCanvas (.getTileSize canvas)))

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

(defn- kw->stamper-builder [kw]
  (if (= :buildup kw)
    (BuildupDabStamper/builder)
    (WashDabStamper/builder)))


;; ── dab 预生成 ───────────────────────────────────
(defn- gen-dab
  [^TiledCanvas canvas brush-spec dab-point]
  (try
    (let [point (process-dab-point dab-point)
          ^PixelBlock dab-mask (dab/gen-dab brush-spec point)
          post-processor (make-post-processor dab-mask brush-spec point canvas)
          cx (int (:x point))
          cy (int (:y point))]
      {:dab-mask dab-mask
       :dab-point point
       :cx cx
       :cy cy
       :post-processor post-processor
       :dab-tiles
       (set (.getTileBounds dab-mask (.getTileSize canvas) cx cy))})
    (catch Exception e
      (log/error e "failed to gen dab")
      nil)))

(defn- stamp-tile!
  [^TiledCanvas canvas
   tile-key
   {:keys [dab-mask post-processor cx cy]}
   brush-spec state]
  (let [buildup-mode (brush.spec/get-buildup-mode brush-spec)
        ^AbstractDabStamper$BuilderBase
        builder
        (kw->stamper-builder buildup-mode)]
    ;; 通用参数
    (-> builder
        (.canvas canvas)
        (.dab dab-mask)
        (.center (int cx) (int cy))
        (.bounds (Bounds/fromTile tile-key (.getTileSize canvas)))
        (.color (brush.spec/get-color brush-spec))
        (.blendMode (name (brush.spec/get-blend-mode brush-spec)))
        (.opacity (float (brush.spec/get-opacity brush-spec)))
        (.flow (float (brush.spec/get-flow brush-spec)))
        (.postProcessor post-processor)
        (.antiAlias (boolean (brush.spec/get-antialias brush-spec))))
    (when (instance? WashDabStamper$Builder builder)
      (.strokeCanvas ^WashDabStamper$Builder builder (get-stroke-canvas state)))
    (-> builder
        (.build)
        (.stamp))))

(defn- stamp-tile* [& params]
  (p/p :stamp-tile
       (apply stamp-tile! params)))

(defn- stamp-dab!
  "单个dab stamp."
  [^TiledCanvas canvas brush-spec dab-point state]
  (let [{:keys [dab-tiles] :as dab}
        (gen-dab canvas brush-spec dab-point)]
    (doseq [t dab-tiles]
      (stamp-tile* canvas t dab brush-spec state))
    dab-tiles))

(defn- render-dab-mixed!
  [^TiledCanvas canvas brush-spec dab-points
   {:keys [mix-state]
    :or {mix-state {}}
    :as state}]
  (let [[dirty-tiles mix-state]
        (reduce (fn [[tiles-acc mix-state] dab-point]
                  (let [[fg-color mix-state']
                        (mix/mix brush-spec dab-point mix-state canvas)
                        dab-tiles
                        (stamp-dab! canvas
                                     ;; 使用mix的新颜色
                                     (assoc brush-spec
                                       :color fg-color)
                                     dab-point  state)]
                    [(into tiles-acc dab-tiles) mix-state']))
                [#{} mix-state]
                dab-points)]

    {:dirty-tiles dirty-tiles
     :mix-state mix-state}))

;; ── 并行路径（无 mix） ───────────────────────────
(defn- render-dab-par!
  [^TiledCanvas canvas
   brush-spec dab-points state]
  (if (empty? dab-points)
    {:dirty-tiles #{}}
    (let [dabs      (keep #(gen-dab canvas brush-spec %) dab-points)
          dirty-tiles    (apply set/union (mapv :dab-tiles dabs))
          tasks
          (mapv
            (fn [tile-key]
              (proxy [RecursiveAction] []
                (compute []
                  (doseq [dab dabs]
                    (try
                      (stamp-tile* canvas tile-key dab brush-spec state)
                      (catch Exception e
                        (log/error e "failed to stamp dab")))))))
            dirty-tiles)]
      (p/p
        :render-blocks
        (ForkJoinTask/invokeAll ^List tasks))
      ;; 没有需要继承的状态
      {:dirty-tiles dirty-tiles})))

(defn- render-stroke*
  "original-canvas 只读不写.
  working-canvas 原地写入。
  语义都是借用"
  [^TiledCanvas original-canvas
   ^TiledCanvas working-canvas
   ^Stroke stroke state]
  (let [original-copy (.copy original-canvas)
        brush-spec (process-brush-spec (.getBrushSpec stroke))
        state (process-state state brush-spec working-canvas)
        dab-points   (taper/taper-events
                       (.getStroke stroke)
                       ;; taper 参数带前缀，直接用顶级scope
                       brush-spec)
        result
        (if (mix/no-mix? brush-spec)
          (render-dab-par! original-copy brush-spec dab-points state)
          (render-dab-mixed! original-copy brush-spec dab-points state))
        ^Set dirty-tiles (:dirty-tiles result)]
    (.keepTiles original-copy dirty-tiles)
    (.mergeCanvas working-canvas original-copy)
    (.close original-copy)
    (-> state
        (merge result))))

(defn render-stroke!
  "返回{:keys [dirty-tiles canvas]}
  原地写入working-canvas. original-canvas 不动"
  [& params]
  (p/profile
    {:id :render-stroke}
    (p/p :render-stroke
         (apply render-stroke* params))))