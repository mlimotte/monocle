(ns mlimotte.monocle.web.graph
  "GET /graph — the filtered issue set as a node/edge diagram, and the
   #issue-graph fragment behind it (/graph/grid, which is what
   `grid/grid-url` names for this base).

   The page is `views/list-page`'s shape with the table swapped for a canvas:
   the same toolbar (`web.viewstate`, driven against this base), the same
   `#issue-panel` beside it, the same shell signals, the same workspace and bd
   error states. What is different is the middle.

   **Nodes are HTML, edges are SVG.** SVG has no text wrapping, and a node
   carries a clamped title and label pills — laying that out in `<text>` would
   need the server to know font metrics for a proportional font at a root size
   Pico picks from the viewport, which it cannot. So the nodes are absolutely
   positioned `<a href>` elements (real links: middle-click, Ctrl-click and the
   keyboard all work, and `viewstate/open-issue-js` is reused verbatim), and
   one `<svg>` underneath draws only the edges, which carry no text and are the
   thing SVG is uniquely good at. **No JS glue item is added.**

   **The geometry is defined in Clojure and read back by the stylesheet.**
   `layout/default-geometry` is the box model; `layout/style-vars` stamps it on
   the canvas as the custom properties `app.css` already reads. The server has
   to do arithmetic on the box and cannot read a `rem` token out of a
   stylesheet, so there is exactly one place the number can live — the
   `--mc-nav-h` inversion of ui-conventions §9, and the `labels/pill-attrs`
   rule that an inline style writes properties the component already reads."
  (:require [cheshire.core :as cheshire]
            [mlimotte.monocle.beads.client :as client]
            [mlimotte.monocle.beads.graph :as bgraph]
            [mlimotte.monocle.beads.issue :as issue]
            [mlimotte.monocle.beads.query :as query]
            [mlimotte.monocle.beads.tree :as tree]
            [mlimotte.monocle.layout :as layout]
            [mlimotte.monocle.web.datastar :as datastar]
            [mlimotte.monocle.web.editors :as editors]
            [mlimotte.monocle.web.grid :as grid]
            [mlimotte.monocle.web.issue-panel :as panel]
            [mlimotte.monocle.web.nav :as nav]
            [mlimotte.monocle.web.views :as views]
            [mlimotte.monocle.web.viewstate :as vs]))

(def ^:private base "/graph")
(def ^:private graph-id "issue-graph")

(defn- graph-shell
  "The #issue-graph morph target for every state, including the ones with no
   canvas. Same stamp as the real thing — it IS the stamp (grid/grid-shell) —
   so a fragment always lands (ui-conventions §3)."
  [query & body]
  (apply grid/grid-shell graph-id query body))

;; ---------------------------------------------------------------------------
;; The drawing
;; ---------------------------------------------------------------------------

(def ^:private arrow-id "mc-graph-arrow")

(defn- edge-defs
  "The one arrowhead.

   `markerUnits=\"userSpaceOnUse\"` because the default scales the head by
   stroke width, and this stroke is a deliberately thin hairline — which would
   give a microscopic arrow. The consequence is that the numbers below are in
   the viewBox's units, and one of those IS one rem (see `layout`), so the head
   is ~0.5rem and scales with the text like everything else. Sizing it 8 there
   would paint an 8rem triangle, which is what the first attempt did.

   `refX` at the marker's width puts the TIP on the path's last point, so it
   touches the box's edge and the path needs no shortening."
  []
  [:defs
   [:marker {:id arrow-id :markerWidth 0.55 :markerHeight 0.44
             :refX 0.55 :refY 0.22
             :orient "auto" :markerUnits "userSpaceOnUse"}
    [:path.graph-arrow {:d "M0 0 L0.55 0.22 L0 0.44 Z"}]]])

