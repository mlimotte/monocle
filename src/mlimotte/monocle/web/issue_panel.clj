(ns mlimotte.monocle.web.issue-panel
  "Render one issue's full detail — the #issue-panel morph target beside the
   list (ui-conventions.md §9) and the body of the standalone /issue/:id page
   (same renderer, Principle V).

   Shows every field bd reports (FR-029); absent fields are simply omitted,
   never a literal \"null\". Long-form text renders in a <pre> so authored
   line structure survives, as text, never as markup (FR-030). Relatives
   render as id + title + relationship ONLY (FR-031) — bd inlines their whole
   records and none of that may bury the issue the user asked for.

   Rendering only. Callers supply the issue map, comments, and the Datastar
   click expressions (`open-js`, `dismiss-js`) — this namespace does no data
   access and knows no signal names of its own: the editable fields render
   through `web/editors`, which owns the naming scheme, and the write pipeline
   lives in `web/writes` (002 research D10)."
  (:require [mlimotte.monocle.web.editors :as editors]
            [java-time.api :as jt])
  (:import (java.net URLEncoder)))

(defn- enc [s] (URLEncoder/encode (str s) "UTF-8"))

(defn issue-href
  "The full-page address for an issue, scoped to workspace and id (FR-032)."
  [ws id]
  (str "/issue/" (enc id) "?ws=" (enc (:path ws))))

(defn- fmt-inst
  "Instant → local \"2026-08-13 15:45\", with the raw instant inspectable via
   the surrounding element's title."
  [inst]
  (jt/format "yyyy-MM-dd HH:mm" (jt/zoned-date-time inst (jt/zone-id))))

(defn- meta-row [label value & [title]]
  (when value
    (list [:dt label]
          [:dd (cond-> {} title (assoc :title title)) value])))

(defn- editable-row
  "A meta row whose value is a field editor. Unlike `meta-row` it renders even
   when the value is ABSENT — an unset assignee or estimate still has to be
   settable, and a row that appears only once a value exists cannot be used to
   create one."
  [{:keys [ws id editable?]} field value]
  (list [:dt (editors/field-label field)]
        [:dd (editors/read-field {:field field :id id :ws (:path ws) :surface :panel
                                  :editable? (boolean editable?) :value value})]))

(defn- editable-longform
  "A long-form section whose body is a field editor. Also renders when empty,
   for the same reason as `editable-row`; the read-only body keeps 001's <pre>
   so authored line structure survives (FR-030)."
  [{:keys [ws id editable?]} field text]
  [:section.panel-longform
   [:h4 (editors/field-label field)]
   ;; the body comes from editors/read-body, the SAME function the commit's
   ;; re-render uses — two renderers here means the <pre> disappears the first
   ;; time the field is edited
   (editors/read-field {:field field :id id :ws (:path ws) :surface :panel
                        :editable? (boolean editable?) :value text})])

(defn- date-row [label inst]
  (when inst (meta-row label (fmt-inst inst) (str inst))))

(defn- issue-link
  "A link to `id` that opens in the panel when `open-js` is supplied (the
   split view) and navigates full-page otherwise (the standalone page)."
  [ws open-js id]
  [:a (cond-> {:href (issue-href ws id)}
        open-js (assoc "data-on:click" (open-js id)))
   id])

(defn- relation-item
  "One relative: id + title + relationship only (FR-031). A relative bd could
   not resolve (no title) renders as a raw id with no link."
  [ws open-js {:keys [id title status relation]}]
  [:li.panel-relation
   (when relation [:span.muted relation " "])
   (if title
     (issue-link ws open-js id)
     [:span id])
   (when title (str " — " title))
   (when status [:span.muted (str " (" status ")")])])

