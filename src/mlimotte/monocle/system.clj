(ns mlimotte.monocle.system
  "Integrant component graph — the composition root. Defines `init-key` /
   `halt-key!` for every component and holds `load-config`, the graph itself.
   There is no database: Monocle reads Beads issues from the `bd` CLI / its
   JSONL. Components: the HTTP server, the ephemeral UI state store, the bd
   client config (:beads/client), and the user-config-file location
   (:workspace/registry) — the latter two hold no resources, just settings
   handed to handlers through the route-table closure. The config FILE's
   contents are not held here at all: `workspace/read-config` parses it per
   request, so an edit needs no restart.

   Also configures telemere logging: `:json` (one line per signal) by default,
   `:console` for human-readable REPL work.

   Nothing here holds domain logic — components are constructed and handed to
   callers."
  (:require [cheshire.core :as json]
            [cheshire.generate :as json-gen]
            [integrant.core :as ig]
            [mlimotte.monocle.beads.client :as beads.client]
            [mlimotte.monocle.config :as config]
            [mlimotte.monocle.server]
            [mlimotte.monocle.web.kvstore :as kvstore]
            [taoensso.telemere :as log]
            [taoensso.telemere.tools-logging]
            [taoensso.telemere.utils :as log-utils])
  (:import (com.fasterxml.jackson.core JsonGenerator)))

;; Logging Setup

(defn configure-logging!
  "Configure telemere logging. `:format` selects the console handler output:
   `:json` (default, one-line JSON per signal) or `:console` (human-readable)."
  ([] (configure-logging! {}))
  ([{:keys [format] :or {format :json}}]
   ;; Register encoders for types that appear in log signals but aren't JSON-native.
   (json-gen/add-encoder
    Throwable
    (fn [^Throwable t ^JsonGenerator gen]
      (.writeString gen (str (-> t .getClass .getName) ": " (.getMessage t)))))
   (taoensso.telemere.tools-logging/tools-logging->telemere!)
   (log/add-handler! :default/console
                     (log/handler:console
                      (case format
                        :console {}
                        :json {:output-fn (log-utils/pr-signal-fn
                                           {:pr-fn json/generate-string})})))))

;; Integrant System

(defmethod ig/init-key :ui/state-store [_ _]
  ;; Server-owned transient UI state (per-tab selection, expand state, …).
  ;; Atom-backed KVStore now; swap for a Redis impl of the same protocol later
  ;; — no caller change. See docs/ui-conventions.md §State ownership.
  (kvstore/atom-store))

(defmethod ig/init-key :beads/client [_ client]
  ;; Read bd --version once so version drift is diagnosable (research.md O2).
  ;; The memo is what the nav chip renders too (monocle-4jc), so the log line
  ;; and the chip are ONE read: the future warms the delay, and a page that
  ;; arrives first blocks on that same delay rather than forking a second bd.
  ;;
  ;; The log stays off the init path: it is a diagnostic, and a bd stalled on a
  ;; dolt lock would otherwise hold the whole graph — and the server bind — for
  ;; the full timeout.
  (let [client (beads.client/version-memo client)]
    (future
      (let [v (beads.client/version-info client)]
        (log/log! {:level (if (:error v) :warn :info)
                   :data  (merge {:msg "bd version"} v)})))
    client))

(defmethod ig/init-key :workspace/registry [_ registry]
  registry)

(def load-config
  "The component graph. Add a component here and give it an `init-key` above;
   `dev/user.clj` preps integrant.repl from this var, so `(reset)` picks up
   changes without a JVM restart."
  {:ui/state-store     {}

   :beads/client       {:bd-bin          config/BD_BIN
                        :timeout-ms      config/BD_TIMEOUT_MS
                        ;; the write path checks a long-form value against this
                        ;; BEFORE forking bd (002 research M2)
                        :max-field-bytes config/MAX_FIELD_BYTES}

   :workspace/registry {:file              config/CONFIG_FILE
                        :default-workspace config/DEFAULT_WORKSPACE}

   :http/server        {:port               config/SERVER_PORT
                        :ip                 config/SERVER_IP
                        :page-size          config/PAGE_SIZE
                        :activity-limit     config/ACTIVITY_LIMIT
                        :graph-max-nodes    config/GRAPH_MAX_NODES
                        :beads/client       (ig/ref :beads/client)
                        :workspace/registry (ig/ref :workspace/registry)
                        :ui/state-store     (ig/ref :ui/state-store)}})
