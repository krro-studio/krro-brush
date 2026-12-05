(ns top.kzre.krro.brush.spec
  "笔刷规格"
  (:require
   [top.kzre.krro.core.resources :as resources])
  (:import
   (top.kzre.colorutils.color RGB)))

(defn get-buildup-mode
  "像素堆积模式"
  [brush-spec]
  (:buildup-mode brush-spec :wash))

(defn get-antialias [brush-spec]
  (:antialias? brush-spec false))



(defn get-blend-mode [brush-spec]
  (:blend-mode brush-spec :normal))

(def ^:private black-color (RGB/rgba 0 0 0 1))



(defn- ensure-float-array [v]
  (if (instance? resources/float-array-class v)
    v
    (float-array v)))

(defn get-color [brush-spec]
  (if-let [c (get brush-spec :color)]
    (ensure-float-array c)
    black-color))

(defn get-opacity
  "opacity 是颜色alpha通道外的另外一个乘子"
  [brush-spec]
  (:opacity brush-spec 1.0))

(defn get-flow [brush-spec]
  (:flow brush-spec 1.0))