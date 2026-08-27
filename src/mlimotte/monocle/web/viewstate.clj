(ns mlimotte.monocle.web.viewstate
  "The query-string and signal contract the list and the graph share: which
   filters exist, the toolbar that edits them, and the Datastar expressions
   that open and dismiss the detail panel against them.

   **Every function that used to hardcode `\"/\"` takes a `base` url**, because
   the same toolbar drives `/` and `/graph` and each must fetch its own
   fragment. `open-issue-js` and `dismiss-js` are the exception and take none:
   `/panel` is one endpoint serving both pages, which is the whole point of
   there being one panel.

   One namespace rather than two: `clear-filters-js` and `open-issue-js` are
   both `grid/signal-query-js extra-filters` expressions, so splitting them
   would put `extra-filters` in one file and half its consumers in another, and
   the next filter added would drift."
  (:require [cheshire.core :as cheshire]
            [clojure.string :as string]
            [mlimotte.monocle.beads.query :as query]
            [mlimotte.monocle.web.editors :as editors]
            [mlimotte.monocle.web.grid :as grid]
            [mlimotte.monocle.web.labels :as labels]))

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

(def split-signals
  "The panel-width pair the resizer writes. Seeded by the page shell with the
   view state, not on `.issue-split` itself: `data-attr:data-resizing` reads
   `$pdrag`, hiccup sorts `data-attr:` above `data-signals`, and a signal read
   before its seed is created empty — which makes the seed a no-op
   (monocle-102). The split still OWNS the width; it is only the seed that has
   to sit above every reader."
  {"panelw" 0 "pdrag" 0})

(defn open-issue-js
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

(def dismiss-js
  "Datastar expression dismissing the panel (FR-034): clear $gissue and
   refetch the (now empty) panel — a state change, not a CSS hide."
  (editors/guarded-js
   (str "$gissue='';@get('/panel'+" (grid/signal-query-js extra-filters) ")")))

(defn auto-open-single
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

(def title-legend
  (str "Type icons: "
       (string/join " · " (map (fn [[t i]] (str i " " t)) type-icons))
       " · • other"))

(defn type-icon
  "The row's type as a leading glyph; the type name rides on hover."
  [type]
  [:span.type-icon {:title (or type "unknown")}
   (get type-icon-map type "•")])

(defn filters-active?
  "True when any user-visible filter narrows the set beyond the default."
  [params]
  (boolean (some params (map :param filter-params))))

(defn clear-filters-js
  "One action clears every filter (FR-023): reset every filter signal — and
   only those, so the open issue and the workspace pin survive — then refetch
   `base`'s fragment from page 1. A `def` before the graph existed; now the
   page it refetches is an argument."
  [base]
  (grid/fetch-js base
                 (str (apply str (for [{:keys [signal]} filter-params]
                                   (str "$" signal "='';")))
                      "$gpage=1;")
                 extra-filters))

(defn clear-filters-link
  "The no-JS href and the in-page action both point at the page they are on."
  [base]
  [:a.clear-filters {:href base "data-on:click" (clear-filters-js base)} "clear filters"])

(defn empty-state
  "FR-006: a distinguishable message, never a blank table. The default view
   hides closed issues; saying so keeps the exclusion visible (FR-003). The
   filtered-empty state explains itself and offers the clear (US4 sc. 3)."
  [base params]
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
    [:span "Filters are hiding every issue in this workspace — " (clear-filters-link base) "."]

    :else
    [:span "No open issues in this workspace. "
     [:span.muted "Closed issues are hidden by the default status filter — "]
     (clear-filters-link base) [:span.muted " restores that default; tick "
                           [:code "closed"] " above to include them."]]))

;; --- status: a SET, so a row of checkboxes rather than a chooser -----------

(def builtin-statuses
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
  [base params]
  (let [signal (signal-of :ready)
        on?    (boolean (:ready params))]
    [:span.status-check.ready-check
     ;; id encodes identity AND state, like every box in this row (§8)
     [:input (cond-> {:type "checkbox" :id (str "st-ready-" (if on? 1 0))
                      "data-on:change"
                      ;; the value its own toggle produces, through cheshire
                      ;; like every other generated expression (§5) — the same
                      ;; shape as the status box beside it
                      (grid/fetch-js base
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
  [base params statuses]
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
     (ready-check base params)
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
                               (grid/fetch-js base
                                              (str "$" signal "=" (cheshire/generate-string next)
                                                   ";$gpage=1;")
                                              extra-filters)}
                        on?    (assoc :checked true)
                        ready? (assoc :disabled true))]
              [:label {:for id} s]]))]))

(defn toolbar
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
  [base params all-issues {:keys [statuses match-count pinned jump]}]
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
     (grid/filter-form base params {:placeholder "Filter title or id…"
                                   :filters extra-filters
                                   :selects selects
                                   :extra   (status-checks base params statuses)})
     (cond
       jump
       [:p.active-filters
        [:span.muted "Jumped to "] [:code (:id jump)]
        [:span.muted " — the search box names an issue, so every other filter "
         "is ignored. "]
        (clear-filters-link base)]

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
        (clear-filters-link base)])]))

(def ^:private resize-min-px
  "Neither side may be dragged narrower than this. A panel too thin to read is
   indistinguishable from a broken layout, and a list squeezed to nothing hides
   the thing the panel is about."
  240)

(def ^:private resize-step-px 16)

(defn panel-resizer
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
