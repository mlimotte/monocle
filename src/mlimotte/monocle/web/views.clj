(ns mlimotte.monocle.web.views
  "Server-rendered pages and their handlers: the page shell, the split
   list+panel page (/), the #issue-grid and #issue-panel fragments (/grid,
   /panel), the #notice region every write reports into, the standalone issue
   page (/issue/:id), and the workspace select/add POSTs. Handlers receive
   their dependencies (bd client, workspace registry, page size) from the
   route-table closure in server.clj — nothing reaches for a global.

   The list page follows ui-conventions.md §3/§9: a shell OUTSIDE both morph
   targets owns the view-state signals; each fragment endpoint returns the
   same function's output the full page embeds (shared-renderer invariant);
   the canonical query string is stamped on each target's data-query.

   The filter/search contract itself lives in `web.viewstate`, because the
   graph page (/graph) drives the same toolbar against its own fragment. What
   is left here is the LIST: its columns, its tree folds, and the handlers."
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
            [mlimotte.monocle.web.editors :as editors]
            [mlimotte.monocle.web.grid :as grid]
            [mlimotte.monocle.web.issue-panel :as panel]
            [mlimotte.monocle.web.labels :as labels]
            [mlimotte.monocle.web.nav :as nav]
            [mlimotte.monocle.web.theme :as theme]
            [mlimotte.monocle.web.viewstate :as vs]
            [mlimotte.monocle.workspace :as workspace]))

(def ^:private pico-cdn
  "https://cdn.jsdelivr.net/npm/@picocss/pico@2/css/pico.classless.min.css")

(defn page-shell
  "Wrap body content in a full HTML document: Pico classless for base typography,
   then the Monocle token layer + stylesheet, then Datastar.

   `opts` carries `:theme` — the user's configured color scheme, already
   normalized (`web/theme`). It reaches the document as an attribute on
   `<html>` and nowhere else: that one attribute selects the dark token block
   in `tokens.css` AND flips Pico, and for `\"system\"` it is absent, which is
   the only spelling either of them reads as \"follow the OS\".

   `opts` also carries `:signals` — the page's own seeds, merged into the
   <body> seed below. A page that owns view state passes it here rather than
   seeding further down the document, because <body> is the one element above
   every reader (`grid/view-signals`)."
  [{:keys [theme signals]} title & body]
  (str
   (h/html
    (hu/raw-string "<!DOCTYPE html>")
    [:html (merge {:lang "en"} (theme/html-attrs (theme/normalize theme)))
     [:head
      [:meta {:charset "utf-8"}]
      [:meta {:name "viewport" :content "width=device-width, initial-scale=1"}]
      [:title title]
      ;; Favicon — raster first, SVG second: a browser that understands SVG
      ;; icons takes the later one, the rest keep the 32px fallback. Both are
      ;; the same fixed-palette tile, which is the ONE image the `theme`
      ;; setting does not reach: it renders in browser chrome, not in the page.
      [:link {:rel "icon" :type "image/png" :sizes "32x32"
              :href (assets/asset-href "/img/favicon-32.png")}]
      [:link {:rel "icon" :type "image/svg+xml"
              :href (assets/asset-href "/img/favicon.svg")}]
      [:link {:rel "stylesheet" :href pico-cdn}]
      [:link {:rel "stylesheet" :href (assets/asset-href "/css/tokens.css")}]
      [:link {:rel "stylesheet" :href (assets/asset-href "/css/app.css")}]
      [:script {:type "module" :src assets/datastar-cdn}]
      [:script {:src (assets/asset-href "/js/monocle.js") :defer true}]]
     ;; The dirty mirror the beforeunload guard reads (glue item 3, FR-008).
     ;; The SIGNAL name stays server-side and the glue reads only an attribute
     ;; (ui-conventions §2); it lives on <body>, which is never a morph target,
     ;; so an open editor's warning survives every fragment update. '1'/''
     ;; rather than a boolean because Datastar drops an attribute whose value
     ;; is empty, which is exactly the "not dirty" state.
     ;;
     ;; EVERY seed the page needs is HERE, because <body> is the one element
     ;; above every reader. Datastar CREATES a signal that an expression reads
     ;; before anything seeded it — empty — and `__ifmissing` then declines to
     ;; seed it, silently, for the rest of the page's life. So a seed placed
     ;; below a reader is not late, it is dead (monocle-102).
     ;;
     ;; $asof/$now are the nav's freshness pair, so the phrase never renders
     ;; from an absent signal; the server's clock is the browser's, because
     ;; Monocle binds loopback and the page is always served to the machine
     ;; that rendered it. `:signals` is the caller's own seed — the view state
     ;; on the pages that have one, read by the nav's cross-page link.
     [:body.monocle-shell
      {"data-attr:data-dirty" "(($dcount||0)>0)?'1':''"
       :data-signals__ifmissing
       (let [ms (System/currentTimeMillis)]
         (cheshire/generate-string
          (merge {"asof" ms "now" ms "copied" ""} signals)))}
      [:main
       ;; The document's only h1. Visually hidden by design: the nav brand is
       ;; the visual anchor and the pages carry no printed title — but a page
       ;; with no h1 starts its heading outline at the panel's h3, which is
       ;; what a screen reader navigates by.
       [:h1.visually-hidden title]
       body]
      ;; The copy line (views/copy-id-js). Here rather than in the list page's
      ;; shell because the standalone issue page copies too, and here rather
      ;; than in #notice because nothing was written — see vs/copy-id-js. role
      ;; status announces it without taking focus off whatever was clicked;
      ;; empty is the resting state and `.copy-notice:empty` hides it, so no
      ;; signal has to exist before the first frame.
      [:span#copied.copy-notice
       {:role "status" :aria-live "polite" "data-text" "$copied"}]]])))

