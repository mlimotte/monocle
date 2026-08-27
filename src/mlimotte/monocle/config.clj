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

(def GRAPH_MAX_NODES
  "How many beads /graph will draw. Whole GROUPS are taken until this is
   reached, so the drawing is never a group with its neighbours cut away.
   Bounds the page, not the tracker: the filters are the real control."
  (or (some-> (cget :monocle-graph-max-nodes) str Integer/parseInt) 200))

(def SERVER_PORT
  (or (some-> (cget :monocle-server-port) str Integer/parseInt) 7410))

(def SERVER_IP
  "Bind address. 127.0.0.1 by default — Monocle serves only the local machine
   with no auth (FR-027); never default to 0.0.0.0."
  (or (cget :monocle-server-ip) "127.0.0.1"))

;; No BEADS_DIR: issue data comes from the RESOLVED workspace directory (bd runs
;; with :dir there), never from a configured .beads path. A setting no component
;; reads is worse than none — it looks configured and is ignored.

(def BD_BIN
  "The `bd` executable to invoke."
  (or (cget :monocle-bd-bin) "bd"))

(def BD_TIMEOUT_MS
  "Hard timeout for every `bd` invocation (FR-005a) — a hang detector, not a
   performance budget (measured worst case is ~0.55s)."
  (or (some-> (cget :monocle-bd-timeout-ms) str Integer/parseInt) 10000))

(def CONFIG_FILE
  "The user's own config file (FR-013): the workspace registry plus the
   settings Monocle only reads, such as `pinnedLabels` and `theme`. Not issue data, and
   not read here — `workspace/read-config` parses it on every request, so an
   edit takes effect without a restart. This var is only the PATH."
  (or (cget :monocle-config-file) "local/monocle.json"))

(def PAGE_SIZE
  "Issues per page, counting TOP-LEVEL issues, not rows (FR-024b) — a page is
   N top-level issues plus all their descendants."
  (or (some-> (cget :monocle-page-size) str Integer/parseInt) 40))

(def ACTIVITY_LIMIT
  "Entries the activity feed shows before it says it capped (`/activity`, `?n=`
   overrides, `?n=all` removes it). 100 is a screenful of scrolling on the
   biggest workspace measured (890 entries in ../thread), which is what the
   feed is for — \"what moved lately\", not an archive.

   Unlike PAGE_SIZE this is a DISPLAY cap and not a read cap: the whole log is
   parsed either way, so raising it costs rendering and nothing else."
  (or (some-> (cget :monocle-activity-limit) str Integer/parseInt) 100))

(def DEFAULT_WORKSPACE
  "The directory the server was launched from — the default workspace when no
   selection has been made (FR-011)."
  (or (cget :monocle-default-workspace) (System/getProperty "user.dir")))

(def MAX_FIELD_BYTES
  "Ceiling for a long-form field (description, design, acceptance, notes),
   in UTF-8 bytes. The write path checks length before invoking bd, so a raw
   `Error 1105: string … too long` never reaches the user. The literal lives
   here and nowhere else.

   65535 was the width of Dolt's TEXT column, measured against bd 1.0.3 (002
   research M2) — NOT ARG_MAX: 60 000 characters through argv succeed, and
   `--body-file -` hit the same wall at the same size, so stdin would not
   raise it (002 research D7).

   **That is no longer what the number means.** Re-measured 2026-08-27 against
   bd 1.2.2 / Dolt 2.3.1: 65536 bytes are accepted, and so are 1 000 000 —
   the column widened. 65535 is kept as a deliberate cap rather than raised
   blindly, because past roughly a megabyte the binding constraint becomes
   ARG_MAX, which fails far more rudely than our own message does. Whether to
   raise it, and to what, is monocle-jde."
  (or (some-> (cget :monocle-max-field-bytes) str Integer/parseInt) 65535))
