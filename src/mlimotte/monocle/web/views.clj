(ns mlimotte.monocle.web.views
  "Server-rendered pages and their handlers: the page shell, the split
   list+panel page (/), the #issue-grid and #issue-panel fragments (/grid,
   /panel), the standalone issue page (/issue/:id), and the workspace
   select/add POSTs. Handlers receive their dependencies (bd client, workspace
   registry, page size) from the route-table closure in server.clj — nothing
   reaches for a global.

   The list page follows ui-conventions.md §3/§9: a shell OUTSIDE both morph
   targets owns the view-state signals; each fragment endpoint returns the
   same function's output the full page embeds (shared-renderer invariant);
   the canonical query string is stamped on each target's data-query."
  (:require [cheshire.core :as cheshire]
            [clojure.string :as string]
            [hiccup.util :as hu]
            [hiccup2.core :as h]
            [java-time.api :as jt]
            [mlimotte.monocle.beads.client :as client]
            [mlimotte.monocle.beads.issue :as issue]
            [mlimotte.monocle.beads.query :as query]
            [mlimotte.monocle.beads.tree :as tree]
            [mlimotte.monocle.web.assets :as assets]
            [mlimotte.monocle.web.datastar :as datastar]
            [mlimotte.monocle.web.grid :as grid]
            [mlimotte.monocle.web.issue-panel :as panel]
            [mlimotte.monocle.web.nav :as nav]
            [mlimotte.monocle.workspace :as workspace]
            [taoensso.telemere :as log]))

(def ^:private pico-cdn
  "https://cdn.jsdelivr.net/npm/@picocss/pico@2/css/pico.classless.min.css")

(defn page-shell
  "Wrap body content in a full HTML document: Pico classless for base typography,
   then the Monocle token layer + stylesheet, then Datastar."
  [title & body]
  (str
   (h/html
    (hu/raw-string "<!DOCTYPE html>")
    [:html {:lang "en" :data-theme "light"}
     [:head
      [:meta {:charset "utf-8"}]
      [:meta {:name "viewport" :content "width=device-width, initial-scale=1"}]
      [:title title]
      [:link {:rel "stylesheet" :href pico-cdn}]
      [:link {:rel "stylesheet" :href (assets/asset-href "/css/tokens.css")}]
      [:link {:rel "stylesheet" :href (assets/asset-href "/css/app.css")}]
      [:script {:type "module" :src assets/datastar-cdn}]
      [:script {:src (assets/asset-href "/js/monocle.js") :defer true}]]
     [:body.monocle-shell
      [:main body]]])))

(defn render-html
  "Ring response wrapping `body` in the page shell."
  [title & body]
  {:status  200
   :headers {"Content-Type" "text/html; charset=utf-8"}
   :body    (apply page-shell title body)})

;; ---------------------------------------------------------------------------
;; View params — the query-string surface shared by / and /grid
;; ---------------------------------------------------------------------------

(def extra-filters
  "Grid filters beyond the engine's q/status/sort/dir/page, plus the open
   issue: {:param query-param :signal signal-name}. One fixed signal each —
   the signal set never grows with the data (Principle IV)."
  [{:param :type     :signal "gtype"}
   {:param :priority :signal "gpriority"}
   {:param :assignee :signal "gassignee"}
   {:param :label    :signal "glabel"}
   {:param :issue    :signal "gissue"}
   {:param :ws       :signal "gws"}])

(defn view-params
  "Parse the shared view params (contracts/http-routes.md) from a request.
   Blank values are dropped; :page defaults to 1."
  [req]
  (let [qp (:query-params req)
        p  (fn [k] (let [v (get qp k)] (when-not (string/blank? v) v)))]
    {:q        (p "q")
     :status   (p "status")
     :type     (p "type")
     :priority (p "priority")
     :assignee (p "assignee")
     :label    (p "label")
     :sort     (p "sort")
     :dir      (p "dir")
     :page     (max 1 (or (some-> (p "page") parse-long) 1))
     :issue    (p "issue")
     :ws       (p "ws")}))

(def ^:private ws-cookie "monocle-ws")

