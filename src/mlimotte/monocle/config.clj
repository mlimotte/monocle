(ns mlimotte.monocle.config
  "Configuration for Monocle. Values come from `local/env.edn` (optional, git
   ignored), then env vars, then JVM system properties — later wins. No path or
   port literal should be hardcoded anywhere else in the codebase."
  (:require [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.string :as string])
  (:import (java.io PushbackReader)))

;; based on the ideas from `environ`
(defn- keywordize [s]
  (-> (string/lower-case s)
      (string/replace "_" "-")
      (string/replace "." "-")
      keyword))

(def ^:private env
  (merge
   (when-let [f (io/file "local/env.edn")]
     (when (.exists f)
       (edn/read (PushbackReader. (io/reader f)))))
   (update-keys (System/getenv) keywordize)
   (update-keys (System/getProperties) keywordize)))

(defn cget
  "Config value for `k`, or nil."
  [k]
  (get env k))

(def SERVER_PORT
  (or (some-> (cget :monocle-server-port) str Integer/parseInt) 7410))

(def BEADS_DIR
  "The .beads directory Monocle reads issues from. Defaults to this repo's own."
  (or (cget :monocle-beads-dir)
      (str (System/getProperty "user.dir") "/.beads")))
