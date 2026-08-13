(ns mlimotte.monocle.system
  "Integrant component graph — the composition root. Defines `init-key` /
   `halt-key!` for every component and holds `load-config`, the graph itself.
   There is no database: Monocle reads Beads issues from the `bd` CLI / its
   JSONL, so the only long-lived components are the HTTP server and the
   ephemeral UI state store.

   Also configures telemere logging: `:json` (one line per signal) by default,
   `:console` for human-readable REPL work.

   Nothing here holds domain logic — components are constructed and handed to
   callers."
  (:require [cheshire.core :as json]
            [cheshire.generate :as json-gen]
            [integrant.core :as ig]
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

(def load-config
  "The component graph. Add a component here and give it an `init-key` above;
   `dev/user.clj` preps integrant.repl from this var, so `(reset)` picks up
   changes without a JVM restart."
  {:ui/state-store {}

   :http/server    {:port           config/SERVER_PORT
                    :beads-dir      config/BEADS_DIR
                    :ui/state-store (ig/ref :ui/state-store)}})
