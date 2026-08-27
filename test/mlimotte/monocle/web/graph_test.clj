(ns mlimotte.monocle.web.graph-test
  "The /graph handler layer. Same treatment the list page gets: a bd that
   cannot be spawned proves which config reached the boundary, and the states
   that must not reach it at all are asserted not to."
  (:require [clojure.string :as string]
            [clojure.test :refer [deftest is testing]]
            [mlimotte.monocle.web.graph :as graph]
            [mlimotte.monocle.web.test-support :as ts]))

(defn- ctx [] (assoc (ts/ctx) :graph-max-nodes 200))

(deftest every-state-keeps-the-issue-graph-stamp
  ;; The most valuable test here: a fragment whose id does not match the live
  ;; element silently no-ops (ui-conventions §3), so the state that renders
  ;; least often is the one that quietly stops updating.
  (testing "no workspace chosen"
    (let [html (ts/render (graph/render (ctx) {} {:page 1}))]
      (is (string/includes? html "id=\"issue-graph\""))
      (is (string/includes? html "Choose a workspace"))))
  (testing "an unknown workspace"
    (let [html (ts/render (graph/render (ctx) {:unknown-ws "/nope"} {:page 1}))]
      (is (string/includes? html "id=\"issue-graph\""))))
  (testing "an unreachable one"
    (let [html (ts/render (graph/render (ctx) {:ws {:path "/nope" :label "x"}} {:page 1}))]
      (is (string/includes? html "id=\"issue-graph\""))))
  (testing "and bd failing"
    (let [html (ts/render (graph/render (ctx) {:ws {:path (ts/temp-workspace!)
                                                    :label "t" :reachable? true}}
                                        {:page 1}))]
      (is (string/includes? html "id=\"issue-graph\""))
      (is (string/includes? html "bd failed")))))

(deftest bd-is-never-spawned-for-a-workspace-that-cannot-serve-one
  (doseq [[label resolved] [["unknown" {:unknown-ws "/nope"}]
                            ["unchosen" {}]
                            ["unreachable" {:ws {:path "/nope" :label "x"}}]]]
    (let [html (ts/render (graph/render (ctx) resolved {:page 1}))]
      (is (not (string/includes? html ts/missing-bd))
          (str label ": bd was never reached for")))))

(deftest the-graphs-controls-fetch-its-OWN-fragment
  ;; The regression the base-url parameterisation is most likely to produce:
  ;; a toolbar on /graph that refetches the LIST's fragment leaves the canvas
  ;; untouched and looks like nothing happened.
  ;; asserted on the PAGE, not the fragment: with bd unreachable the target
  ;; renders its error state and no toolbar, but the shell that owns the
  ;; view-state signals always names the fragment it refetches
  (let [dir  (ts/temp-workspace!)
        html (:body (graph/page (assoc (ts/ctx-with-registry dir) :graph-max-nodes 200)
                                {:query-params {"ws" dir} :cookies {}}))]
    (is (string/includes? html "/graph/grid"))
    (is (not (re-find #"@get\(&apos;/grid&apos;" html))
        "and never the list's")))

(deftest the-fragment-is-what-the-page-embeds
  ;; §3's shared-renderer invariant: one function, or the two drift.
  (let [dir      (ts/temp-workspace!)
        c        (assoc (ts/ctx-with-registry dir) :graph-max-nodes 200)
        req      {:query-params {"ws" dir} :cookies {}}
        fragment (:body (graph/fragment c req))
        page     (:body (graph/page c req))]
    (is (string/includes? page fragment))))

(deftest the-page-renders-the-shared-chrome-it-promises
  ;; §16: an affordance in shared chrome is a promise every page carrying that
  ;; chrome has to keep.
  (let [dir  (ts/temp-workspace!)
        html (:body (graph/page (assoc (ts/ctx-with-registry dir) :graph-max-nodes 200)
                                {:query-params {"ws" dir} :cookies {}}))]
    (doseq [[what marker] [["the nav" "top-nav"]
                           ["#notice" "id=\"notice\""]
                           ["the panel" "id=\"issue-panel\""]
                           ["the resizer" "panel-resizer"]
                           ["the new-issue form" "id=\"new-issue\""]]]
      (is (string/includes? html marker) what))))

(deftest the-page-declares-which-surface-a-write-should-redraw
  ;; Without $gview a close on /graph patches #issue-grid, which is not on the
  ;; page — and a patch whose id does not match no-ops in SILENCE.
  (let [dir  (ts/temp-workspace!)
        html (:body (graph/page (assoc (ts/ctx-with-registry dir) :graph-max-nodes 200)
                                {:query-params {"ws" dir} :cookies {}}))]
    (is (string/includes? html "&quot;gview&quot;:&quot;graph&quot;"))))

(deftest the-nav-carries-the-view-only-to-the-page-that-shares-it
  (let [dir  (ts/temp-workspace!)
        html (:body (graph/page (assoc (ts/ctx-with-registry dir) :graph-max-nodes 200)
                                {:query-params {"ws" dir "status" "closed"} :cookies {}}))]
    (testing "Issues reads the same query string, so the link carries it"
      (is (re-find #"<a[^>]*href=\"/\?[^\"]*status=closed" html))
      (is (re-find #"data-attr:href=\"&quot;/&quot;" html)
          "and keeps it live, because the nav never re-renders"))
    (testing "Activity does not, so its link keeps only the workspace pin"
      (is (re-find #"href=\"/activity\?ws=[^\"]*\"" html))
      (is (not (re-find #"href=\"/activity\?[^\"]*status=" html))))
    (testing "and the active entry carries nothing — it is the reset"
      (is (re-find #"nav-link-on[^>]*href=\"/graph\?ws=[^\"&]*\"" html)))))

(deftest a-seed-sits-above-every-eager-reader-of-it
  ;; monocle-102, on the page that inherited it: /graph reuses the same nav
  ;; link and the same shell, so it needs the same guarantee, not a second
  ;; diagnosis (ui-conventions §3).
  (let [dir  (ts/temp-workspace!)
        html (:body (graph/page (assoc (ts/ctx-with-registry dir) :graph-max-nodes 200)
                                {:query-params {"status" "open,closed" "ws" dir}
                                 :cookies {}}))]
    (is (empty? (ts/seed-order-violations html)))
    (is (re-find #"<body[^>]*&quot;gview&quot;:&quot;graph&quot;" html)
        "and the surface a write should redraw is seeded with the rest")))

