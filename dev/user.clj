(ns user
  "REPL entry point. `(go)` starts the system, `(reset)` reloads changed code and
   restarts it, `(halt)` stops it. The running system is
   `integrant.repl.state/system` (aliased `irs` here) — refer to it that way in
   snippets, never via a local `def`."
  (:require [integrant.core :as ig]
            [integrant.repl :refer [go halt reset]]
            [integrant.repl.state :as irs]
            [malli.instrument]
            [mlimotte.monocle.config :as config]
            [mlimotte.monocle.system :as system]))

(system/configure-logging! {:format :console})

(malli.instrument/instrument!)

(integrant.repl/set-prep! (constantly system/load-config))

(defmacro pt
  "Open a Portal window and tap> into it."
  []
  `(do
     (require '[portal.api])
     (add-tap #'portal.api/submit)
     (def portal (portal.api/open {:launcher :intellij}))))

(comment
  (go)                                                      ; http://localhost:7410
  (reset)                                                   ; reload changed namespaces + restart
  (halt)
  (keys irs/system)
  ;; a deliberate partial init, when you want one component without the server
  (def store (ig/init system/load-config [:ui/state-store]))
  config/SERVER_PORT)
