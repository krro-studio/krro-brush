(ns top.kzre.krro.brush.taper
  "基于 :length 的锥化模块。
   必须配合 measure 模块使用，事件必须包含 :length 字段。
   运行时不做校验，由调用方保证数据完整性。"
  (:require
   [taoensso.tufte :as p]))

(defn tail-taper?
  "笔刷配置是否启用了尾锥化"
  [{:keys [taper-end-px taper-end-ratio]}]
  (boolean
    (or taper-end-px taper-end-ratio)))

(defn- get-cumulative-length
  "获取dap事件累积长度，由Stroke 接口计算完毕"
  [dap-point]
  (:cumulative-length dap-point 0))

(defn taper-events
  "对事件向量应用锥化，返回新的事件向量。
   参数：
     events              - 事件向量，每个事件必须包含 :length (由 measure 提供)
     :taper-start-px     - 起笔锥化像素长度
     :taper-end-px       - 收笔锥化像素长度
     :taper-start-ratio  - 起笔锥化比例（相对于总长，与像素二选一）
     :taper-end-ratio    - 收笔锥化比例
     :taper-fields       - 锥化影响的字段，默认 [:radius :opacity]
   若未提供任何锥化参数，返回原序列。"
  [events
   {:keys [taper-start-px taper-end-px
           taper-start-ratio taper-end-ratio
           taper-fields]
    :or   {taper-start-ratio 0.0, taper-end-ratio 0.0
           taper-fields []}
    :as params}]
  (p/p :taper-events
       (if (or  (empty? events) (empty? taper-fields))
         events
         (let [total  (double (get-cumulative-length (last events)))
               start  (double (or taper-start-px (* total taper-start-ratio)))
               end    (double (or taper-end-px   (* total taper-end-ratio)))]
           (if (or (and (zero? start) (zero? end))
                   (and (zero? end) (> (get-cumulative-length (first events)) start)))
             events
             (mapv (fn [ev]
                     (let [dist   (get-cumulative-length ev)
                           from-start dist
                           from-end   (- total dist)
                           start-factor (if (pos? start) (min 1.0 (/ from-start start)) 1.0)
                           end-factor   (if (pos? end)   (min 1.0 (/ from-end end))   1.0)
                           factor       (min start-factor end-factor)]
                       (reduce (fn [m f] (if (contains? m f)
                                           (update m f #(* (double %) factor))
                                           m))
                               ev
                               taper-fields)))
                   events))))))

(defn- taper-stroke
  "对 stroke map 的 :params 向量进行锥化，返回新的 stroke map。
   stroke 结构: {:brush ... :params [events]}
   可选参数完全透传给 taper-events，即：
     :taper-start-px, :taper-end-px, :taper-start-ratio, :taper-end-ratio, :taper-fields"
  [stroke opts]
  (update stroke :params #(taper-events % opts)))
