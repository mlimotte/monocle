(ns mlimotte.monocle.system-test
  "The component graph itself: every ig/ref resolves, the server binds
   loopback (FR-027), and the UI state store round-trips. No port is bound."
  (:require [clojure.test :refer [deftest is testing]]
            [integrant.core :as ig]
            [mlimotte.monocle.system :as system]
            [mlimotte.monocle.web.kvstore :as kvstore]))

(deftest load-config-is-a-valid-graph
  (testing "every ig/ref in the graph names a key that exists"
    ;; ig/dependency-graph throws on a ref to a missing key. The server itself is
    ;; not started here — that would bind a port.
    (is (some? (ig/dependency-graph system/load-config)))
    (is (contains? system/load-config :http/server))))

(deftest server-binds-loopback-by-default
  ;; FR-027: the loopback bind is the only security control Monocle has.
  (is (= "127.0.0.1" (get-in system/load-config [:http/server :ip]))))

(deftest state-store-round-trips
  (let [{:keys [:ui/state-store]} (ig/init system/load-config [:ui/state-store])]
    (is (nil? (kvstore/kv-get state-store "absent")))
    (is (= 1 (kvstore/kv-put! state-store "k" 1)))
    (is (= 1 (kvstore/kv-get state-store "k")))
    (is (= 2 (kvstore/kv-update! state-store "k" inc)))
    (is (nil? (kvstore/kv-del! state-store "k")))
    (is (nil? (kvstore/kv-get state-store "k")))))
