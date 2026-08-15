(ns mlimotte.monocle.server-test
  "The ROUTE TABLE itself. `make-handler` builds the router eagerly, so a
   malformed table throws here rather than at server start — which is the only
   place it would otherwise surface, after every test has passed."
  (:require [clojure.string :as string]
            [clojure.test :refer [deftest is testing]]
            [mlimotte.monocle.server :as server]))

(def ^:private ctx
  {:beads/client       {:bd-bin "/nonexistent/monocle-test-bd" :timeout-ms 100}
   :workspace/registry {:file "/nonexistent/reg.json"
                        :default-workspace "/nonexistent/launch"}
   :page-size          40})

(deftest the-route-table-builds
  ;; reitit validates conflicts when the ROUTER is constructed. /issue/field
  ;; overlaps /issue/:id, and without the acknowledgement this throws — at
  ;; server start, with the whole suite already green.
  (is (some? (server/make-handler ctx))))

(deftest a-static-segment-beats-the-path-param
  ;; The editor endpoint must not be swallowed by /issue/:id, or every editor
  ;; open would render the standalone PAGE for an issue called "field".
  ;; Asserted by dispatching real requests rather than by reading the router,
  ;; because dispatch is the thing that has to be right.
  (let [handler (server/make-handler ctx)]
    (testing "the editor endpoint returns a bare fragment"
      (let [body (:body (handler {:request-method :get :uri "/issue/field"
                                  :query-params {"id" "mono-1" "field" "title"}
                                  :headers {}}))]
        (is (re-find #"^<div[^>]*id=\"fld-" (str body)))
        (is (not (string/includes? (str body) "<html")))))
    (testing "and an ordinary issue id still reaches the full page"
      (let [body (:body (handler {:request-method :get :uri "/issue/mono-1"
                                  :query-params {} :headers {}}))]
        (is (string/includes? (str body) "<html"))))))