(defn- edge-path
  "One edge. Parent/child is a solid line with no head (it is containment, not
   flow); a dependency is a light dashed line with one. A back edge — an edge
   that closes a cycle — is drawn in its TRUE direction and marked, because
   dropping it would hide the pathology someone opened a graph to find."
  [{:keys [kind d back? from to]}]
  (let [dep? (not= :parent-child kind)]
    [:path {:class (cond-> (if dep? "graph-edge graph-edge-dep"
                               "graph-edge graph-edge-parent")
                     back? (str " graph-edge-back"))
            :d     d
            :marker-end (when dep? (str "url(#" arrow-id ")"))}
     [:title (str from (if dep? " blocks " " parent of ") to
                  (when back? " (closes a cycle)"))]]))

(defn- node-box
  "One bead. A real `<a>` to the standalone page, so every modifier click keeps
   its browser meaning and the keyboard reaches it; the click expression is
   `viewstate/open-issue-js` unchanged, so a node opens the panel exactly the
   way a row does. Selection is ONE attribute and zero signals (Principle
   IV.2) — the §9 mirror, verbatim.

   Position is the §7 dynamic-value exception, written as the two custom
   properties `.graph-node` already reads."
  [ws pinned {:keys [id title status priority type labels match? x y]}]
  [:a {:class (cond-> "graph-node" (false? match?) (str " graph-node-context"))
       :href  (panel/issue-href ws id)
       :style (str "--mc-graph-x:" x "rem;--mc-graph-y:" y "rem")
       :title title
       "data-class:selected" (str "$gissue===" (cheshire/generate-string id))
       "data-on:click" (vs/open-issue-js id)}
   [:span.graph-node-head
    [:span.graph-node-id id]
    (when priority [:span.graph-node-pri (str "P" priority)])]
   [:span.graph-node-status status]
   ;; the clamp lives on the INNER span: -webkit-line-clamp needs
   ;; `display:-webkit-box`, and a flex item's display is blockified, so on the
   ;; flex child itself it silently does nothing (measured in a browser)
   [:span.graph-node-title [:span.graph-node-titletext (vs/type-icon type) title]]
   (grid/label-pills pinned labels)])

(defn- omitted-note
  "What the cap left out, on the page rather than in a docstring
   (ui-conventions §16). Whole groups are dropped, never part of one: a bead
   with its neighbours cut away is the wrong answer twice over."
  [{:keys [groups issues]}]
  [:p.graph-omitted
   [:span.muted "Showing the first groups only — "]
   (str groups (if (= 1 groups) " group" " groups"))
   [:span.muted " ("] (str issues (if (= 1 issues) " bead" " beads"))
   [:span.muted ") not drawn. Narrow the filters to see them."]])

