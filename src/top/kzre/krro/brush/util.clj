(ns top.kzre.krro.brush.util)

(defn- get-in-or
  [k map1 map2]
  (if-let [v (get-in map1 k)]
    v
    (get-in map2 k)))

(defn get-or
  "从 map1 和 map2 中按顺序查找关键字 k，返回第一个非 nil 的值。
   若两个 map 都不包含该键，返回 default（可选，默认为 nil）。
   k 如果为 vector，就认为是路径，不允许 vector 作为 map的key"
  ([k map1 map2]
   (get-or k map1 map2 nil))
  ([k map1 map2 default]
   (or
     (if (vector? k)
       (get-in-or k map1 map2)
       (if-let [v (get map1 k)]
         v
         (get map2 k)))
     default)))

(defn v- [a b] (mapv - a b))

(defn dot [a b]
  (reduce + (map * a b)))

(defn length [v]
  (Math/sqrt (dot v v)))

(defn distance [a b]
  (length (v- a b)))

(defn lerp
  "线性插值。当 a, b 为数字时，返回 a + t * (b - a)。
   当 a, b 为向量时，逐元素插值。"
  [a b t]
  (if (number? a)
    (+ a (* t (- b a)))
    (mapv (fn [x y] (+ x (* t (- y x)))) a b)))

(defn ->string
  "将 keyword 或字符串转为字符串。nil 返回 nil。"
  [x]
  (when x (name x)))


(defn blend-mode-str
  "从 map 中提取 :blend-mode 并转为字符串，缺失返回默认字符串。"
  [m default]
  (->string (get m :blend-mode default)))