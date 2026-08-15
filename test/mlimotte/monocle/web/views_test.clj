(ns mlimotte.monocle.web.views-test
  "The handler layer's wiring: the component context handlers actually receive,
   how a request resolves to a workspace, and the state each morph target
   renders when there is no table to show. No real bd — a bd-bin that cannot be
   spawned is enough to prove WHICH client config reached the process boundary,
   and the workspace states must not reach it at all."
  (:require [clojure.java.io :as io]
            [clojure.string :as string]
            [clojure.test :refer [deftest is testing]]
            [hiccup2.core :as h]
            [mlimotte.monocle.beads.client :as client]
            [mlimotte.monocle.system :as system]
            [mlimotte.monocle.web.views :as views]
            [mlimotte.monocle.workspace :as workspace])
  (:import (java.nio.file Files)
           (java.nio.file.attribute FileAttribute)))

(def ^:private missing-bd
  "A bd that cannot be spawned. The FR-005 error state quotes the command line,
   so the rendered HTML names the binary that was actually reached for."
  "/nonexistent/monocle-test-bd")

(def ^:private no-launch-dir
  "A :default-workspace that is not a Beads workspace, so nothing resolves by
   accident to the directory the tests happen to run in."
  {:file "/nonexistent/monocle-test-registry.json"
   :default-workspace "/nonexistent/monocle-test-launch"})

(defn- temp-workspace!
  "A fresh temp directory containing .beads/ — a valid Beads workspace."
  []
  (let [dir (str (Files/createTempDirectory "monocle-views-test" (make-array FileAttribute 0)))]
    (.mkdirs (io/file dir ".beads"))
    (workspace/canonicalize dir)))

(defn- ctx
  "The component map a handler gets from the route-table closure — the same key
   shape integrant builds for :http/server."
  []
  {:beads/client       {:bd-bin missing-bd :timeout-ms 1000}
   :workspace/registry no-launch-dir
   :page-size          40})

(defn- render [hiccup] (str (h/html hiccup)))

(deftest handlers-receive-the-configured-bd-client
  ;; The ctx key is :beads/client. A handler destructuring any other name gets
  ;; nil and silently falls back to run's :or defaults, so a configured bd-bin
  ;; or timeout would be ignored on every request while startup still logged a
  ;; healthy `bd --version`.
  (testing "the graph key the handlers must read"
    (is (contains? (:http/server system/load-config) :beads/client)))
  (let [ws   {:path (temp-workspace!) :label "t" :reachable? true}
        html (render (views/issue-grid (ctx) {:ws ws} {:page 1}))]
    (is (string/includes? html missing-bd)
        "the CONFIGURED binary is the one that was spawned")))

(deftest the-panel-refuses-an-unreachable-workspace
  ;; FR-012, the same guard the grid applies: without it bd spawns inside a
  ;; missing directory and the panel shows a raw spawn error next to the grid's
  ;; friendly one — two diagnoses of one condition on one screen.
  (let [gone {:path "/nonexistent/monocle-gone-ws" :label "gone" :reachable? false}
        {:keys [element found?]} (views/issue-panel (ctx) {:ws gone}
                                                    {:issue "mono-1" :page 1})
        html (render element)]
    (is (false? found?) "so /issue/:id answers 404, not 200")
    (is (string/includes? html "Workspace unreachable"))
    (is (not (string/includes? html missing-bd)) "bd was never spawned")))

(deftest opening-a-panel-costs-one-bd-fork
  ;; `bd show --long` inlines the whole comment array (verified against bd
  ;; 1.0.3: 32 in, 32 out), so the panel reads comments from the payload it
  ;; already has instead of forking a second process on every row click.
  (let [calls (atom [])
        ws    {:path (temp-workspace!) :label "t" :reachable? true}]
    (with-redefs [client/show-issue
                  (fn [_ _ id]
                    (swap! calls conj :show)
                    {:ok? true
                     :out [{:id id :title "T" :status "open"
                            :comments [{:id "c1" :author "ann" :text "inline comment"
                                        :created_at "2026-08-15T00:00:00Z"}]}]})
                  client/comments
                  (fn [& _] (swap! calls conj :comments) {:ok? true :out []})]
      (let [html (render (:element (views/issue-panel (ctx) {:ws ws}
                                                      {:issue "mono-1" :page 1})))]
        (is (= [:show] @calls) "no second fork for comments")
        (is (string/includes? html "inline comment") "and they still render")))))

(deftest an-unknown-ws-param-never-resolves-to-another-workspace
  ;; A ?ws that is not selectable must resolve to NOTHING. Falling back to the
  ;; session cookie would serve one workspace's issues while the nav and the
  ;; address name another (docs/decisions.md 2026-08-13).
  (let [absent     "/nonexistent/monocle-unregistered"
        registered (temp-workspace!)
        selectable [{:path registered :label "b" :reachable? true}]
        req        {:cookies {"monocle-ws" {:value registered}}}]
    (is (= {:unknown-ws absent}
           (views/resolve-workspace selectable no-launch-dir {:ws absent} req)))
    (testing "with no ?ws the session cookie still wins (FR-010)"
      (is (= registered
             (:path (:ws (views/resolve-workspace selectable no-launch-dir {} req))))))
    (testing "and the grid says so instead of showing another workspace's issues"
      (let [html (render (views/issue-grid (ctx) {:unknown-ws absent} {:page 1}))]
        (is (string/includes? html "Unknown workspace"))
        (is (string/includes? html absent))
        (is (not (string/includes? html missing-bd)) "bd was never spawned")))))

(deftest every-state-keeps-its-morph-target-stamp
  ;; ui-conventions.md §3: a fragment whose id does not match the live element
  ;; silently no-ops, so the states with no table must carry the same stamp.
  (let [c    (ctx)
        gone {:path "/nonexistent/monocle-gone-ws" :label "gone" :reachable? false}]
    (doseq [[label wsr] [["no workspace"      {}]
                         ["unknown workspace" {:unknown-ws "/nonexistent/x"}]
                         ["unreachable"       {:ws gone}]]]
      (is (string/includes? (render (views/issue-grid c wsr {:page 1})) "id=\"issue-grid\"")
          (str "grid: " label))
      (is (string/includes? (render (:element (views/issue-panel c wsr {:issue "mono-1" :page 1})))
                            "id=\"issue-panel\"")
          (str "panel: " label)))))

(deftest clearing-filters-clears-filters-and-nothing-else
  ;; FR-023. The action, the toolbar, and the active-filter line all derive from
  ;; filter-params, so a filter added there cannot be missed by one of them —
  ;; and the open issue and workspace pin are not filters.
  (let [js @#'views/clear-filters-js]
    (doseq [{:keys [signal]} views/filter-params]
      (is (string/includes? js (str "$" signal "='';")) signal))
    (is (not (string/includes? js "$gissue='';")) "the open issue survives")
    (is (not (string/includes? js "$gws='';")) "the workspace pin survives"))
  (testing "and every filter rides the fetch query string"
    (is (= #{:type :priority :assignee :label :issue :ws}
           (set (map :param views/extra-filters)))
        "engine-owned q/status excluded; issue and ws carried")
    (is (every? (comp seq :signal) views/extra-filters))))

(deftest every-page-has-one-h1
  ;; The visible title was removed by design; a document with no h1 leaves
  ;; screen-reader heading navigation starting at the panel's h3.
  (let [html (views/page-shell "Monocle" [:p "body"])]
    (is (= 1 (count (re-seq #"<h1" html))))
    (is (string/includes? html "Monocle"))))
