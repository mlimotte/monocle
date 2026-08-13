(ns mlimotte.monocle.main
  "Production entry point for `bin/monocle`: configure logging, start the
   Integrant system, and block until the process is stopped. Development uses
   integrant.repl via dev/user.clj instead."
  (:require [integrant.core :as ig]
            [mlimotte.monocle.system :as system])
  (:gen-class))

(defn -main [& _args]
  (system/configure-logging!)
  (let [sys (ig/init system/load-config)]
    (.addShutdownHook (Runtime/getRuntime) (Thread. #(ig/halt! sys)))
    @(promise)))