(defn render-html
  "Ring response wrapping `body` in the page shell. `opts` goes to `page-shell`."
  [opts title & body]
  {:status  200
   :headers {"Content-Type" "text/html; charset=utf-8"}
   :body    (apply page-shell opts title body)})

;; ---------------------------------------------------------------------------
;; The notice region — the #notice morph target (shell-level)
;; ---------------------------------------------------------------------------

(def notice-id "notice")

(defn notice
  "The ONE function that stamps #notice (ui-conventions §3), including its
   empty state. `n` is {:kind :ok|:warn :text \"…\"} or nil.

   It lives in the page shell, OUTSIDE #issue-grid and #issue-panel, because
   the writes that most need to report themselves are the ones that destroy
   both other surfaces: a close dismisses the panel (FR-024) and refreshes the
   list (FR-025), so a notice rendered inside either would be wiped by the very
   write that produced it (FR-009a).

   At most one message. The empty element is still rendered — a morph target
   absent from the DOM cannot be patched — and `.notice:empty` hides it, so an
   ordinary navigation re-renders the shell and the message is simply gone. It
   never expires on a timer.

   `:text` is server-authored and goes through hiccup, so it renders as text
   and never as markup (FR-009)."
  [{:keys [kind text]}]
  [:div {:id    notice-id
         :class (cond-> "notice" kind (str " notice-" (name kind)))
         ;; announced to a screen reader without stealing focus: the message
         ;; often explains something that just DISAPPEARED
         :role  "status"
         :aria-live "polite"}
   text])

;; ---------------------------------------------------------------------------
;; View params — the query-string surface shared by / and /grid
;; ---------------------------------------------------------------------------

(def ^:private ws-cookie "monocle-ws")

(defn resolve-workspace
  "Resolve the workspace for a request against `selectable` (the list the
   selector also renders — never an arbitrary path, since it becomes bd's
   working directory).

   A ?ws param wins: the address pins the workspace, so a fetch from a
   back/forward-restored page stays in that page's workspace (docs/decisions.md
   2026-08-13). A ?ws naming something NOT selectable resolves to nothing —
   never silently to the session's workspace, which would serve one workspace's
   issues under another's name in the nav and the address. Otherwise the
   session cookie (FR-010), else the launch directory (FR-011), else nil.

   Returns {:ws w} or {:unknown-ws path}."
  [selectable registry-cfg params req]
  (if-let [named (:ws params)]
    (if-let [w (workspace/find-workspace selectable named)]
      {:ws w}
      {:unknown-ws named})
    {:ws (or (some->> (get-in req [:cookies ws-cookie :value])
                      (workspace/find-workspace selectable))
             (workspace/launch-workspace registry-cfg))}))

