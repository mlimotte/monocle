(ns mlimotte.monocle.web.views-test
  "The handler layer's wiring: the component context handlers actually receive,
   how a request resolves to a workspace, and the state each morph target
   renders when there is no table to show. No real bd — a bd-bin that cannot be
   spawned is enough to prove WHICH client config reached the process boundary,
   and the workspace states must not reach it at all."
  (:require [cheshire.core :as json]
            [clojure.java.io :as io]
            [clojure.string :as string]
            [clojure.test :refer [deftest is testing]]
            [hiccup2.core :as h]
            [mlimotte.monocle.beads.client :as client]
            [mlimotte.monocle.beads.query :as query]
            [mlimotte.monocle.system :as system]
            [mlimotte.monocle.web.editors :as editors]
            [mlimotte.monocle.web.grid :as grid]
            [mlimotte.monocle.web.views :as views]
            [mlimotte.monocle.web.test-support :as ts]
            [mlimotte.monocle.web.viewstate :as vs]
            [mlimotte.monocle.workspace :as workspace])
  (:import (java.nio.file Files)
           (java.nio.file.attribute FileAttribute)))
(def missing-bd    ts/missing-bd)
(def no-launch-dir ts/no-launch-dir)
(def temp-workspace! ts/temp-workspace!)
(def ctx           ts/ctx)
(def ctx-with-registry ts/ctx-with-registry)
(def render        ts/render)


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

(deftest the-pinned-labels-come-out-of-the-users-config-file
  ;; The whole point of the setting is that it is EDITED, in a file, by the
  ;; user — so the wiring test is "write it in the file, see it on the resolved
  ;; request", not "the graph has a key".
  (let [dir (temp-workspace!)
        f   (str (Files/createTempDirectory "monocle-cfg" (make-array FileAttribute 0))
                 "/monocle.json")]
    (spit f (json/generate-string
             {:version 1
              :workspaces [{:path dir :label "t"}]
              :pinnedLabels [{:name "polish" :color "#F5C542"} "agent-candidate"]}))
    (let [ctx      {:beads/client {:bd-bin missing-bd :timeout-ms 1000}
                    :workspace/registry {:file f :default-workspace "/nonexistent/x"}
                    :page-size 40}
          resolved (views/resolve-request ctx {:request-method :get
                                               :query-params {"ws" dir} :cookies {}})]
      (is (= [{:name "polish" :color "#f5c542"} {:name "agent-candidate"}]
             (:pinned resolved))
          "read, normalised, and carried on the resolved request")
      (is (= dir (:path (:ws resolved))) "off the SAME parse as the workspace list")))
  (testing "no pinnedLabels key is simply no pinned labels"
    (let [f (str (Files/createTempDirectory "monocle-cfg" (make-array FileAttribute 0))
                 "/monocle.json")]
      (spit f (json/generate-string {:version 1 :workspaces []}))
      (is (= [] (:pinned (views/resolve-request
                          {:workspace/registry {:file f :default-workspace "/nonexistent/x"}}
                          {:request-method :get :query-params {} :cookies {}})))))))