(defn- canvas
  [ws pinned {:keys [nodes edges width height] :as laid}]
  [:div.graph-canvas {:style (layout/style-vars laid)}
   (into [:svg.graph-edges {:viewBox (str "0 0 " width " " height)
                            :preserveAspectRatio "none"
                            ;; the relations are already in the panel's
                            ;; dependency tables; a parallel affordance a
                            ;; screen reader cannot use is worse than none
                            :aria-hidden "true" :focusable "false"}
          (edge-defs)]
         (map edge-path edges))
   (map #(node-box ws pinned %) nodes)])

;; ---------------------------------------------------------------------------
;; The morph target
;; ---------------------------------------------------------------------------

(defn render
  "The #issue-graph target for one resolved workspace + params. Deliberately
   the SAME argument list as `views/issue-grid`, so the write path can choose
   between them with a one-line `if` (`writes/list-surface`)."
  [{:keys [graph-max-nodes] bd :beads/client store :ui/state-store}
   {:keys [ws unknown-ws pinned]} params]
  (let [query (grid/query-string params vs/extra-filters)]
    (cond
      unknown-ws (graph-shell query (views/unknown-ws-error unknown-ws))
      (not ws)   (graph-shell query [:p.muted "Choose a workspace using the selector above."])
      (not (:reachable? ws)) (graph-shell query (views/unreachable-error ws))

      :else
      (let [res (client/list-issues bd (:path ws))]
        (if-not (:ok? res)
          ;; the grid and the panel show the SAME block for the same failure;
          ;; so does this (ui-conventions §3)
          (graph-shell query (views/bd-error ws res))
          (let [parsed   (issue/parse-list (:out res))
                jump     (query/id-jump (:q params) parsed)
                roots    (-> parsed
                             tree/assemble
                             (query/filter-tree (if jump
                                                  (query/id-jump-pred (:id jump))
                                                  (query/filter-pred params parsed)))
                             (query/sort-tree (:sort params) (:dir params)))
                sole     (query/sole-match roots)
                statuses (or (client/statuses bd store (:path ws)) vs/builtin-statuses)
                {:keys [nodes edges omitted]} (bgraph/build roots graph-max-nodes)
                laid     (layout/layout {:nodes nodes :edges edges})]
            (graph-shell
             (or query "?page=1")
             (vs/toolbar base params parsed
                         {:statuses    statuses
                          :match-count (query/count-matches roots)
                          :pinned      pinned
                          :jump        jump})
             (when omitted (omitted-note omitted))
             ;; the whole view narrowed to one issue → open it, unless it is
             ;; already open. The same one-shot the list uses, and it consumes
             ;; itself for the same reason (§3).
             (when (and sole (not= (:id sole) (:issue params)))
               (vs/auto-open-single (:id sole)))
             (if (seq nodes)
               [:div.graph-viewport (canvas ws pinned laid)]
               [:p.grid-empty (vs/empty-state base params)]))))))))

;; ---------------------------------------------------------------------------
;; Handlers
;; ---------------------------------------------------------------------------

(defn page
  "GET /graph — the full page. `views/list-page`'s composition with the grid
   swapped for the canvas: the nav (carrying the live filters into the OTHER
   page's link), #notice, the new-issue form, then the shell owning the
   back/forward reset and the split holding the canvas and the panel.

   The view-state signals are seeded on <body> (`grid/view-signals`), not
   here — the nav above reads them, and a signal read before it is seeded is
   created empty (monocle-102)."
  [ctx req]
  (let [{:keys [params registry selectable ws] :as resolved} (views/resolve-request ctx req)
        panel (future (views/issue-panel ctx resolved params))]
    (views/render-html
     (assoc (select-keys resolved [:theme])
            ;; `gview` tells a write which surface to redraw: fixed size,
            ;; server-named, and never in the address (Principle IV)
            :signals (merge (grid/view-signals params vs/extra-filters {"gview" "graph"})
                            vs/split-signals))
     "Graph"
     (nav/top-nav selectable ws
                  {:error      (:error registry)
                   :bd-version (client/version-info (:beads/client ctx))
                   :page       :graph
                   :link-query    (grid/query-string params vs/extra-filters)
                   :link-query-js (grid/signal-query-js vs/extra-filters)})
     (views/notice nil)
     (views/create-form ctx resolved)
     (grid/view-shell
      {:grid-url       (grid/grid-url base)
       :filters        vs/extra-filters
       :popstate-extra "@get('/panel'+(location.search||''))"
       :popstate-guard (editors/guarded-js "")}
      [:span#busy.busy-indicator {"data-class:loading" "$fetching"} "loading…"]
      [:div.issue-split
       {"data-style" "{'--mc-panel-w': $panelw ? $panelw+'px' : ''}"
        "data-attr:data-resizing" "$pdrag?'1':''"}
       (render ctx resolved params)
       (vs/panel-resizer)
       (:element @panel)]))))

(defn fragment
  "GET /graph/grid — the #issue-graph fragment only. No data-signals: the
   view-state signals are seeded once on <body>, outside every morph target."
  [ctx req]
  (let [{:keys [params] :as resolved} (views/resolve-request ctx req)]
    (datastar/html-fragment (render ctx resolved params))))