;; ---------------------------------------------------------------------------
;; The issue grid — the #issue-grid morph target (shared renderer)
;; ---------------------------------------------------------------------------


(defn- collapsed-list
  "The collapsed-subtree ids as a vector, in the order they were folded."
  [params]
  (if-let [s (not-empty (str (:collapsed params)))]
    (into [] (remove string/blank?) (string/split s #","))
    []))

(defn- tree-toggle
  "The +/− control immediately left of the id, rendered ONLY for a row that has
   children in the CURRENT view (a parent whose children were filtered away has
   no subtree to fold). A row without children renders NO slot: a reserved blank
   in front of every leaf indents the whole list for the sake of the few rows
   that are parents, which reads as noise rather than as structure.

   The click carries the SERVER-COMPUTED collapsed list this toggle produces —
   the client only moves a value the server named into $gcollapsed and refetches
   (ui-conventions §1); nothing about the tree is worked out in the browser. The
   row itself opens the panel on click, hence stopPropagation."
  [params row]
  (when (seq (:children row))
    (let [id   (:id row)
          cur  (collapsed-list params)
          on?  (boolean (some #{id} cur))
          next (string/join "," (if on? (remove #{id} cur) (conj cur id)))]
      [:button.tree-toggle
       {:type          "button"
        :aria-expanded (str (not on?))
        :title         (if on? "Show children" "Hide children")
        "data-on:click"
        (str "evt.stopPropagation();"
             (grid/fetch-js "/"
                            (str "$gcollapsed=" (cheshire/generate-string next) ";")
                            vs/extra-filters))}
       (if on? "+" "−")])))

(defn- issue-columns
  "Column spec for the issue list: id (carries the tree indent and the
   collapse toggle), status, priority, title — type icon + link + label pills
   inline — and the stacked status-aware date. Type/assignee/labels lost their
   columns to give title the width (they remain filters, and type shows as the
   icon). The title is a REAL link to the full-page address (FR-038); the Title
   header's hover is the icon legend."
  [now ws params pinned]
  [{:key :id       :header "Id / Status" :sort-key "id" :td-class "cell-id"
    ;; a combined column sorts by EITHER field — one link each in the header
    :sort-links [["id" "Id"] ["status" "Status"]]
    :render (fn [row]
              (list [:span.id-line (tree-toggle params row) (:id row)]
                    [:span.status-line (:status row)]))}
   {:key :priority :header "Pri"      :sort-key "priority" :render #(some->> (:priority %) (str "P"))}
   {:key :title    :header "Title"    :sort-key "title"    :td-class "cell-title"
    :th-attrs {:class "th-title" :title vs/title-legend}
    :sort-links [["title" "Title"] ["type" "Type"]]
    ;; The title is the ONE field editable from a row (FR-010): the list stays
    ;; a viewer otherwise, so a row click still means "show me this". The
    ;; pencil is REVEALED here (hover or focus, FR-010a) because the list is
    ;; deliberately dense, and it is offered only when the workspace is
    ;; readable (FR-007).
    :render (fn [row]
              (list (vs/type-icon (:type row))
                    (editors/read-field
                     {:field :title :id (:id row) :ws (:path ws) :surface :list
                      :editable? (boolean (:reachable? ws)) :reveal? true}
                     [:a.row-link {:href (panel/issue-href ws (:id row))} (:title row)])
                    (grid/label-pills pinned (:labels row))))}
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
   "data-on:click" (vs/open-issue-js (:id row))})

(def ^:private grid-id "issue-grid")

(defn- issue-grid-shell
  "The #issue-grid morph target for the states with no table (no workspace, an
   unreachable one, a bd failure). Same stamp as the real grid — it IS the
   grid's stamp (grid/grid-shell) — so morphs still land."
  [query & body]
  (apply grid/grid-shell grid-id query body))

(defn bd-error
  "The FR-005 error state: what failed and its stderr, inside the morph target.
   Never an empty table. The grid and the panel show the SAME block for the
   same failure — one condition must not get two diagnoses on one screen."
  [ws res]
  [:div.bd-error
   [:p [:strong "bd failed"] " for " [:code (:path ws)]]
   [:p.muted [:code (string/join " " (:cmd res))]]
   [:pre (or (not-empty (:stderr res))
             (when (= :timeout (:kind res))
               (str "Timed out after " (:timeout-ms res) "ms — process killed."))
             (str "failure: " (:kind res)))]])

(defn unreachable-error
  "FR-012: the workspace is gone or is no longer a Beads workspace. Re-derived
   on every read, never cached.

   Public because the activity feed shows the same condition, and
   ui-conventions §3 says sibling surfaces render the SAME block for it — one
   condition must not get two wordings on one machine."
  [ws]
  [:div.bd-error
   [:p [:strong "Workspace unreachable"] ": " [:code (:path ws)]]
   [:p "The directory is missing or contains no " [:code ".beads/"]
    " — pick another workspace above."]])

(defn unknown-ws-error
  "The address names a workspace that is not selectable. Said plainly instead
   of quietly serving a different workspace's issues under this name. Public
   for the same reason as `unreachable-error`."
  [path]
  [:div.bd-error
   [:p [:strong "Unknown workspace"] ": " [:code path]]
   [:p "This address names a workspace that is not registered here. Pick one "
    "above, or add it with the selector's " [:strong "＋ Add workspace…"] " option."]])

(defn issue-grid
  "Render the #issue-grid morph target for one resolved workspace + params:
   fetch the workspace's FULL set (the tree requires it — FR-024a), assemble,
   filter, sort, page, render. bd failures render an error state inside the
   target (FR-005), never an empty table. `wsr` is the resolution map from
   `resolve-workspace` ({:ws w} or {:unknown-ws path})."
  [{:keys [page-size] bd :beads/client store :ui/state-store}
   {:keys [ws unknown-ws pinned]} params]
  (let [query (grid/query-string params vs/extra-filters)]
    (cond
      unknown-ws
      (issue-grid-shell query (unknown-ws-error unknown-ws))

      (not ws)
      (issue-grid-shell query [:p.muted "Choose a workspace using the selector above."])

      ;; FR-012: unreachable — re-derived on every read, never cached. The nav
      ;; sits outside this target, so other workspaces remain selectable.
      (not (:reachable? ws))
      (issue-grid-shell query (unreachable-error ws))

      :else
      (let [res (client/list-issues bd (:path ws))]
        (if-not (:ok? res)
          (issue-grid-shell query (bd-error ws res))
          (let [now        (jt/instant)
                parsed     (issue/parse-list (:out res))
                ;; an id in the search box is a JUMP: that issue replaces the
                ;; whole predicate, so it stays reachable under filters that
                ;; would otherwise hide it (a closed issue, most often — which
                ;; is exactly when someone types an id)
                jump       (query/id-jump (:q params) parsed)
                roots      (-> parsed
                               tree/assemble
                               (query/filter-tree (if jump
                                                    (query/id-jump-pred (:id jump))
                                                    ;; the full set, because
                                                    ;; `ready` is a join
                                                    ;; against every blocker's
                                                    ;; status, not a property
                                                    ;; of one issue
                                                    (query/filter-pred params parsed)))
                               (query/sort-tree (:sort params) (:dir params)))
                sole       (query/sole-match roots)
                page-roots (query/paginate roots (:page params) page-size)
                ;; collapsed subtrees are OMITTED, not hidden: the rows the
                ;; document holds are the rows on screen, so the count, the
                ;; keyboard walk, and the markup cannot disagree
                rows       (tree/flatten-tree page-roots (set (collapsed-list params)))
                statuses   (or (client/statuses bd store (:path ws)) vs/builtin-statuses)
                base       "/"]
            (grid/render-grid
             {:grid-id     grid-id
              :columns     (issue-columns now ws params pinned)
              :rows        rows
              :params      params
              :query       (or query "?page=1")
              :sort-header (fn [{:keys [sort-key header th-attrs sort-links]} p]
                             (if sort-links
                               (into [:th (or th-attrs {})]
                                     (interpose [:span.sort-sep " / "]
                                                (map (fn [[sk label]]
                                                       (grid/sort-link base p sk label vs/extra-filters))
                                                     sort-links)))
                               (grid/sort-header base p sort-key header vs/extra-filters th-attrs)))
              :toolbar     (vs/toolbar base params parsed
                                    {:statuses    statuses
                                     :match-count (query/count-matches roots)
                                     :pinned      pinned
                                     :jump        jump})
              ;; the whole view narrowed to one issue → open it, unless it is
              ;; already the open one
              :effects     (when (and sole (not= (:id sole) (:issue params)))
                             (vs/auto-open-single (:id sole)))
              :pagination  (grid/pagination base params (count roots)
                                            {:unit      "top-level issue"
                                             :page-size page-size
                                             :filters   vs/extra-filters})
              :row-attrs   issue-row-attrs
              :empty-state (vs/empty-state base params)})))))))

;; ---------------------------------------------------------------------------
;; The split's drag handle
;; ---------------------------------------------------------------------------


(defn- panel-state
  "A workspace-level state in the panel: the shared error block under a header
   that still dismisses. The block is the one the grid shows for the same
   condition — the panel must not diagnose it differently."
  [query dismiss body]
  (panel/panel-shell {:query query}
                     (panel/panel-header nil dismiss)
                     body))

(defn issue-panel
  "Render the #issue-panel morph target: empty when no issue is open, the full
   detail otherwise — re-read from bd on EVERY request (FR-036). Workspace
   states (unknown, unreachable) are rendered HERE too: the panel runs bd in
   the same directory the grid does, so it must refuse under the same
   conditions. `standalone?` drops the panel chrome (dismiss, open-full-page)
   for the /issue/:id page. `wsr` is the map from `resolve-workspace`.
   Returns {:element hiccup :found? bool}."
  [{bd :beads/client} {:keys [ws unknown-ws pinned hidden]} params
   & {:keys [standalone?]}]
  (let [query   (or (grid/query-string params vs/extra-filters) "?page=1")
        id      (:issue params)
        open    (when-not standalone? vs/open-issue-js)
        dismiss (when-not standalone? vs/dismiss-js)]
    (cond
      ;; nothing open: the placeholder, whatever the workspace state — the grid
      ;; beside it already names the problem
      (nil? id)
      {:element (panel/empty-panel query) :found? true}

      unknown-ws
      {:element (panel-state query dismiss (unknown-ws-error unknown-ws))
       :found?  false}

      (nil? ws)
      {:element (panel/empty-panel query) :found? true}

      ;; FR-012, the same guard the grid applies: without it bd spawns inside a
      ;; missing directory and the panel shows a raw spawn error beside the
      ;; grid's friendly one
      (not (:reachable? ws))
      {:element (panel-state query dismiss (unreachable-error ws))
       :found?  false}

      :else
      (let [res (client/show-issue bd (:path ws) id)]
        (cond
          (:ok? res)
          (if-let [parsed (issue/parse-show (:out res))]
            ;; comments ride along in the show payload — opening a panel costs
            ;; ONE bd fork, not two
            {:element (panel/render {:ws ws :issue parsed
                                     :comments (:comments parsed)
                                     :query query :open-js open
                                     :dismiss-js dismiss
                                     :copy-js vs/copy-id-js
                                     :pinned pinned
                                     :hidden hidden
                                     ;; the read succeeded, so editing is safe
                                     ;; to offer (FR-007)
                                     :editable? true})
             :found?  true}
            {:element (panel/not-found ws id query dismiss) :found? false})

          ;; an unknown id is a not-found state, not an error state (FR-035) —
          ;; classified by the client, which owns bd's output format
          (= :not-found (:kind res))
          {:element (panel/not-found ws id query dismiss) :found? false}

          :else
          {:element (panel-state query dismiss (bd-error ws res))
           :found?  false})))))

;; ---------------------------------------------------------------------------
;; Handlers
;; ---------------------------------------------------------------------------

(defn resolve-request
  "params, the selectable workspace list, and the resolved workspace for a
   request. The RESOLVED workspace is stamped back into :ws, so the canonical
   query string and the gws signal seed always carry it — every history entry
   pins its workspace, and a fetch issued from a back/forward-restored page
   stays in that page's workspace instead of silently following the session
   cookie (docs/decisions.md 2026-08-13). An unresolvable ?ws is left in the
   params as submitted: the address keeps saying what was asked for.

   `:pinned`, `:theme` and `:hidden` ride along because they come out of the
   SAME parse of the same file — the user's config file holds all of them — so
   carrying them costs no extra read, and an edit takes effect on the next
   request like the workspace list does. `:theme` stays RAW: its one consumer
   is `page-shell`, so that is where the single normalize gate belongs."
  [ctx req]
  (let [params     (vs/view-params req)
        reg-cfg    (:workspace/registry ctx)
        registry   (workspace/read-config reg-cfg)
        selectable (workspace/selectable reg-cfg registry)
        {:keys [ws unknown-ws]} (resolve-workspace selectable reg-cfg params req)]
    {:params     (cond-> params ws (assoc :ws (:path ws)))
     :registry   registry
     :selectable selectable
     :pinned     (labels/normalize (:pinned-labels registry))
     :theme      (:theme registry)
     :hidden     (panel/normalize-hidden (:hidden-fields registry))
     :ws         ws
     :unknown-ws unknown-ws}))

(defn create-form
  "The new-issue form, rendered in the SHELL (outside both morph targets): a
   successful create refreshes the list and opens the panel, so a form inside
   either would be destroyed by its own success.

   Nothing is rendered when the workspace cannot be written to (FR-007). The
   type vocabulary comes from the tracker, like every other chooser — it is
   cached per workspace, so it costs a page render nothing.

   The OPEN-set suggestions (assignees, labels) are deliberately absent: this
   runs on every page render, and FR-016b pays a workspace-wide read on an
   explicit user action instead. `writes/create-fragment` fills them in when
   the form is opened, and the configured pinned labels are offered meanwhile
   (FR-016c)."
  [ctx {:keys [ws pinned]}]
  (when (:reachable? ws)
    (editors/create-form
     {:types      (client/types (:beads/client ctx) (:ui/state-store ctx) (:path ws))
      :priorities client/priorities
      :pinned     pinned
      :defaults   {:type "task" :priority "2"}})))

(defn list-page
  "GET / — the full list page: nav + shell owning the view-state signals, with
   the split master-detail layout (ui-conventions.md §9): #issue-grid and
   #issue-panel as sibling morph targets, each embedded by the same function
   its fragment endpoint returns. `nav-opts` threads add-workspace feedback
   back into the nav form."
  [ctx req & [nav-opts]]
  (let [{:keys [params registry selectable ws] :as resolved} (resolve-request ctx req)
        ;; A deep link renders both targets, and each shells out to bd. They
        ;; share nothing, so the panel's call overlaps the grid's instead of
        ;; queueing behind it; with no issue open the panel does no I/O at all.
        panel (future (issue-panel ctx resolved params))]
    (render-html (assoc (select-keys resolved [:theme])
                        :signals (merge (grid/view-signals params vs/extra-filters)
                                        vs/split-signals))
                 "Monocle"
                 (nav/top-nav selectable ws
                              (merge {:error      (:error registry)
                                      :bd-version (client/version-info
                                                   (:beads/client ctx))
                                      :page       :issues
                                      ;; the Graph link carries this view
                                      :link-query    (grid/query-string
                                                      params vs/extra-filters)
                                      :link-query-js (grid/signal-query-js
                                                      vs/extra-filters)}
                                     nav-opts))
                 ;; between the nav and the split: full width, outside both
                 ;; morph targets, empty until a write patches it
                 (notice nil)
                 ;; the new-issue form lives in the shell too — a create
                 ;; refreshes the list AND opens the panel, so a form inside
                 ;; either would be destroyed by its own success
                 (create-form ctx resolved)
                 (grid/view-shell
                  {:grid-url       (grid/grid-url "/")
                   :filters        vs/extra-filters
                   ;; back/forward must restore the panel too (FR-033)
                   :popstate-extra "@get('/panel'+(location.search||''))"
                   ;; …and it discards open editors, so it warns first
                   ;; (FR-008). Declining leaves the view as it is; the address
                   ;; has already moved, which Forward puts back.
                   :popstate-guard (editors/guarded-js "")}
                  ;; Busy indicator (FR-005b): $fetching is set by data-indicator
                  ;; on every fetching control; CSS delays visibility ~300ms so
                  ;; fast responses never flash. Lives OUTSIDE the morph targets.
                  [:span#busy.busy-indicator
                   {"data-class:loading" "$fetching"} "loading…"]
                  ;; The split owns the panel width: it is OUTSIDE both morph
                  ;; targets, so a drag survives every fragment update, and the
                  ;; custom property it writes cascades into .issue-panel.
                  [:div.issue-split
                   {"data-style" "{'--mc-panel-w': $panelw ? $panelw+'px' : ''}"
                    "data-attr:data-resizing" "$pdrag?'1':''"}
                   (issue-grid ctx resolved params)
                   (vs/panel-resizer)
                   (:element @panel)]))))

(defn grid-fragment
  "GET /grid — the #issue-grid fragment ONLY. No data-signals here: the
   view-state signals live on the shell, outside the morph target."
  [ctx req]
  (let [{:keys [params] :as resolved} (resolve-request ctx req)]
    (datastar/html-fragment (issue-grid ctx resolved params))))

(defn panel-fragment
  "GET /panel — the #issue-panel fragment ONLY (FR-028): a row activation
   fetches this and morphs the panel, never the list."
  [ctx req]
  (let [{:keys [params] :as resolved} (resolve-request ctx req)]
    (datastar/html-fragment (:element (issue-panel ctx resolved params)))))

(defn issue-page
  "GET /issue/:id — the standalone full page for one issue (FR-032), target of
   every row's real link (FR-038). 404 with the same not-found body when the
   id is absent from the active workspace."
  [ctx req]
  (let [{:keys [params registry selectable ws] :as resolved} (resolve-request ctx req)
        id     (get-in req [:path-params :id])
        params (assoc params :issue id)
        {:keys [element found?]} (issue-panel ctx resolved params :standalone? true)]
    (-> (render-html (select-keys resolved [:theme]) (or id "Monocle")
                     (nav/top-nav selectable ws
                                  {:error      (:error registry)
                                   :bd-version (client/version-info
                                                (:beads/client ctx))
                                   :page       :issues})
                     (notice nil)
                     (create-form ctx resolved)
                     [:div.issue-standalone element])
        (assoc :status (if found? 200 404)))))

(defn select-workspace
  "POST /workspace/select — set the session's active workspace (FR-009/010)
   and redirect to a bare `/`: a fresh page with NO query params, so a filter
   active in the previous workspace is cleared rather than silently applied to
   the new one (US4 scenario 4). Only a SELECTABLE workspace is accepted — the
   value becomes bd's working directory — and that is the same list the
   selector renders, so every option it offers can actually be chosen
   (including an unregistered launch directory, FR-011)."
  [ctx req]
  (let [path     (get-in req [:form-params "ws"])
        reg-cfg  (:workspace/registry ctx)
        registry (workspace/read-config reg-cfg)]
    (if (workspace/find-workspace (workspace/selectable reg-cfg registry) path)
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