(deftest the-label-filter-leads-with-the-pinned-labels
  ;; FR-024c's chooser, with the user's workflow labels lifted out of the long
  ;; tail. Both groups are <optgroup>s: position alone does not say why the
  ;; first two are first.
  (let [issues [{:labels ["zebra" "polish"]} {:labels ["apple"]}]
        html   (render (#'vs/toolbar "/" {:page 1} issues
                                        {:statuses ["open"] :match-count 2
                                         :pinned [{:name "polish"} {:name "flaky"}]}))
        pinned (second (re-find #"<optgroup label=\"Pinned\">(.*?)</optgroup>" html))]
    (is (some? pinned) "a Pinned group exists")
    (is (string/includes? pinned "polish"))
    (is (string/includes? pinned "flaky") "offered even with nothing carrying it")
    (is (< (string/index-of html "Pinned") (string/index-of html "In use")))
    (is (= 1 (count (re-seq #"value=\"polish\"" html)))
        "a pinned label is not repeated in the in-use group"))
  (testing "with nothing configured the chooser is the flat list it always was"
    (let [html (render (#'vs/toolbar "/" {:page 1} [{:labels ["apple"]}]
                                        {:statuses ["open"] :match-count 1}))]
      (is (not (string/includes? html "optgroup label=\"Pinned\"")))
      (is (string/includes? html "value=\"apple\"")))))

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
  (let [js (vs/clear-filters-js "/")]
    (doseq [{:keys [signal]} vs/filter-params]
      (is (string/includes? js (str "$" signal "='';")) signal))
    (is (not (string/includes? js "$gissue='';")) "the open issue survives")
    (is (not (string/includes? js "$gws='';")) "the workspace pin survives")
    (is (not (string/includes? js "$gcollapsed='';")) "folded subtrees survive"))
  (testing "and every filter rides the fetch query string"
    (is (= #{:ready :type :priority :assignee :label :issue :ws :collapsed}
           (set (map :param vs/extra-filters)))
        "engine-owned q/status excluded; issue, ws and collapse carried")
    (is (every? (comp seq :signal) vs/extra-filters))))

(deftest every-page-has-one-h1
  ;; The visible title was removed by design; a document with no h1 leaves
  ;; screen-reader heading navigation starting at the panel's h3.
  (let [html (views/page-shell {} "Monocle" [:p "body"])]
    (is (= 1 (count (re-seq #"<h1" html))))
    (is (string/includes? html "Monocle"))))

(deftest the-shell-links-both-favicons
  ;; The raster comes FIRST so a browser without SVG-icon support keeps it;
  ;; the SVG wins where it is understood. Both are content-versioned like
  ;; every other asset, so a redrawn mark is not served from cache.
  (let [html (views/page-shell {} "Monocle" [:p "body"])]
    (is (re-find #"<link href=\"/assets/img/favicon-32\.png\?v=\d+\"[^>]*rel=\"icon\"" html))
    (is (re-find #"<link href=\"/assets/img/favicon\.svg\?v=\d+\"[^>]*rel=\"icon\"" html))
    (is (< (string/index-of html "favicon-32.png") (string/index-of html "favicon.svg"))
        "the PNG is declared before the SVG")))

(deftest the-notice-region-is-outside-both-morph-targets
  ;; FR-009a. A close dismisses the panel and refreshes the list, so a notice
  ;; rendered inside either would be destroyed by the write that produced it.
  (let [html (render (views/notice {:kind :ok :text "Closed mono-1."}))]
    (is (string/includes? html "id=\"notice\""))
    (is (string/includes? html "notice-ok"))
    (is (string/includes? html "Closed mono-1.")))
  (testing "the empty state still renders the element — an absent target cannot be patched"
    (let [html (render (views/notice nil))]
      (is (string/includes? html "id=\"notice\""))
      (is (not (string/includes? html "notice-ok")))
      (is (not (string/includes? html "notice-warn")))
      (is (re-find #"<div[^>]*></div>" html) "empty, so .notice:empty hides it")))
  (testing "one stamp, every kind"
    (is (string/includes? (render (views/notice {:kind :warn :text "x"})) "notice-warn")))
  (testing "text renders as text, never as markup (FR-009)"
    (is (string/includes? (render (views/notice {:kind :ok :text "<b>hi</b>"}))
                          "&lt;b&gt;hi&lt;/b&gt;"))))

(deftest an-ordinary-navigation-renders-an-empty-notice
  ;; The region belongs to the shell, so any full render clears it — no timer,
  ;; and nothing to expire server-side.
  (let [html (:body (views/list-page (ctx) {:query-params {} :cookies {}}))]
    (is (string/includes? html "id=\"notice\""))
    ;; between the nav and the split, and outside both targets
    (is (< (string/index-of html "id=\"notice\"")
           (string/index-of html "id=\"issue-grid\"")))
    (is (< (string/index-of html "top-nav") (string/index-of html "id=\"notice\"")))))

(deftest every-page-names-the-bd-that-answered
  ;; monocle-4jc: bd's output is Monocle's contract, and which bd produced it
  ;; was only ever stated once, in a startup log line nobody has open.
  (testing "a healthy read shows the number, with the whole line in the title"
    (with-redefs [client/version-info (constantly {:version "1.0.3"
                                                   :raw "bd version 1.0.3 (Homebrew)"})]
      (doseq [[page html] {"/"          (:body (views/list-page (ctx) {:query-params {} :cookies {}}))
                           "/issue/:id" (:body (views/issue-page
                                                (ctx) {:query-params {} :cookies {}
                                                       :path-params  {:id "mono-1"}}))}]
        (is (string/includes? html "nav-bd") page)
        (is (string/includes? html "bd 1.0.3") page)
        (is (string/includes? html "title=\"bd version 1.0.3 (Homebrew)\"") page))))
  (testing "a bd that cannot be read says so — an absent chip reads as a healthy bd"
    ;; ctx's bd-bin cannot be spawned, so this is the real failure path
    (let [html (:body (views/list-page (ctx) {:query-params {} :cookies {}}))]
      (is (string/includes? html "nav-bd-unknown"))
      (is (string/includes? html "bd ?"))))
  (testing "and it lives in the nav, outside every morph target"
    (with-redefs [client/version-info (constantly {:version "1.0.3" :raw "bd version 1.0.3"})]
      (let [html (:body (views/list-page (ctx) {:query-params {} :cookies {}}))]
        (is (< (string/index-of html "nav-bd")
               (string/index-of html "id=\"issue-grid\"")))))))

(deftest the-nav-links-pin-the-workspace-they-were-clicked-in
  ;; The session cookie is written ONLY by the selector, so a bare href would
  ;; move a reader who arrived on a ?ws= deep link into a different workspace —
  ;; from a link that claims only to change page.
  (let [dir  (temp-workspace!)
        html (:body (views/list-page (ctx-with-registry dir)
                                     {:query-params {"ws" dir} :cookies {}}))]
    (is (re-find #"href=\"/activity\?ws=[^\"]+\"" html))
    (testing "and the page you are on links to ITSELF, still the current page"
      (is (string/includes? html "aria-current=\"page\""))
      (is (re-find #"<a[^>]*nav-link-on[^>]*href=\"/\?ws=" html))))
  (testing "with no workspace resolved the links are still there, just bare"
    (let [html (:body (views/list-page (ctx) {:query-params {} :cookies {}}))]
      (is (string/includes? html "href=\"/activity\"")))))

(deftest the-active-nav-link-is-the-reset
  ;; monocle-h3d. A bare `/?ws=` names no filter, and view-params reads that
  ;; SILENCE as the default view (ready work, page 1, no open record, nothing
  ;; folded) — so the link carries no cleanup logic, only the discipline of
  ;; carrying nothing but the workspace pin.
  (let [dir  (temp-workspace!)
        html (:body (views/list-page (ctx-with-registry dir)
                                     {:query-params {"ws"        dir
                                                     "q"         "foo"
                                                     "status"    "closed"
                                                     "issue"     "x-1"
                                                     "collapsed" "x-2"
                                                     "page"      "3"}
                                      :cookies {}}))
        href (second (re-find #"<a[^>]*nav-link-on[^>]*href=\"([^\"]+)\"" html))]
    (is (some? href) "the active entry is a link")
    (is (string/starts-with? href "/?ws="))
    (doseq [param ["q=" "status=" "issue=" "collapsed=" "page=" "ready="]]
      (is (not (string/includes? href param))
          (str "the reset carries no " param)))))

(deftest the-dirty-mirror-is-on-the-shell-not-a-morph-target
  ;; FR-008 / glue item 3. The beforeunload listener reads an ATTRIBUTE so the
  ;; signal name stays server-owned; <body> never morphs, so an open editor's
  ;; warning survives every fragment update.
  (let [html (views/page-shell {} "Monocle" [:p "body"])]
    (is (string/includes? html "data-attr:data-dirty"))
    (is (string/includes? html "$dcount"))
    (is (< (string/index-of html "data-attr:data-dirty") (string/index-of html "<main")))))

(deftest the-list-offers-a-revealed-title-pencil-and-nothing-else
  ;; FR-010/FR-010a: the title is the ONE field editable from a row, so a row
  ;; click still means "show me this".
  (let [ws   {:path (temp-workspace!) :label "t" :reachable? true}
        html (render (views/issue-grid (ctx) {:ws ws} {:page 1}))]
    ;; bd cannot be spawned here, so the grid renders its error state — the
    ;; pencil wiring is asserted through the column renderer instead
    (is (string/includes? html "issue-grid")))
  (let [render-title (:render (nth (#'views/issue-columns (java.time.Instant/now)
                                                          {:path "/ws" :reachable? true}
                                                          {:page 1} nil)
                                   2))
        html (render (render-title {:id "mono-1" :title "a title" :type "task"}))]
    (is (string/includes? html "field-edit-reveal") "revealed, not permanent (dense list)")
    (is (string/includes? html (editors/field-element-id :title "mono-1" :list)))
    (is (string/includes? html "evt.stopPropagation()")
        "activating the pencil must not also activate the row")
    (is (string/includes? html "a title")))
  (testing "FR-007: an unreachable workspace renders no pencil at all"
    (let [render-title (:render (nth (#'views/issue-columns (java.time.Instant/now)
                                                            {:path "/ws" :reachable? false}
                                                            {:page 1} nil)
                                     2))
          html (render (render-title {:id "mono-1" :title "a title"}))]
      (is (not (string/includes? html "field-edit")))
      (is (string/includes? html "a title") "the value is still shown"))))

(deftest every-in-page-navigation-warns-before-discarding-an-edit
  ;; FR-008's declarative half: row activation, panel dismiss, browser back and
  ;; the workspace switch all morph an open editor away, so each warns first.
  ;; Only the page-UNLOAD case needs real JS (glue item 3).
  (let [row     (#'vs/open-issue-js "mono-1")
        dismiss vs/dismiss-js
        html    (:body (views/list-page (ctx) {:query-params {} :cookies {}}))]
    (doseq [[label js] [["row activation" row] ["panel dismiss" dismiss]]]
      (is (string/includes? js "$dcount") label)
      (is (string/includes? js "confirm(") label))
    (testing "the guard runs before any state change, not after"
      (is (< (string/index-of row "confirm(") (string/index-of row "$gissue="))))
    (testing "browser back and the workspace switch are guarded on the page too"
      ;; both are attributes, so they arrive HTML-escaped
      (is (string/includes? html "popstate__window"))
      (is (re-find #"data-on:popstate__window=\"[^\"]*\$dcount" html))
      (is (re-find #"data-on:change=\"[^\"]*\$dcount" html)))
    (testing "and none of it is new JS — the glue file still holds three items"
      (let [glue (slurp (io/resource "public/js/monocle.js"))]
        (is (= 3 (count (re-seq #"(?m)^/\* \d\. " glue))))
        (is (= 1 (count (re-seq (re-pattern "addEventListener\\('beforeunload'") glue)))
            "exactly one unload listener, and it is the only real JS in FR-008")))))

;; ---------------------------------------------------------------------------
;; Status as a set, folded subtrees, the panel resizer, the freshness stamp
;; ---------------------------------------------------------------------------

(def ^:private vocab
  ;; a workspace with a custom status, so the row cannot quietly assume bd's
  ;; built-in five
  ["open" "in_progress" "blocked" "deferred" "pinned" "closed"])

(deftest the-status-param-round-trips-through-the-checkbox-row
  ;; Status is the one filter that is a SET, so the control is a row of boxes
  ;; and the param must survive the trip out to them and back.
  (let [set-of  #'vs/status-set
        value-of #'vs/status-value]
    (testing "the two named sets keep their short spellings"
      (is (= "" (value-of (set-of "" vocab) vocab)) "bd's default: all but closed")
      (is (= "all" (value-of (set-of "all" vocab) vocab)))
      (is (not (contains? (set-of "" vocab) "closed")))
      (is (contains? (set-of "" vocab) "pinned") "a custom status is in the default set"))
    (testing "a partial selection is the comma list bd --status already accepts"
      (is (= "open,blocked" (value-of #{"open" "blocked"} vocab)))
      (is (= #{"open" "blocked"} (set-of "open,blocked" vocab)))
      (is (= "open,blocked" (value-of (set-of "blocked,open" vocab) vocab))
          "and it is canonicalised into vocabulary order"))
    (testing "nothing ticked is NOT blank — blank is the default set, its opposite"
      (is (= @#'vs/no-status (value-of #{} vocab)))
      (is (not= "" (value-of #{} vocab)))
      (is (not-any? (query/status-pred @#'vs/no-status)
                    (map #(hash-map :status %) vocab))
          "so the predicate the grid filters with matches no issue")
      (is (some (query/status-pred "") (map #(hash-map :status %) vocab))
          "which blank most certainly does not"))
    (testing "ticking closed onto the default set is 'all'"
      (is (= "all" (value-of (conj (set-of "" vocab) "closed") vocab))))))

(deftest each-status-box-carries-the-result-of-its-own-toggle
  ;; ui-conventions §1: the client moves a server-named value into a signal, it
  ;; does not work the new set out itself. And §8: the id encodes identity AND
  ;; state, so a re-render REPLACES a box the user already clicked rather than
  ;; morphing an attribute that no longer matches the property.
  (let [html (render (#'vs/status-checks "/" {:status ""} vocab))]
    (is (string/includes? html "id=\"st-open-1\"") "ticked by default")
    (is (string/includes? html "id=\"st-closed-0\"") "closed is not")
    (is (string/includes? html "checked=\"checked\""))
    (testing "unticking `open` yields the rest of the default set, spelled out"
      (is (string/includes? html "in_progress,blocked,deferred,pinned")))
    (testing "ticking `closed` yields the whole set"
      ;; hiccup sorts attributes, so the expression precedes the id
      (is (re-find #"&quot;all&quot;[^>]*id=\"st-closed-0\"" html)))
    (testing "the no-JS GET fallback still carries the canonical value"
      (is (string/includes? html "type=\"hidden\""))
      (is (string/includes? html "name=\"status\""))))
  (testing "and a set with nothing in it re-renders with every box clear"
    (let [html (render (#'vs/status-checks "/" {:status @#'vs/no-status} vocab))]
      (is (not (string/includes? html "checked")))
      (is (string/includes? html "id=\"st-open-0\"")))))

(deftest only-a-row-with-children-offers-the-collapse-toggle
  ;; And a leaf renders NO markup at all — not even a reserved slot. Whether a
  ;; row is a parent is fixed for the render, so a blank kept for alignment
  ;; would indent every leaf forever for the sake of the few that are parents.
  (let [toggle #'views/tree-toggle
        parent (render (toggle {} {:id "a" :children [{:id "a.1"}]}))
        leaf   (render (toggle {} {:id "b"}))]
    (is (string/includes? parent "tree-toggle"))
    (is (string/blank? leaf) "a leaf has nothing to fold, and no slot for it")
    (is (string/includes? parent "−") "expanded, so the affordance is to hide")
    (is (string/includes? parent "aria-expanded=\"true\""))
    (testing "the row underneath opens the panel on click — this must not"
      (is (string/includes? parent "evt.stopPropagation()")))
    (testing "the click carries the collapsed list this toggle produces"
      (is (string/includes? parent "$gcollapsed=&quot;a&quot;"))
      (let [collapsed (render (toggle {:collapsed "a"} {:id "a" :children [{:id "a.1"}]}))]
        (is (string/includes? collapsed "+"))
        (is (string/includes? collapsed "aria-expanded=\"false\""))
        (is (string/includes? collapsed "$gcollapsed=&quot;&quot;") "toggling back empties it"))
      (let [third (render (toggle {:collapsed "a,b"} {:id "c" :children [{:id "c.1"}]}))]
        (is (string/includes? third "$gcollapsed=&quot;a,b,c&quot;")
            "folding a third keeps the two already folded")))))

(deftest folded-subtrees-ride-the-view-state-but-are-not-a-filter
  ;; They live in the address like sort and page do, so a reload or a shared
  ;; link restores the same shape — but "clear filters" must not unfold them.
  (is (= "gcollapsed" (get @#'vs/view-signal-of :collapsed))
      "so a write that refreshes the list keeps the folds (vs/signal-params)")
  (is (= "a,b" (:collapsed (vs/view-params {:query-params {"collapsed" "a,b"}}))))
  (is (nil? (:collapsed (vs/view-params {:query-params {"collapsed" "  "}})))
      "blank is absent, not a fold of the empty id")
  (is (= ["a" "b"] (#'views/collapsed-list {:collapsed "a,,b"}))
      "a stray separator is not an id")
  (is (= [] (#'views/collapsed-list {}))))

(deftest the-panel-width-is-a-device-fact-outside-every-morph-target
  ;; ui-conventions §2: the server cannot know a viewport preference, and §7
  ;; licenses an inline style for a data-driven width. The signals live on the
  ;; split, which no fragment replaces, so a drag survives every refetch.
  (let [html (:body (views/list-page (ctx) {:query-params {} :cookies {}}))
        bar  (render (#'vs/panel-resizer))]
    (is (string/includes? html "issue-split"))
    (is (re-find #"class=\"issue-split\"[^>]*data-style" html))
    (is (re-find #"class=\"issue-split\"[^>]*--mc-panel-w" html))
    (is (< (string/index-of html "issue-split") (string/index-of html "id=\"issue-grid\""))
        "the split wraps both targets, so it is never itself replaced")
    (testing "the drag is pointer-captured, so no window-level listener is needed"
      (is (string/includes? bar "setPointerCapture"))
      (is (string/includes? bar "lostpointercapture") "and a lost pointer ends the drag"))
    (testing "reachable without a pointer"
      (is (string/includes? bar "ArrowLeft"))
      (is (string/includes? bar "role=\"separator\""))
      (is (string/includes? bar "tabindex=\"0\"")))
    (testing "and it is still no JS glue"
      (let [glue (slurp (io/resource "public/js/monocle.js"))]
        (is (= 3 (count (re-seq #"(?m)^/\* \d\. " glue))))
        (is (not (string/includes? glue "panelw")))))))

(deftest the-freshness-stamp-is-seeded-before-the-nav-that-reads-it
  ;; $asof/$now are evaluated by the nav, which the shell renders first — a
  ;; seed that arrived later would render the phrase off an absent signal.
  (let [html (views/page-shell {} "Monocle" [:p "body"])]
    (is (re-find #"<body[^>]*data-signals__ifmissing" html))
    (is (re-find #"<body[^>]*&quot;asof&quot;" html))
    (is (re-find #"<body[^>]*&quot;now&quot;" html)))
  (testing "and every grid fetch re-stamps it, because every grid fetch re-reads bd"
    (is (string/includes? (grid/fetch-js "/" "" []) "$asof=Date.now();"))
    (is (string/includes? (vs/clear-filters-js "/") "$asof=Date.now();"))))

;; ── the search box: trimming, and an id as a jump ───────────────────────────

(deftest view-params-trim-at-the-edge
  ;; Space around a value is never meant — it arrives from a paste or a
  ;; hand-edited address — and untrimmed it makes a filter match nothing, an id
  ;; fail to be recognised as one, and %20 ride in the canonical query string
  ;; for the rest of the session.
  (let [p (vs/view-params {:query-params {"q" "  thread-xyz  " "status" " open "
                                             "label" "   " "assignee" "\tmarc\n"}})]
    (is (= "thread-xyz" (:q p)))
    (is (= "open" (:status p)))
    (is (= "marc" (:assignee p)))
    (is (nil? (:label p)) "whitespace only is blank, and blank is dropped")))

(deftest the-jump-line-replaces-the-active-filter-line
  ;; Listing `status=open` beside a closed issue the jump reached is worse than
  ;; saying nothing — the filters are not what produced this row.
  (let [params {:page 1 :q "mc-9" :status "open"}
        html   (render (#'vs/toolbar "/" params []
                                        {:statuses ["open"] :match-count 1
                                         :jump {:id "mc-9" :status "closed"}}))]
    (is (string/includes? html "Jumped to"))
    (is (string/includes? html "mc-9"))
    (is (not (string/includes? html "Active filters")))
    (is (string/includes? html "clear filters") "and the way out is still offered"))
  (testing "with no jump the ordinary line is unchanged"
    (let [html (render (#'vs/toolbar "/" {:page 1 :status "open"} []
                                        {:statuses ["open"] :match-count 3}))]
      (is (string/includes? html "Active filters"))
      (is (not (string/includes? html "Jumped to"))))))

;; ── narrowing to one issue opens it ─────────────────────────────────────────

(deftest the-auto-open-element-moves-a-server-chosen-id-and-nothing-else
  (let [html (render (#'vs/auto-open-single "mc-9"))]
    (is (string/includes? html "data-init"))
    (is (string/includes? html "$gissue=&quot;mc-9&quot;")
        "the id enters the JS context as a JSON literal (Principle VI)")
    (is (string/includes? html "/panel"))
    (is (string/includes? html "hidden") "it has no visual output")
    (is (string/includes? html "confirm(") "and it warns before discarding an edit")
    (is (string/ends-with? (second (re-find #"data-init=\"(.*?)\"" html)) "el.remove()")
        "a one-shot consumes itself, AFTER the fetch — an identical element
         re-delivered by a morph would otherwise never run again"))
  (testing "an id with a quote in it cannot break out of the expression"
    (is (string/includes? (render (#'vs/auto-open-single "a\"b"))
                          "$gissue=&quot;a\\&quot;b&quot;"))))

(deftest effects-ride-inside-the-morph-target
  ;; A one-shot action rendered OUTSIDE #issue-grid would survive every morph
  ;; and so could never fire a second time.
  (let [html (render (grid/render-grid {:grid-id "issue-grid" :columns [] :rows []
                                        :params {:page 1} :query "?page=1"
                                        :effects [:div.auto-open {:hidden true}]}))]
    (is (< (string/index-of html "id=\"issue-grid\"")
           (string/index-of html "auto-open")))))

;; ── copying an issue id ─────────────────────────────────────────────────────

(deftest copying-an-id-is-a-literal-a-message-and-nothing-else
  (let [js (vs/copy-id-js "mc-9")]
    (is (string/includes? js "navigator.clipboard.writeText(\"mc-9\")"))
    (is (string/includes? js "$copied=\"Copied mc-9\""))
    (is (string/includes? js "setTimeout") "no round-trip will clear it")
    (testing "the failure path is handled — a silent no-op looks like success"
      (is (string/includes? js "Could not copy mc-9"))))
  (testing "the id is JSON-encoded into the JS context (Principle VI)"
    (is (string/includes? (vs/copy-id-js "a\"b") "writeText(\"a\\\"b\")")))
  (testing "Option is the modifier a browser gives no click meaning to"
    (let [row (#'vs/open-issue-js "mc-9")]
      (is (string/includes? row "evt.altKey"))
      (is (string/includes? row "clipboard"))
      (is (string/includes? row "ctrlKey||evt.metaKey||evt.shiftKey")
          "the other modifiers still fall through to the row's real link")))
  (testing "the shell holds the line, so the standalone page copies too"
    (let [html (views/page-shell {} "Monocle" [:p "body"])]
      (is (string/includes? html "id=\"copied\""))
      (is (string/includes? html "data-text=\"$copied\""))
      (is (re-find #"<body[^>]*&quot;copied&quot;" html)))))

(deftest hidden-fields-come-out-of-the-users-config-file
  ;; Same shape as the pinned-labels wiring: written in the file, read on the
  ;; request, normalised once, carried on the resolved map — never reached for
  ;; from a renderer.
  (let [dir (temp-workspace!)
        f   (str (Files/createTempDirectory "monocle-cfg" (make-array FileAttribute 0))
                 "/monocle.json")]
    (spit f (json/generate-string {:version 1
                                   :workspaces [{:path dir :label "t"}]
                                   :hiddenFields ["Estimate" "nonesuch"]}))
    (let [resolved (views/resolve-request
                    {:workspace/registry {:file f :default-workspace "/nonexistent/x"}}
                    {:request-method :get :query-params {"ws" dir} :cookies {}})]
      (is (= #{:estimate} (:hidden resolved)) "normalised, and the typo skipped")))
  (testing "no hiddenFields key hides nothing"
    (let [f (str (Files/createTempDirectory "monocle-cfg" (make-array FileAttribute 0))
                 "/monocle.json")]
      (spit f (json/generate-string {:version 1 :workspaces []}))
      (is (= #{} (:hidden (views/resolve-request
                           {:workspace/registry {:file f :default-workspace "/nonexistent/x"}}
                           {:request-method :get :query-params {} :cookies {}})))))))

;; ── the ready filter ────────────────────────────────────────────────────────

(deftest ready-leads-the-status-row-and-toggles-through-one-signal
  (let [html (render (#'vs/status-checks "/" {:status ""} vocab))]
    (is (string/includes? html "id=\"st-ready-0\"") "off by default")
    (is (string/includes? html "ready-check") "and set apart from the statuses")
    (testing "its toggle moves a literal into the one signal (§1)"
      (is (string/includes? html "$gready=&quot;1&quot;;")))
    (testing "the no-JS GET fallback carries it too"
      (is (string/includes? html "name=\"ready\""))))
  (testing "and unticking it clears the signal rather than inventing a value"
    (let [html (render (#'vs/status-checks "/" {:status "" :ready "1"} vocab))]
      (is (string/includes? html "id=\"st-ready-1\""))
      (is (string/includes? html "$gready=&quot;&quot;;")))))

(deftest ready-takes-the-status-row-out-of-play
  ;; FR-007: ready work is open-only, so a status tick under it could only
  ;; subtract from a set that is already narrower — a click that silently does
  ;; nothing. Disabled and dimmed, never hidden: the set that comes back when
  ;; ready is unticked has to stay readable.
  (let [off (render (#'vs/status-checks "/" {:status ""} vocab))
        on  (render (#'vs/status-checks "/" {:status "" :ready "1"} vocab))]
    (is (not (string/includes? off "disabled")))
    (is (string/includes? on "disabled"))
    (is (string/includes? on "status-boxes-off"))
    (is (string/includes? on "checked") "the ticks are still shown")
    (testing "and every box id changes, so the morph REPLACES rather than patches (§8)"
      (is (string/includes? on "id=\"st-open-1-off\""))
      (is (not (string/includes? on "id=\"st-open-1\""))))))

(deftest ready-is-a-flag-in-the-active-filter-line-and-swallows-status
  (let [line (fn [params]
               (render (#'vs/toolbar "/" params [] {:statuses vocab :match-count 3})))]
    (testing "a flag prints its label alone, not `ready work1`"
      (let [html (line {:ready "1"})]
        (is (string/includes? html "ready work"))
        (is (not (string/includes? html "ready work1")))))
    (testing "and the status it disregarded is not listed as if it applied"
      (let [html (line {:ready "1" :status "all" :type "bug"})]
        (is (not (string/includes? html "status=all")))
        (is (string/includes? html "type=bug") "the filters bd ready takes still show")
        (is (string/includes? html "status filter off") "and the line says why")))
    (testing "without ready the status filter is listed as usual"
      (is (string/includes? (line {:status "all"}) "status=all")))))

(deftest no-ready-work-is-an-answer-not-a-filter-mistake
  (let [empty-state (partial #'vs/empty-state "/")]
    (is (string/includes? (render (empty-state {:ready "1"})) "No ready work"))
    (is (not (string/includes? (render (empty-state {:ready "1"})) "clear filters"))
        "there is nothing to undo — an empty ready view is a real answer")
    (testing "but ready PLUS another filter is back to the ordinary message"
      (is (string/includes? (render (empty-state {:ready "1" :type "bug"}))
                            "Filters are hiding")))
    (testing "and without it nothing changed"
      (is (string/includes? (render (empty-state {})) "No open issues"))
      (is (string/includes? (render (empty-state {:type "bug"})) "Filters are hiding")))))

(deftest ready-is-canonicalised-where-it-enters
  (let [p #(:ready (vs/view-params {:query-params {"ready" %}}))]
    (is (= "1" (p "1")))
    (is (= "1" (p "true")) "any non-blank means on, and leaves as the one spelling")
    (is (= "1" (p " yes ")))
    (is (nil? (p "")) "blank is off")))

(deftest ready-is-the-default-until-the-request-says-otherwise
  ;; The app opens on the question a tracker is opened to answer. A request
  ;; that names no filter at all — a bare `/` — gets ready work; one that names
  ;; any filter is taken at its word.
  (let [ready #(:ready (vs/view-params {:query-params %}))]
    (is (= "1" (ready {})) "a bare / opens on ready work")
    (is (= "1" (ready {"page" "2" "ws" "/tmp/x" "issue" "monocle-1"}))
        "and so does one carrying only non-filter params")
    (testing "unticking it states the off, and the off is honoured"
      ;; every toolbar fetch spells the whole filter set, blanks included
      (is (nil? (ready {"q" "" "status" "" "ready" "" "type" "" "priority" ""
                        "assignee" "" "label" "" "page" "1"}))))
    (testing "a request naming some OTHER filter is not a request for ready"
      (is (nil? (ready {"status" "all"})))
      (is (nil? (ready {"q" "auth"}))))
    (testing "and asking for it explicitly still works"
      (is (= "1" (ready {"q" "auth" "ready" "1"}))))))

(deftest a-seed-sits-above-every-eager-reader-of-it
  ;; monocle-102. The nav's cross-page link reads all thirteen view-state
  ;; signals with data-attr:href, and the nav is rendered FIRST. Datastar
  ;; creates a signal on first read, empty, so the seed that used to live on
  ;; grid/view-shell — below the nav — found every key present and seeded
  ;; nothing: a ?ws= deep link was silently swapped for the default workspace
  ;; by the first row click. The seed lives on <body> now, above every reader.
  (let [dir  (temp-workspace!)
        html (:body (views/list-page (ctx-with-registry dir)
                                     {:query-params {"status" "open,closed"
                                                     "label"  "US1"
                                                     "ws"     dir}
                                      :cookies {}}))]
    (is (empty? (ts/seed-order-violations html)))
    (testing "and the pin the deep link named is what the seed carries"
      (is (re-find (re-pattern (str "<body[^>]*&quot;gws&quot;:&quot;"
                                    (java.util.regex.Pattern/quote dir)
                                    "&quot;"))
                   html))
      (is (re-find #"<body[^>]*&quot;gstatus&quot;:&quot;open,closed&quot;" html))
      (is (re-find #"<body[^>]*&quot;glabel&quot;:&quot;US1&quot;" html)))
    (testing "and the view state is seeded in exactly one place"
      ;; the create form keeps its own seed — it is above its own readers and
      ;; shares no signal with the view state. What must not come back is a
      ;; SECOND seed of the view state, below the nav, quietly doing nothing.
      (is (= 1 (count (re-seq #"&quot;gws&quot;:" html))))
      (is (= 1 (count (re-seq #"&quot;panelw&quot;:" html)))))))

