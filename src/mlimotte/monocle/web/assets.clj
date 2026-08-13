(ns mlimotte.monocle.web.assets
  "Static-asset helpers shared by every page shell — one place for the
   content-versioned asset URL and the pinned Datastar bundle, so shells can't
   drift apart."
  (:require [clojure.java.io :as io]))

(def datastar-cdn
  "Datastar browser bundle, pinned. v1.0.2 (stable) pairs with the Clojure SDK
   1.0.0-RC11 (both speak the Datastar 1.0 protocol). Keep the two in step."
  "https://cdn.jsdelivr.net/gh/starfederation/datastar@v1.0.2/bundles/datastar.js")

(def asset-href
  "\"/assets<rel>?v=<mtime>\" — a content-versioned URL for a local asset so a
   browser never serves a stale cached copy after the file changes. Falls back
   to the plain path when the mtime can't be read (e.g. from a jar). Memoized:
   the mtime is constant for the process lifetime."
  (memoize
   (fn [rel]
     (let [m (try (some-> (io/resource (str "public" rel)) .openConnection .getLastModified)
                  (catch Exception _ nil))]
       (str "/assets" rel (when (and m (pos? m)) (str "?v=" m)))))))