(defn active-workspace
  "Resolve the active workspace: the ?ws param when it names a REGISTERED
   workspace (never an arbitrary path — ws becomes bd's working directory),
   else the session cookie (FR-010), else the launch directory when it is a
   workspace (FR-011), else nil."
  [registry-cfg registry params req]
  (or (some->> (:ws params) (workspace/find-workspace registry))
      (some->> (get-in req [:cookies ws-cookie :value])
               (workspace/find-workspace registry))
      (workspace/launch-workspace registry-cfg)))

(defn- nav-workspaces
  "The selector's list: the registry's workspaces, plus the active one when it
   is not registered (e.g. an unregistered launch directory)."
  [registry active]
  (if (and active (not (workspace/find-workspace registry (:path active))))
    (conj (:workspaces registry) active)
    (:workspaces registry)))

;; ---------------------------------------------------------------------------
;; The issue grid — the #issue-grid morph target (shared renderer)
;; ---------------------------------------------------------------------------

(defn- open-issue-js
  "Datastar click expression opening `id` in the detail panel: set the single
   $gissue signal, fetch ONLY the panel (D2 — the list is not re-rendered).
   The id enters the JS context via cheshire (Principle VI). Modified clicks
   fall through to the row's real link (FR-038). el.focus() moves focus onto
   the row itself, so a click on the title LINK marks the row the same way a
   click on any other cell does (the link would otherwise keep focus)."
  [id]
  (str "if(!(evt.ctrlKey||evt.metaKey||evt.shiftKey)){evt.preventDefault();"
       "el.focus();"
       "$gissue=" (cheshire/generate-string id) ";"
       "@get('/panel'+" (grid/signal-query-js extra-filters) ")}"))

(def ^:private dismiss-js
  "Datastar expression dismissing the panel (FR-034): clear $gissue and
   refetch the (now empty) panel — a state change, not a CSS hide."
  (str "$gissue='';@get('/panel'+" (grid/signal-query-js extra-filters) ")"))

(def ^:private type-icons
  "issue type → glyph, ordered for the legend. Unknown types fall back to •
   (their name still shows on the icon's hover). Bold, saturated glyphs — ✨
   washed out against white."
  [["bug" "🐞"] ["feature" "🚀"] ["task" "📋"] ["epic" "🎯"]
   ["chore" "🧹"] ["decision" "⚖️"]])

(def ^:private type-icon-map (into {} type-icons))

(def ^:private title-legend
  (str "Type icons: "
       (string/join " · " (map (fn [[t i]] (str i " " t)) type-icons))
       " · • other"))

(defn- type-icon
  "The row's type as a leading glyph; the type name rides on hover."
  [type]
  [:span.type-icon {:title (or type "unknown")}
   (get type-icon-map type "•")])

(defn- issue-columns
  "Column spec for the issue list: id (carries the tree indent), status,
   priority, title — type icon + link + label pills inline — and the stacked
   status-aware date. Type/assignee/labels lost their columns to give title
   the width (they remain filters, and type shows as the icon). The title is
   a REAL link to the full-page address (FR-038); the Title header's hover is
   the icon legend."
  [now ws]
  [{:key :id       :header "Id / Status" :sort-key "id" :td-class "cell-id"
    ;; a combined column sorts by EITHER field — one link each in the header
    :sort-links [["id" "Id"] ["status" "Status"]]
    :render (fn [row]
              (list [:span.id-line (:id row)]
                    [:span.status-line (:status row)]))}
   {:key :priority :header "Pri"      :sort-key "priority" :render #(some->> (:priority %) (str "P"))}
   {:key :title    :header "Title"    :sort-key "title"    :td-class "cell-title"
    :th-attrs {:class "th-title" :title title-legend}
    :sort-links [["title" "Title"] ["type" "Type"]]
    :render (fn [row]
              (list (type-icon (:type row))
                    [:a.row-link {:href (panel/issue-href ws (:id row))} (:title row)]
                    (grid/label-pills (:labels row))))}
   {:key :date     :header "Date"     :sort-key "date"     :render #(grid/date-cell now %)
    :td-class "cell-date"}])

(defn- issue-row-attrs
  "Per-row attributes: depth class (FR-002d), context marking (FR-002f), the
   selection mirror — ONE attribute per row, ZERO signals per row (Principle
   IV.2) — the panel-open click, and focusability for keyboard nav (FR-037)."
  [row]
  {:class (cond-> (grid/depth-class row)
            (false? (:match? row)) (str " context-row"))
   :tabindex -1
   "data-class:selected" (str "$gissue===" (cheshire/generate-string (:id row)))
   "data-on:click" (open-issue-js (:id row))})

(defn- grid-shell
  "The #issue-grid element for non-table states (no workspace, bd failure) —
   same id and data-query stamp as the real grid, so morphs still land."
  [query & body]
  [:div {:id "issue-grid" :class "monocle-grid" :data-query (or query "?page=1")}
   body])

(defn- bd-error
  "The FR-005 error state: what failed and its stderr, inside the morph target.
   Never an empty table."
  [ws res]
  [:div.bd-error
   [:p [:strong "bd failed"] " for " [:code (:path ws)]]
   [:p.muted [:code (string/join " " (:cmd res))]]
   [:pre (or (not-empty (:stderr res))
             (when (= :timeout (:kind res))
               (str "Timed out after " (:timeout-ms res) "ms — process killed."))
             (str "failure: " (:kind res)))]])

(defn- filters-active?
  "True when any user-visible filter narrows the set beyond the default."
  [params]
  (boolean (some params [:q :status :type :priority :assignee :label])))

(def ^:private clear-filters-js
  "One action clears every filter (FR-023): reset the filter signals and
   refetch from page 1."
  (grid/fetch-js "/" "$gq='';$gstatus='';$gtype='';$gpriority='';$gassignee='';$glabel='';$gpage=1;"
                 extra-filters))

(defn- clear-filters-link []
  [:a.clear-filters {:href "/" "data-on:click" clear-filters-js} "clear filters"])

(defn- empty-state
  "FR-006: a distinguishable message, never a blank table. The default view
   hides closed issues; saying so keeps the exclusion visible (FR-003). The
   filtered-empty state explains itself and offers the clear (US4 sc. 3)."
  [params]
  (if (filters-active? params)
    [:span "Filters are hiding every issue in this workspace — " (clear-filters-link) "."]
    [:span "No open issues in this workspace. "
     [:span.muted "Closed issues are hidden by the default status filter — "]
     (clear-filters-link) [:span.muted " shows only the default set; pick status "
                           [:code "all"] " to include closed."]]))

(def ^:private status-options
  ;; "" is bd's default set — NOT the same as status=open (it keeps
  ;; in_progress/blocked/deferred too); the option text says so (FR-024c).
  [["" "Status: not closed"]
   ["open" "open"] ["in_progress" "in_progress"] ["blocked" "blocked"]
   ["deferred" "deferred"] ["closed" "closed"] ["all" "all"]])

(defn- toolbar
  "Filter form (search + selects, options derived from the workspace's own
   data) and, when filters are active, the visible active-filter line with the
   MATCH count (FR-002f — context rows don't count) and a one-action clear.
   Each select's empty option carries its dimension name, so the row needs no
   captions and stays one line tall."
  [params all-issues match-count]
  (let [opt     (fn [label-txt vs] (cons ["" label-txt] (map #(vector % %) vs)))
        selects [{:param :status :signal "gstatus"
                  :title "bd's default set: everything except closed"
                  :options status-options}
                 {:param :type :signal "gtype"
                  :options (opt "Type" (sort (distinct (keep :type all-issues))))}
                 {:param :priority :signal "gpriority"
                  :title "P0 is highest"
                  :options (cons ["" "Priority"]
                                 (map #(vector (str %) (str "P" % (when (zero? %) " (highest)")))
                                      (range 5)))}
                 {:param :assignee :signal "gassignee"
                  :options (opt "Assignee" (sort (distinct (keep :assignee all-issues))))}
                 {:param :label :signal "glabel"
                  ;; FR-024c: bd --label is AND / must-have — said here and in
                  ;; the active-filters line ("label(all)=")
                  :title "must have the selected label (bd --label semantics)"
                  :options (opt "Label"
                                (sort (distinct (mapcat :labels all-issues))))}]]
    [:div.grid-toolbar
     (grid/filter-form "/" params {:placeholder "Filter title or id…"
                                   :filters extra-filters
                                   :selects selects})
     (when (filters-active? params)
       [:p.active-filters
        [:span.muted "Active filters: "]
        (->> [[:q "title/id~"] [:status "status="] [:type "type="]
              [:priority "priority="] [:assignee "assignee="] [:label "label(all)="]]
             (keep (fn [[k label]] (when-let [v (get params k)] (str label v))))
             (string/join ", "))
        (str " — " match-count (if (= 1 match-count) " match · " " matches · "))
        (clear-filters-link)])]))

(defn issue-grid
  "Render the #issue-grid morph target for one workspace + params: fetch the
   workspace's FULL set (the tree requires it — FR-024a), assemble, filter,
   sort, page, render. bd failures render an error state inside the target
   (FR-005), never an empty table."
  [{:keys [beads-client page-size]} ws params]
  (let [query (grid/query-string params extra-filters)]
    (cond
      (not ws)
      (grid-shell query [:p.muted "Choose a workspace using the selector above."])

      ;; FR-012: unreachable — re-derived on every read, never cached. The nav
      ;; sits outside this target, so other workspaces remain selectable.
      (not (:reachable? ws))
      (grid-shell query
                  [:div.bd-error
                   [:p [:strong "Workspace unreachable"] ": " [:code (:path ws)]]
                   [:p "The directory is missing or contains no " [:code ".beads/"]
                    " — pick another workspace above."]])

      :else
      (let [res (client/list-issues beads-client (:path ws))]
        (if-not (:ok? res)
          (grid-shell query (bd-error ws res))
          (let [now        (jt/instant)
                parsed     (issue/parse-list (:out res))
                roots      (-> parsed
                               tree/assemble
                               (query/filter-tree (query/filter-pred params))
                               (query/sort-tree (:sort params) (:dir params)))
                page-roots (query/paginate roots (:page params) page-size)
                rows       (tree/flatten-tree page-roots)
                base       "/"]
            (grid/render-grid
             {:grid-id     "issue-grid"
              :columns     (issue-columns now ws)
              :rows        rows
              :params      params
              :query       (or query "?page=1")
              :sort-header (fn [{:keys [sort-key header th-attrs sort-links]} p]
                             (if sort-links
                               (into [:th (or th-attrs {})]
                                     (interpose [:span.sort-sep " / "]
                                                (map (fn [[sk label]]
                                                       (grid/sort-link base p sk label extra-filters))
                                                     sort-links)))
                               (grid/sort-header base p sort-key header extra-filters th-attrs)))
              :toolbar     (toolbar params parsed (query/count-matches roots))
              :pagination  (grid/pagination base params (count roots)
                                            {:unit      "top-level issue"
                                             :page-size page-size
                                             :filters   extra-filters})
              :row-attrs   issue-row-attrs
              :empty-state (empty-state params)})))))))

;; ---------------------------------------------------------------------------
;; The issue panel — the #issue-panel morph target (shared renderer)
;; ---------------------------------------------------------------------------

(defn issue-panel
  "Render the #issue-panel morph target: empty when no issue is open, the full
   detail otherwise — re-read from bd on EVERY request (FR-036). `standalone?`
   drops the panel chrome (dismiss, open-full-page) for the /issue/:id page.
   Returns {:element hiccup :found? bool}."
  [{:keys [beads-client]} ws params & {:keys [standalone?]}]
  (let [query   (or (grid/query-string params extra-filters) "?page=1")
        id      (:issue params)
        open    (when-not standalone? open-issue-js)
        dismiss (when-not standalone? dismiss-js)]
    (cond
      (or (nil? ws) (nil? id))
      {:element (panel/empty-panel query) :found? true}

      :else
      (let [res (client/show-issue beads-client (:path ws) id)]
        (cond
          (:ok? res)
          (if-let [parsed (issue/parse-show (:out res))]
            (let [cres     (client/comments beads-client (:path ws) id)
                  comments (if (:ok? cres)
                             (issue/parse-comments (:out cres))
                             (do (log/log! {:level :warn
                                            :data  {:msg "bd comments failed"
                                                    :id id :kind (:kind cres)}})
                                 []))]
              {:element (panel/render {:ws ws :issue parsed :comments comments
                                       :query query :open-js open
                                       :dismiss-js dismiss})
               :found? true})
            {:element (panel/not-found ws id query dismiss) :found? false})

          ;; bd exits 1 with this stderr for an unknown id — a not-found state,
          ;; not an error state (FR-035)
          (and (= :exit (:kind res))
               (re-find #"no issues? found" (str (:stderr res))))
          {:element (panel/not-found ws id query dismiss) :found? false}

          :else
          {:element [:aside {:id "issue-panel" :class "issue-panel" :data-query query}
                     (bd-error ws res)]
           :found? false})))))

;; ---------------------------------------------------------------------------
;; Handlers
;; ---------------------------------------------------------------------------

(defn- resolve-request
  "params + active workspace for a request. The RESOLVED workspace is stamped
   back into :ws, so the canonical query string and the gws signal seed always
   carry it — every history entry pins its workspace, and a fetch issued from
   a back/forward-restored page stays in that page's workspace instead of
   silently following the session cookie (docs/decisions.md 2026-08-13)."
  [ctx req]
  (let [params   (view-params req)
        reg-cfg  (:workspace/registry ctx)
        registry (workspace/read-registry reg-cfg)
        ws       (active-workspace reg-cfg registry params req)]
    {:params   (cond-> params ws (assoc :ws (:path ws)))
     :registry registry
     :ws       ws}))

(defn list-page
  "GET / — the full list page: nav + shell owning the view-state signals, with
   the split master-detail layout (ui-conventions.md §9): #issue-grid and
   #issue-panel as sibling morph targets, each embedded by the same function
   its fragment endpoint returns. `nav-opts` threads add-workspace feedback
   back into the nav form."
  [ctx req & [nav-opts]]
  (let [{:keys [params registry ws]} (resolve-request ctx req)]
    (render-html "Monocle"
                 (nav/top-nav (nav-workspaces registry ws) ws
                              (merge {:error (:error registry)} nav-opts))
                 (grid/view-shell
                  {:grid-url       (grid/grid-url "/")
                   :params         params
                   :filters        extra-filters
                   ;; back/forward must restore the panel too (FR-033)
                   :popstate-extra "@get('/panel'+(location.search||''))"}
                  ;; Busy indicator (FR-005b): $fetching is set by data-indicator
                  ;; on every fetching control; CSS delays visibility ~300ms so
                  ;; fast responses never flash. Lives OUTSIDE the morph targets.
                  [:span#busy.busy-indicator
                   {"data-class:loading" "$fetching"} "loading…"]
                  [:div.issue-split
                   (issue-grid ctx ws params)
                   (:element (issue-panel ctx ws params))]))))

(defn grid-fragment
  "GET /grid — the #issue-grid fragment ONLY. No data-signals here: the
   view-state signals live on the shell, outside the morph target."
  [ctx req]
  (let [{:keys [params ws]} (resolve-request ctx req)]
    (datastar/html-fragment (issue-grid ctx ws params))))

(defn panel-fragment
  "GET /panel — the #issue-panel fragment ONLY (FR-028): a row activation
   fetches this and morphs the panel, never the list."
  [ctx req]
  (let [{:keys [params ws]} (resolve-request ctx req)]
    (datastar/html-fragment (:element (issue-panel ctx ws params)))))

(defn issue-page
  "GET /issue/:id — the standalone full page for one issue (FR-032), target of
   every row's real link (FR-038). 404 with the same not-found body when the
   id is absent from the active workspace."
  [ctx req]
  (let [{:keys [params registry ws]} (resolve-request ctx req)
        id     (get-in req [:path-params :id])
        params (assoc params :issue id)
        {:keys [element found?]} (issue-panel ctx ws params :standalone? true)]
    (-> (render-html (or id "Monocle")
                     (nav/top-nav (nav-workspaces registry ws) ws
                                  {:error (:error registry)})
                     [:div.issue-standalone element])
        (assoc :status (if found? 200 404)))))

(defn select-workspace
  "POST /workspace/select — set the session's active workspace (FR-009/010)
   and redirect to a bare `/`: a fresh page with NO query params, so a filter
   active in the previous workspace is cleared rather than silently applied to
   the new one (US4 scenario 4). Only a registered workspace is accepted —
   the value becomes bd's working directory."
  [ctx req]
  (let [path     (get-in req [:form-params "ws"])
        registry (workspace/read-registry (:workspace/registry ctx))]
    (if (workspace/find-workspace registry path)
      {:status  303
       :headers {"Location" "/"}
       :cookies {ws-cookie {:value path :path "/" :http-only true :same-site :lax}}}
      {:status 303 :headers {"Location" "/"}})))

(defn add-workspace
  "POST /workspace/add — validate and persist a new workspace (US5). Success
   (including an already-registered path, FR-017) selects the entry and
   redirects to `/`; a rejection re-renders the page with the failed check
   named and the file untouched (FR-016)."
  [ctx req]
  (let [input  (get-in req [:form-params "path"])
        result (workspace/add-workspace! (:workspace/registry ctx) input)]
    (if (:ok? result)
      {:status  303
       :headers {"Location" "/"}
       :cookies {ws-cookie {:value (:path result) :path "/"
                            :http-only true :same-site :lax}}}
      (list-page ctx req {:add-error (:message result) :add-value input}))))
