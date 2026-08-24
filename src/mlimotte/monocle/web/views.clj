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
            [mlimotte.monocle.web.editors :as editors]
            [mlimotte.monocle.web.grid :as grid]
            [mlimotte.monocle.web.issue-panel :as panel]
            [mlimotte.monocle.web.labels :as labels]
            [mlimotte.monocle.web.nav :as nav]
            [mlimotte.monocle.web.theme :as theme]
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
   the only spelling either of them reads as \"follow the OS\"."
  [{:keys [theme]} title & body]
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
     ;; $asof/$now are the nav's freshness pair, seeded HERE — before the nav
     ;; that reads them — so the phrase never renders from an absent signal.
     ;; The server's clock is the browser's: Monocle binds loopback, so the
     ;; page is always served to the machine that rendered it.
     [:body.monocle-shell
      {"data-attr:data-dirty" "(($dcount||0)>0)?'1':''"
       :data-signals__ifmissing
       (let [ms (System/currentTimeMillis)]
         (cheshire/generate-string {"asof" ms "now" ms "copied" ""}))}
      [:main
       ;; The document's only h1. Visually hidden by design: the nav brand is
       ;; the visual anchor and the pages carry no printed title — but a page
       ;; with no h1 starts its heading outline at the panel's h3, which is
       ;; what a screen reader navigates by.
       [:h1.visually-hidden title]
       body]
      ;; The copy line (views/copy-id-js). Here rather than in the list page's
      ;; shell because the standalone issue page copies too, and here rather
      ;; than in #notice because nothing was written — see copy-id-js. role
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

(def filter-params
  "Every user-visible filter: its query param, its ONE signal (Principle IV —
   the signal set never grows with the data), and the prefix the active-filter
   line shows it under. THE source for the toolbar's signals, the clear action
   (FR-023), and that line: a filter added here reaches all three, and none of
   them can drift out of step with another."
  [{:param :q        :signal "gq"        :label "title/id~"}
   {:param :status   :signal "gstatus"   :label "status="}
   ;; A FLAG, not a value: it is on or absent, so the active-filter line prints
   ;; the label alone rather than `ready work1`.
   {:param :ready    :signal "gready"    :label "ready work" :flag? true}
   {:param :type     :signal "gtype"     :label "type="}
   {:param :priority :signal "gpriority" :label "priority="}
   {:param :assignee :signal "gassignee" :label "assignee="}
   {:param :label    :signal "glabel"    :label "label(all)="}])

(def ^:private signal-of
  (into {} (map (juxt :param :signal)) filter-params))