(defn- relation-list [ws open-js label rels]
  (when (seq rels)
    [:section.panel-relations
     [:h4 label]
     [:ul (map #(relation-item ws open-js %) rels)]]))

(defn- comment-item [{:keys [author text created-at]}]
  [:li.panel-comment
   [:div.muted author
    (when created-at [:span {:title (str created-at)} " · " (fmt-inst created-at)])]
   [:pre.longform text]])

(defn panel-shell
  "The #issue-panel morph target wrapper — the ONE place that id/class/
   data-query stamp is built, for every panel state including the ones callers
   render themselves (an error body, an unreachable workspace). A fragment
   whose id does not match the live element silently no-ops
   (ui-conventions.md §3), so this stamp must never be hand-copied.
   opts: :query the canonical query string, :class an extra state class."
  [{:keys [query class]} & body]
  (into [:aside {:id         "issue-panel"
                 :class      (cond-> "issue-panel" class (str " " class))
                 :data-query query}]
        body))

(defn panel-header
  "The panel's header row: `title` plus the dismiss button when the panel is
   dismissible (the standalone page passes no dismiss-js — it IS the page).
   Callers rendering their own panel body (an error, an unreachable workspace)
   use this so every panel state dismisses the same way."
  [title dismiss-js]
  (when (or title dismiss-js)
    [:header.panel-header
     title
     (when dismiss-js
       [:button#panel-dismiss.panel-dismiss
        {:type "button" :title "Dismiss (Esc)" "data-on:click" dismiss-js} "✕"])]))

(defn empty-panel
  "No issue open. The element stays in the DOM (it is the morph target) but is
   hidden by CSS so the list keeps the full width (FR-034)."
  [query]
  (panel-shell {:query query :class "panel-empty"}
               [:p.muted "Select a row to open an issue here."]))

(defn not-found
  "FR-035: the id and the workspace, in the panel, with the list left usable."
  [ws id query dismiss-js]
  (panel-shell {:query query}
               (panel-header [:h3 "Not found"] dismiss-js)
               [:div.bd-error
                [:p "No issue " [:code id] " in workspace "
                 [:strong (:label ws)] " " [:code (:path ws)] "."]
                [:p.muted "It may have been deleted, or it belongs to another workspace."]]))

(defn render
  "The open-issue panel. opts:
     :ws       the active workspace {:path :label}
     :issue    parsed issue (from bd show --long, re-read every request FR-036)
     :comments parsed comments (may be empty)
     :query    canonical query string to stamp on data-query
     :open-js  (fn [id] → Datastar click expr opening id in the panel)
     :dismiss-js Datastar expr dismissing the panel
     :editable? whether write affordances may be offered (FR-007)
     :pinned    the configured significant labels (web/labels)"
  [{:keys [ws issue comments query open-js dismiss-js editable? pinned]}]
  (let [{:keys [id title status type priority assignee owner labels parent
                created-at updated-at started-at closed-at close-reason
                description design acceptance notes estimated-minutes
                created-by comment-count dependency-count dependent-count
                dependencies dependents]} issue]
    (panel-shell
     {:query query}
     [:header.panel-header
      [:h3 [:code id]]
      ;; the full-page link and dismiss belong to the split view; the
      ;; standalone page (no dismiss-js) IS the full page
      (when dismiss-js
        [:span.panel-header-actions
         [:a.panel-fullpage {:href (issue-href ws id) :target "_blank"
                             :title "Open full page in a new tab"} "open full page ↗"]
         [:button#panel-dismiss.panel-dismiss
          {:type "button" :title "Dismiss (Esc)" "data-on:click" dismiss-js} "✕"]])]
     ;; The panel's pencil is permanently visible: one issue, no density cost
     ;; (FR-010a). `editable?` is false on a workspace whose data could not be
     ;; read — no affordance that cannot work (FR-007).
     [:h4.panel-title
      (editors/read-field {:field :title :id id :ws (:path ws) :surface :panel
                           :editable? (boolean editable?)}
                          title)]
     ;; Always rendered, even with no labels: an unlabelled issue must be
     ;; labellable (FR-040), and the block is the morph target every label
     ;; change patches (FR-045).
     (editors/label-block {:id id :ws (:path ws)} labels
                          {:editable? (boolean editable?) :pinned pinned})
     ;; Editable fields first, then the ones the tracker computes or stamps.
     ;; The split is FR-018/FR-019 and it is visible in the code: anything
     ;; reached through `editable-row` has an editor, anything reached through
     ;; `meta-row`/`date-row` deliberately does not.
     (let [ed {:ws ws :id id :editable? editable?}]
       [:dl.panel-meta
        ;; the close control sits BESIDE the status field (FR-020) and is
        ;; offered only while the issue is open — the one door in, and it asks
        ;; why. Reopening goes back through the status editor (FR-030).
        (list [:dt (editors/field-label :status)]
              [:dd.panel-status-cell
               (editors/read-field {:field :status :id id :ws (:path ws) :surface :panel
                                    :editable? (boolean editable?) :value status})
               (when (and editable? (not= "closed" status))
                 (editors/close-control {:id id :ws (:path ws)
                                         :standalone? (nil? dismiss-js)}))])
        (editable-row ed :type type)
        (editable-row ed :priority (some->> priority (str "P")))
        (editable-row ed :assignee assignee)
        (editable-row ed :estimate (some-> estimated-minutes (str " min")))
        ;; read-only, each for a stated reason (editors/read-only-fields)
        (meta-row "Owner" owner)          ; bd exposes no --owner flag
        (meta-row "Created by" created-by)
        (date-row "Created" created-at)
        (date-row "Updated" updated-at)
        (date-row "Started" started-at)
        (date-row "Closed" closed-at)
        (meta-row "Close reason" close-reason) ; set at close time, unamendable
        (meta-row "Comments" comment-count)
        (meta-row "Dependencies" dependency-count)
        (meta-row "Dependents" dependent-count)])
     ;; The prompt is always rendered and shown by a signal, so it is a stable
     ;; morph target a REFUSED close can patch with the typed reason intact
     ;; (FR-028) rather than having to recreate it.
     (when (and editable? (not= "closed" status))
       ;; no dismiss-js means the standalone page: no list, no dismissible
       ;; panel, so the close re-renders THIS page in place (FR-029)
       (editors/close-prompt {:id id :ws (:path ws) :standalone? (nil? dismiss-js)}))
     (when parent
       [:section.panel-relations
        [:h4 "Parent"]
        [:ul [:li.panel-relation (issue-link ws open-js parent)]]])
     (let [ed {:ws ws :id id :editable? editable?}]
       (list (editable-longform ed :description description)
             (editable-longform ed :design design)
             (editable-longform ed :acceptance acceptance)
             (editable-longform ed :notes notes)))
     (relation-list ws open-js "Dependencies" dependencies)
     (relation-list ws open-js "Dependents" dependents)
     (when (seq comments)
       [:section.panel-comments
        [:h4 "Comments"]
        [:ul (map comment-item comments)]]))))
