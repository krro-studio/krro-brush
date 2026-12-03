(ns top.kzre.krro.brush.core
  "笔触抽象，流水线笔刷引擎，矢量笔刷"
  (:require
    [top.kzre.krro.brush.resample]
    [top.kzre.krro.brush.stroke]
    [top.kzre.krro.brush.vector]
    [top.kzre.krro.core.util.re-export :refer [re-export]]))

(re-export [top.kzre.krro.brush.resample
            :refer [resample]])

(re-export
  [top.kzre.krro.brush.stroke
   :refer [render-stroke]])

(re-export
  [top.kzre.krro.brush.vector
   :refer [render-vector-stroke]])