(def ^:private filter-param-names
  "The query-string name of every filter in `filter-params` — what a request
   has to MENTION for its filters to be taken literally."
  (into #{} (map (comp name :param)) filter-params))

(defn- states-filters?
  "Does this request say anything at all about the filters? Key PRESENCE, not
   value: every grid fetch spells an off filter as an empty value (`ready=`),
   and that is a statement — the user turned it off."
  [qp]
  (boolean (some filter-param-names (keys qp))))

(def extra-filters
  "What the grid engine threads through every fetch beyond its OWN q/status/
   sort/dir/page: each remaining filter, plus the open issue, the workspace
   pin, and the collapsed-subtree list. Those three ride the same query string
   but are NOT filters — clearing filters must not close the issue, unpin the
   workspace, or expand everything the user folded away."
  (-> (into [] (comp (remove (comp #{:q :status} :param))
                     (map #(select-keys % [:param :signal])))
            filter-params)
      (conj {:param :issue     :signal "gissue"}
            {:param :ws        :signal "gws"}
            {:param :collapsed :signal "gcollapsed"})))

(defn view-params
  "Parse the shared view params (contracts/http-routes.md) from a request.
   Blank values are dropped; :page defaults to 1.

   Every value is TRIMMED here, at the edge, so nothing downstream has to
   wonder. Surrounding space is never meant: it arrives from a paste into the
   search box or from a hand-edited address, and untrimmed it makes a filter
   silently match nothing, an id fail to be recognised as one, and the
   canonical query string carry `%20` for the rest of the session."
  [req]
  (let [qp (:query-params req)
        p  (fn [k] (let [v (some-> (get qp k) string/trim)]
                     (when-not (string/blank? v) v)))]
    {:q        (p "q")
     :status   (p "status")
     ;; A flag, canonicalised on the way in: any non-blank value means on, and
     ;; what rides in the address from here is always `ready=1`.
     ;;
     ;; It is also the DEFAULT (2026-08-24): a request that names no filter at
     ;; all — a bare `/`, which is how the app opens — asks for ready work,
     ;; because that is the question a tracker is opened to answer. A request
     ;; that names any filter is taken at its word, and every fetch the toolbar
     ;; issues names them all, so unticking `ready` turns it off and it stays
     ;; off for as long as the address says so.
     :ready    (when (or (p "ready") (not (states-filters? qp))) "1")
     :type     (p "type")
     :priority (p "priority")
     :assignee (p "assignee")
     :label    (p "label")
     :sort     (p "sort")
     :dir      (p "dir")
     :page     (max 1 (or (some-> (p "page") parse-long) 1))
     :issue    (p "issue")
     :ws       (p "ws")
     :collapsed (p "collapsed")}))

(def ^:private view-signal-of
  "Every view-state param and the signal the shell seeds it into. Derived from
   `filter-params` and `extra-filters` so a filter added there reaches this
   too — the whole point of those tables."
  (merge (into {} (map (juxt :param :signal)) filter-params)
         {:sort "gsort" :dir "gdir" :page "gpage" :issue "gissue" :ws "gws"
          :collapsed "gcollapsed"}))

(defn signal-params
  "View params taken from the SIGNALS rather than the query string.

   A write's URL names its target (`?id=…&field=…`), not the view — but a
   close has to refresh the list under the filters, sort, and page that were in
   effect before it (FR-025), and a create has to decide whether the new issue
   is visible under them (FR-035). Datastar sends every signal with every
   request, so the view state is already in hand; asking the URL for it would
   mean threading the whole canonical query string through every write
   expression, and getting it silently wrong the first time one was forgotten."
  [signals]
  (let [v #(let [x (get signals %)] (when-not (string/blank? (str x)) (str x)))]
    (reduce-kv (fn [acc param sig]
                 (if-let [val (v sig)] (assoc acc param val) acc))
               {:page (max 1 (or (some-> (v "gpage") parse-long) 1))}
               (dissoc view-signal-of :page))))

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

(def ^:private copy-notice-ms
  "How long the \"Copied …\" line stays up. Long enough to read one short
   line, short enough to be gone before it is in the way."
  1600)

(defn copy-id-js
  "Datastar click expression copying `id` to the clipboard and saying so in the
   shell's #copied line.

   Rung (d) throughout: the id is a server-computed literal (Principle VI), and
   the only state is a momentary message signal — nothing is derived in the
   browser and nothing is written to the tracker.

   That last point is why the message does NOT go to #notice. #notice holds the
   outcome of a WRITE until the next round-trip replaces or clears it, and never
   expires on a timer (ui-conventions §10) — a copy has no round-trip to be
   replaced by, so a timer is the only thing that can clear it, and the
   distinction is worth keeping in the markup as well as in the prose.

   `writeText` needs a secure context, which localhost is. Its rejection path is
   handled rather than dropped: a silent no-op is indistinguishable from a
   successful copy, and the user finds out by pasting the wrong thing."
  [id]
  (str "navigator.clipboard.writeText(" (cheshire/generate-string id) ")"
       ".then(()=>{$copied=" (cheshire/generate-string (str "Copied " id)) "},"
       "()=>{$copied=" (cheshire/generate-string (str "Could not copy " id)) "})"
       ".then(()=>{setTimeout(()=>{$copied=''}," copy-notice-ms ")})"))

(defn- open-issue-js
  "Datastar click expression opening `id` in the detail panel: set the single
   $gissue signal, fetch ONLY the panel (D2 — the list is not re-rendered).
   The id enters the JS context via cheshire (Principle VI). Modified clicks
   fall through to the row's real link (FR-038). el.focus() moves focus onto
   the row itself, so a click on the title LINK marks the row the same way a
   click on any other cell does (the link would otherwise keep focus).

   ALT (Option on a Mac) is the exception among the modifiers: it copies the
   id instead of opening anything. It is the one modifier a browser gives no
   meaning to on a click, which is why it is the one free to take a new one."
  [id]
  (str "if(evt.altKey){evt.preventDefault();" (copy-id-js id) "}"
       "else if(!(evt.ctrlKey||evt.metaKey||evt.shiftKey)){evt.preventDefault();"
       ;; FR-008: opening another issue morphs the panel away, taking any open
       ;; editor's text with it — so warn first. The guard is declarative
       ;; (Principle IV.4: confirm() over a server-named signal is UI
       ;; bookkeeping); only the page-UNLOAD half needs real JS.
       (editors/guarded-js
        (str "el.focus();"
             "$gissue=" (cheshire/generate-string id) ";"
             "@get('/panel'+" (grid/signal-query-js extra-filters) ")"))
       "}"))

(def ^:private dismiss-js
  "Datastar expression dismissing the panel (FR-034): clear $gissue and
   refetch the (now empty) panel — a state change, not a CSS hide."
  (editors/guarded-js
   (str "$gissue='';@get('/panel'+" (grid/signal-query-js extra-filters) ")")))

(defn- auto-open-single
  "Narrowing the list to ONE issue opens it. The element is invisible; its whole
   job is a `data-init` that moves the id the SERVER picked into $gissue and
   fetches the panel — the same two statements a row click runs, and rung (d)
   for the same reason (§1: the browser never works the value out, it only
   moves one the server named).

   **It is a one-shot, and it consumes itself** — the last statement is
   `el.remove()`. That is not tidiness, it is what makes it fire a second time.
   `data-init` runs when Datastar first sees the element and when its expression
   CHANGES; a morph that re-delivers a byte-identical element preserves the node
   and runs nothing (§8). Opening the panel does not re-render the list, so the
   element would still be sitting there afterwards — and dismissing the panel
   and re-running the same search would deliver exactly that identical element
   and silently do nothing. Removing it makes the next delivery an insertion.

   The removal comes AFTER `@get`, not before: an `@get` issued from a detached
   element is a fetch nobody is left to own. Verified in the browser rather than
   reasoned about — the fetch completes and the panel lands.

   Guarded like every other panel switch (FR-008): re-filtering with an editor
   open would morph the panel away with the text still in it. Declining leaves
   the element in place, un-fired, which is the right reading of \"no\"."
  [id]
  [:div.auto-open
   {:hidden true
    "data-init" (editors/guarded-js
                 (str "$gissue=" (cheshire/generate-string id) ";"
                      "@get('/panel'+" (grid/signal-query-js extra-filters) ");"
                      "el.remove()"))}])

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
                            extra-filters))}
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
    :th-attrs {:class "th-title" :title title-legend}
    :sort-links [["title" "Title"] ["type" "Type"]]
    ;; The title is the ONE field editable from a row (FR-010): the list stays
    ;; a viewer otherwise, so a row click still means "show me this". The
    ;; pencil is REVEALED here (hover or focus, FR-010a) because the list is
    ;; deliberately dense, and it is offered only when the workspace is
    ;; readable (FR-007).
    :render (fn [row]
              (list (type-icon (:type row))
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
   "data-on:click" (open-issue-js (:id row))})

(def ^:private grid-id "issue-grid")

(defn- issue-grid-shell
  "The #issue-grid morph target for the states with no table (no workspace, an
   unreachable one, a bd failure). Same stamp as the real grid — it IS the
   grid's stamp (grid/grid-shell) — so morphs still land."
  [query & body]
  (apply grid/grid-shell grid-id query body))

(defn- bd-error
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

(defn- filters-active?
  "True when any user-visible filter narrows the set beyond the default."
  [params]
  (boolean (some params (map :param filter-params))))

(def ^:private clear-filters-js
  "One action clears every filter (FR-023): reset every filter signal — and
   only those, so the open issue and the workspace pin survive — then refetch
   from page 1."
  (grid/fetch-js "/"
                 (str (apply str (for [{:keys [signal]} filter-params]
                                   (str "$" signal "='';")))
                      "$gpage=1;")
                 extra-filters))

(defn- clear-filters-link []
  [:a.clear-filters {:href "/" "data-on:click" clear-filters-js} "clear filters"])

(defn- empty-state
  "FR-006: a distinguishable message, never a blank table. The default view
   hides closed issues; saying so keeps the exclusion visible (FR-003). The
   filtered-empty state explains itself and offers the clear (US4 sc. 3)."
  [params]
  (cond
    ;; "nothing matched" is the wrong sentence for ready: an empty result is a
    ;; real and common ANSWER (everything open is in progress or blocked), and
    ;; it should read as one rather than as a filter mistake to undo
    (and (:ready params) (not (filters-active? (dissoc params :ready))))
    [:span "No ready work in this workspace. "
     [:span.muted "Every open issue is in progress, deferred, or waiting on a "
      "blocker that is still open — untick "] [:code "ready"]
     [:span.muted " to see them."]]

    (filters-active? params)
    [:span "Filters are hiding every issue in this workspace — " (clear-filters-link) "."]

    :else
    [:span "No open issues in this workspace. "
     [:span.muted "Closed issues are hidden by the default status filter — "]
     (clear-filters-link) [:span.muted " restores that default; tick "
                           [:code "closed"] " above to include them."]]))

;; --- status: a SET, so a row of checkboxes rather than a chooser -----------

(def ^:private builtin-statuses
  "bd's own status vocabulary, used when `bd statuses` cannot be read so the
   filter row still offers the ordinary values. The workspace's answer wins
   whenever there is one — custom statuses are per-workspace (FR-014a)."
  ["open" "in_progress" "blocked" "deferred" "closed"])

(def ^:private no-status
  "The `status` value meaning \"nothing ticked\". It is not a status any issue
   can hold, so query/status-pred matches nothing — which is what an empty
   selection asks for. A BLANK status cannot serve here: blank means bd's
   default set (FR-024c), which is the opposite of empty."
  "__none__")

(defn- status-set
  "The statuses `status` selects, given the workspace's vocabulary. Blank is
   bd's default set — everything except closed — and \"all\" is everything."
  [status statuses]
  (cond
    (string/blank? status) (into #{} (remove #{"closed"}) statuses)
    (= "all" status)       (set statuses)
    :else                  (set (string/split status #","))))

(defn- status-value
  "Canonical `status` param for a selected set: the two named sets keep their
   short spellings so an ordinary view carries an ordinary address, and a
   partial selection is the comma list bd's --status already accepts."
  [selected statuses]
  (let [ordered (filterv selected statuses)]
    (cond
      (= ordered (vec statuses))                              "all"
      (= ordered (filterv (complement #{"closed"}) statuses)) ""
      (empty? ordered)                                        no-status
      :else (string/join "," ordered))))

(def ^:private ready-title
  "Ready work (bd ready): open, not a wisp, and waiting on no unclosed blocker.
Ready is open-only, so the status filter does not apply while it is on.")

(defn- ready-check
  "The `bd ready` filter, leading the status row and fenced off from it.

   It is NOT another status box, and the separation is the point: readiness is
   a join against every blocker's status, so it SUBSUMES the status set rather
   than joining it (query/ready-pred). Sitting it inside the row unfenced would
   read as a seventh status, which is the one thing it is not."
  [params]
  (let [signal (signal-of :ready)
        on?    (boolean (:ready params))]
    [:span.status-check.ready-check
     ;; id encodes identity AND state, like every box in this row (§8)
     [:input (cond-> {:type "checkbox" :id (str "st-ready-" (if on? 1 0))
                      "data-on:change"
                      ;; the value its own toggle produces, through cheshire
                      ;; like every other generated expression (§5) — the same
                      ;; shape as the status box beside it
                      (grid/fetch-js "/"
                                     (str "$" signal "="
                                          (cheshire/generate-string (if on? "" "1"))
                                          ";$gpage=1;")
                                     extra-filters)}
               on? (assoc :checked true))]
     [:label {:for (str "st-ready-" (if on? 1 0))} "ready"]]))

(defn- status-checks
  "The status filter as a slim row of checkboxes under the choosers, led by the
   `ready` flag. Status is the one filter that is a SET — bd's --status takes a
   list, and the default is a set (everything but closed) that no single option
   can name — so the control shows the whole vocabulary with the current set
   ticked.

   Each box carries the server-computed `status` value ITS OWN toggle produces
   (ui-conventions §1), and its id encodes identity AND state so a re-render
   REPLACES the node instead of morphing an attribute a user click already
   dirtied (§8).

   **`ready` disables the row.** Ready work is open-only, so a status tick
   under it could only ever subtract from a set that is already narrower — a
   click that silently does nothing, which is worse than a control that says it
   is not in play (FR-007: no affordance that cannot work). The ticks stay
   VISIBLE while disabled, so the set the user returns to when they untick
   `ready` is not a surprise."
  [params statuses]
  (let [signal   (signal-of :status)
        ready?   (boolean (:ready params))
        selected (status-set (:status params) statuses)]
    [:div.filter-status-row
     {:title (if ready? ready-title
                 "Status filter — bd's default is everything except closed")}
     ;; the no-JS GET fallback still submits the canonical values
     [:input {:type "hidden" :name "status" :data-bind signal
              :value (or (:status params) "")}]
     [:input {:type "hidden" :name "ready" :data-bind (signal-of :ready)
              :value (or (:ready params) "")}]
     (ready-check params)
     [:span.status-row-sep {:aria-hidden "true"} "·"]
     (into [:span (cond-> {:class "status-boxes"}
                    ready? (assoc :class "status-boxes status-boxes-off"
                                  :title ready-title))]
           (for [s statuses
                 :let [on?  (contains? selected s)
                       next (status-value ((if on? disj conj) selected s) statuses)
                       id   (str "st-" s "-" (if on? 1 0) (when ready? "-off"))]]
             [:span.status-check
              [:input (cond-> {:type "checkbox" :id id
                               "data-on:change"
                               (grid/fetch-js "/"
                                              (str "$" signal "=" (cheshire/generate-string next)
                                                   ";$gpage=1;")
                                              extra-filters)}
                        on?    (assoc :checked true)
                        ready? (assoc :disabled true))]
              [:label {:for id} s]]))]))

(defn- toolbar
  "Filter form (search, the choosers, and the status checkbox row — options
   derived from the workspace's own data) and, when filters are active, the
   visible active-filter line with the MATCH count (FR-002f — context rows
   don't count) and a one-action clear. Each select's empty option carries its
   dimension name, so the chooser row needs no captions and stays one line
   tall. The label chooser leads with the configured pinned labels (web/labels)
   — those are offered whether or not anything currently carries them, because
   a workflow label with nothing on it is a question worth being able to ask.

   `:jump` is the issue the search box NAMED (query/id-jump). When there is
   one, the active-filter line says the other filters are being ignored rather
   than listing them as if they still applied — a line that reads
   `status=open` beside a closed issue is worse than no line."
  [params all-issues {:keys [statuses match-count pinned jump]}]
  (let [opt     (fn [label-txt vs] (cons ["" label-txt] (map #(vector % %) vs)))
        selects [{:param :type :signal (signal-of :type)
                  :options (opt "Type" (sort (distinct (keep :type all-issues))))}
                 {:param :priority :signal (signal-of :priority)
                  :title "P0 is highest"
                  :options (cons ["" "Priority"]
                                 (map #(vector (str %) (str "P" % (when (zero? %) " (highest)")))
                                      (range 5)))}
                 {:param :assignee :signal (signal-of :assignee)
                  :options (opt "Assignee" (sort (distinct (keep :assignee all-issues))))}
                 {:param :label :signal (signal-of :label)
                  ;; FR-024c: bd --label is AND / must-have — said here and in
                  ;; the active-filters line ("label(all)=")
                  :title "must have the selected label (bd --label semantics)"
                  :options (cons ["" "Label"]
                                 (labels/chooser-options
                                  pinned (mapcat :labels all-issues)))}]]
    [:div.grid-toolbar
     (grid/filter-form "/" params {:placeholder "Filter title or id…"
                                   :filters extra-filters
                                   :selects selects
                                   :extra   (status-checks params statuses)})
     (cond
       jump
       [:p.active-filters
        [:span.muted "Jumped to "] [:code (:id jump)]
        [:span.muted " — the search box names an issue, so every other filter "
         "is ignored. "]
        (clear-filters-link)]

       (filters-active? params)
       [:p.active-filters
        [:span.muted "Active filters: "]
        (->> filter-params
             ;; a flag prints its label alone; ready additionally SWALLOWS the
             ;; status filter, so listing `status=…` beside it would name a
             ;; filter that is not being applied
             (remove #(and (:ready params) (= :status (:param %))))
             (keep (fn [{:keys [param label flag?]}]
                     (when-let [v (get params param)]
                       (if flag? label (str label v)))))
             (string/join ", "))
        (when (:ready params)
          [:span.muted " (open, unblocked — status filter off)"])
        (str " — " match-count (if (= 1 match-count) " match · " " matches · "))
        (clear-filters-link)])]))

(defn issue-grid
  "Render the #issue-grid morph target for one resolved workspace + params:
   fetch the workspace's FULL set (the tree requires it — FR-024a), assemble,
   filter, sort, page, render. bd failures render an error state inside the
   target (FR-005), never an empty table. `wsr` is the resolution map from
   `resolve-workspace` ({:ws w} or {:unknown-ws path})."
  [{:keys [page-size] bd :beads/client store :ui/state-store}
   {:keys [ws unknown-ws pinned]} params]
  (let [query (grid/query-string params extra-filters)]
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
                statuses   (or (client/statuses bd store (:path ws)) builtin-statuses)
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
                                                       (grid/sort-link base p sk label extra-filters))
                                                     sort-links)))
                               (grid/sort-header base p sort-key header extra-filters th-attrs)))
              :toolbar     (toolbar params parsed
                                    {:statuses    statuses
                                     :match-count (query/count-matches roots)
                                     :pinned      pinned
                                     :jump        jump})
              ;; the whole view narrowed to one issue → open it, unless it is
              ;; already the open one
              :effects     (when (and sole (not= (:id sole) (:issue params)))
                             (auto-open-single (:id sole)))
              :pagination  (grid/pagination base params (count roots)
                                            {:unit      "top-level issue"
                                             :page-size page-size
                                             :filters   extra-filters})
              :row-attrs   issue-row-attrs
              :empty-state (empty-state params)})))))))

;; ---------------------------------------------------------------------------
;; The split's drag handle
;; ---------------------------------------------------------------------------

(def ^:private resize-min-px
  "Neither side may be dragged narrower than this. A panel too thin to read is
   indistinguishable from a broken layout, and a list squeezed to nothing hides
   the thing the panel is about."
  240)

(def ^:private resize-step-px 16)

(defn- panel-resizer
  "The slim bar between the list and the panel. Rung (d) throughout: pointer
   capture keeps every event on this one element, two signals carry the drag,
   and `data-style` writes the width onto --mc-panel-w — the data-driven width
   §7 licenses an inline style for. No glue item, and nothing about it is
   application state.

   The width is a device fact the server cannot know (§2), so it also survives
   in localStorage; Datastar 1.0.2 ships no data-persist, and a preference that
   evaporates on reload is one the user simply stops setting."
  []
  (let [clamp (fn [expr] (str "Math.round(Math.min(Math.max(" expr "," resize-min-px "),"
                              "r.width-" resize-min-px "))"))]
    [:div.panel-resizer
     {:role "separator" :aria-orientation "vertical" :tabindex 0
      :aria-label "Resize the detail panel"
      :title "Drag (or arrow keys) to resize the panel"
      "data-init" "$panelw=+(localStorage.getItem('mc-panelw')||0)||0"
      "data-on:pointerdown" "$pdrag=1;el.setPointerCapture(evt.pointerId)"
      "data-on:pointermove"
      (str "if($pdrag){let r=el.parentElement.getBoundingClientRect();"
           "$panelw=" (clamp "r.right-evt.clientX") "}")
      "data-on:pointerup" "el.releasePointerCapture(evt.pointerId)"
      ;; the ONLY place the drag ends: releasePointerCapture fires it, and so
      ;; does a pointer lost to a window switch — a $pdrag left set would make
      ;; the bar resize on plain hover
      "data-on:lostpointercapture"
      "$pdrag=0;localStorage.setItem('mc-panelw',$panelw)"
      ;; a drag handle reachable only by pointer is not a control
      "data-on:keydown"
      (str "if(evt.key==='ArrowLeft'||evt.key==='ArrowRight'){evt.preventDefault();"
           "let r=el.parentElement.getBoundingClientRect(),"
           "w=$panelw||el.nextElementSibling.getBoundingClientRect().width;"
           "$panelw=" (clamp (str "w+(evt.key==='ArrowLeft'?" resize-step-px ":-" resize-step-px ")"))
           ";localStorage.setItem('mc-panelw',$panelw)}")}]))

;; ---------------------------------------------------------------------------
;; The issue panel — the #issue-panel morph target (shared renderer)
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
  (let [query   (or (grid/query-string params extra-filters) "?page=1")
        id      (:issue params)
        open    (when-not standalone? open-issue-js)
        dismiss (when-not standalone? dismiss-js)]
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
                                     :copy-js copy-id-js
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
  (let [params     (view-params req)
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
    (render-html (select-keys resolved [:theme]) "Monocle"
                 (nav/top-nav selectable ws
                              (merge {:error      (:error registry)
                                      :bd-version (client/version-info
                                                   (:beads/client ctx))
                                      :page       :issues}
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
                   :params         params
                   :filters        extra-filters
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
                   {:data-signals__ifmissing
                    (cheshire/generate-string {"panelw" 0 "pdrag" 0})
                    "data-style" "{'--mc-panel-w': $panelw ? $panelw+'px' : ''}"
                    "data-attr:data-resizing" "$pdrag?'1':''"}
                   (issue-grid ctx resolved params)
                   (panel-resizer)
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
