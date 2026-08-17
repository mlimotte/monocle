(ns mlimotte.monocle.web.issue-panel
  "Render one issue's full detail — the #issue-panel morph target beside the
   list (ui-conventions.md §9) and the body of the standalone /issue/:id page
   (same renderer, Principle V).

   Shows every field bd reports (FR-029) that the user's `hiddenFields` has
   not switched off; absent fields are simply omitted, never a literal
   \"null\". Long-form text renders in a <pre> so authored line structure
   survives, as text, never as markup (FR-030). Relatives render as id + title
   + relationship ONLY (FR-031) — bd inlines their whole records and none of
   that may bury the issue the user asked for — in a hairline table, because
   the two lists are scanned rather than read.

   Rendering only. Callers supply the issue map, comments, and the Datastar
   click expressions (`open-js`, `dismiss-js`, `copy-js`) — this namespace does
   no data access and knows no signal names of its own: the editable fields
   render through `web/editors`, which owns the naming scheme, and the write
   pipeline lives in `web/writes` (002 research D10)."
  (:require [clojure.string :as string]
            [mlimotte.monocle.web.editors :as editors]
            [java-time.api :as jt])
  (:import (java.net URLEncoder)))

(defn- enc [s] (URLEncoder/encode (str s) "UTF-8"))

;; ---------------------------------------------------------------------------
;; `hiddenFields` — the rows the user's config file takes off this page
;; ---------------------------------------------------------------------------

(def hideable
  "Every row this page renders, keyed by the name `hiddenFields` uses, mapped
   to the extra spellings it also answers to. Its own key always works.

   This IS the vocabulary, and it is a closed one: a name outside it is
   SKIPPED, exactly as an unusable pinned label is (ui-conventions.md §12), so
   a typo costs the user that one entry rather than their page. Listing the
   synonyms is what lets someone write what they see on screen —
   `\"Estimate\"`, `\"Close reason\"`, `\"Acceptance criteria\"` — instead of
   having to know Monocle's field keys.

   Hiding is PRESENTATION and nothing more: a hidden field keeps its editor
   route and its write path, because a config file deciding what may be
   written would be a permission system, and this is a preference."
  {:title        []
   :labels       []
   :status       []
   :type         []
   :priority     []
   :assignee     []
   :estimate     ["estimated-minutes"]
   :description  []
   :design       []
   :acceptance   ["acceptance-criteria"]
   :notes        []
   :owner        []
   :created-by   []
   :created      ["created-at"]
   :updated      ["updated-at"]
   :started      ["started-at"]
   :closed       ["closed-at"]
   :close-reason []
   :comments     []
   :dependencies []
   :dependents   []
   :parent       []})

(defn- slug
  "A configured name reduced to its comparable form: lower case, and every run
   of non-alphanumerics a single hyphen. `\"Close reason\"`, `\"close_reason\"`
   and `\"Close-Reason\"` are one name."
  [s]
  (-> (str s)
      string/lower-case
      (string/replace #"[^a-z0-9]+" "-")
      (string/replace #"^-+|-+$" "")))

(def ^:private hidden-index
  (into {} (for [[k extras] hideable, s (cons (name k) extras)] [(slug s) k])))

(defn normalize-hidden
  "The raw `hiddenFields` value out of the user's config file → the SET of row
   keys this page must omit. The ONE gate: every renderer below consults this
   set and re-checks nothing, so an unrecognised name cannot reach a renderer
   in the first place (ui-conventions.md §12).

   `#{}` for anything that is not a list, which is also the unconfigured case
   — so a file with no `hiddenFields` renders exactly the page it always did."
  [declared]
  (into #{} (keep #(get hidden-index (slug %))) (if (sequential? declared) declared [])))

(defn issue-href
  "The full-page address for an issue, scoped to workspace and id (FR-032)."
  [ws id]
  (str "/issue/" (enc id) "?ws=" (enc (:path ws))))

(defn- fmt-inst
  "Instant → local \"2026-08-13 15:45\", with the raw instant inspectable via
   the surrounding element's title."
  [inst]
  (jt/format "yyyy-MM-dd HH:mm" (jt/zoned-date-time inst (jt/zone-id))))

(defn- meta-row
  "A read-only meta row. `k` is the row's key in `hideable` — every renderer
   here takes one, so `hiddenFields` is honoured by construction rather than
   by remembering to wrap each call site."
  [{:keys [hidden]} k label value & [title]]
  (when (and value (not (hidden k)))
    (list [:dt label]
          [:dd (cond-> {} title (assoc :title title)) value])))

(defn- editable-row
  "A meta row whose value is a field editor. Unlike `meta-row` it renders even
   when the value is ABSENT — an unset assignee or estimate still has to be
   settable, and a row that appears only once a value exists cannot be used to
   create one."
  [{:keys [ws id editable? hidden]} field value]
  (when-not (hidden field)
    (list [:dt (editors/field-label field)]
          [:dd (editors/read-field {:field field :id id :ws (:path ws) :surface :panel
                                    :editable? (boolean editable?) :value value})])))

(defn- editable-longform
  "A long-form section whose body is a field editor. Also renders when empty,
   for the same reason as `editable-row`; the read-only body keeps 001's <pre>
   so authored line structure survives (FR-030)."
  [{:keys [ws id editable? hidden]} field text]
  (when-not (hidden field)
    [:section.panel-longform
     [:h4 (editors/field-label field)]
     ;; the body comes from editors/read-body, the SAME function the commit's
     ;; re-render uses — two renderers here means the <pre> disappears the first
     ;; time the field is edited
     (editors/read-field {:field field :id id :ws (:path ws) :surface :panel
                          :editable? (boolean editable?) :value text})]))

(defn- date-row [ed k label inst]
  (when inst (meta-row ed k label (fmt-inst inst) (str inst))))

(defn- issue-link
  "A link to `id` that opens in the panel when `open-js` is supplied (the
   split view) and navigates full-page otherwise (the standalone page)."
  [ws open-js id]
  [:a (cond-> {:href (issue-href ws id)}
        open-js (assoc "data-on:click" (open-js id)))
   id])

(defn- relation-row
  "One relative as a table row: id + title + relationship only (FR-031). A
   relative bd could not resolve (no title) renders as a raw id with no link.
   The relationship column is dropped entirely when no relative in the list
   has one — an all-blank column is a column of noise."
  [ws open-js kind? {:keys [id title status relation]}]
  [:tr.panel-relation
   (when kind? [:td.rel-kind (or relation "")])
   [:td.rel-id (if title (issue-link ws open-js id) [:span id])]
   [:td.rel-status (or status "")]
   [:td.rel-title (or title "")]])

(defn- relation-list
  "Dependencies / Dependents as a dense hairline table. These are scanned for
   an id, not read as prose, so the list is a table with no chrome: no header
   row (four self-evident columns), no borders except a faint rule between
   rows, and the id column sized to its content."
  [ws open-js label rels]
  (when (seq rels)
    (let [kind? (boolean (some :relation rels))]
      [:section.panel-relations
       [:h4 label]
       [:table.relation-table
        [:tbody (map #(relation-row ws open-js kind? %) rels)]]])))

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
     :copy-js  (fn [id] → Datastar click expr copying id to the clipboard)
     :editable? whether write affordances may be offered (FR-007)
     :pinned    the configured significant labels (web/labels)
     :hidden    the row keys `hiddenFields` switched off (`normalize-hidden`)"
  [{:keys [ws issue comments query open-js dismiss-js copy-js editable? pinned hidden]}]
  (let [hidden (or hidden #{})
        {:keys [id title status type priority assignee owner labels parent
                created-at updated-at started-at closed-at close-reason
                description design acceptance notes estimated-minutes
                created-by comment-count dependency-count dependent-count
                dependencies dependents]} issue
        ed {:ws ws :id id :editable? editable? :hidden hidden}]
    (panel-shell
     {:query query}
     ;; WHICH issue this is, and what closes it — pinned to the top of the
     ;; panel's own scrollport (.panel-sticky). The panel scrolls a long
     ;; description past a header that would otherwise leave the reader with no
     ;; id, no title, no way out; the labels ride along because they are the
     ;; other thing being read WHILE scrolling elsewhere in the body.
     [:div.panel-sticky
      [:header.panel-header
       [:h3 [:code id]
        ;; The keyboard-reachable half of the copy affordance (§10: an action
        ;; only a pointer can reach is not an action). The list's is
        ;; Option+click, which costs a dense row no space; here there is one
        ;; issue and room for a button.
        (when copy-js
          [:button.copy-id {:type "button" :title "Copy this issue id"
                            :aria-label "Copy this issue id"
                            "data-on:click" (copy-js id)} "⧉"])]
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
      (when-not (hidden :title)
        [:h4.panel-title
         (editors/read-field {:field :title :id id :ws (:path ws) :surface :panel
                              :editable? (boolean editable?)}
                             title)])
      ;; Always rendered, even with no labels: an unlabelled issue must be
      ;; labellable (FR-040), and the block is the morph target every label
      ;; change patches (FR-045).
      (when-not (hidden :labels)
        (editors/label-block {:id id :ws (:path ws)} labels
                             {:editable? (boolean editable?) :pinned pinned}))]
     ;; Editable fields first, then the ones the tracker computes or stamps.
     ;; The split is FR-018/FR-019 and it is visible in the code: anything
     ;; reached through `editable-row` has an editor, anything reached through
     ;; `meta-row`/`date-row` deliberately does not.
     [:dl.panel-meta
      ;; the close control sits BESIDE the status field (FR-020) and is
      ;; offered only while the issue is open — the one door in, and it asks
      ;; why. Reopening goes back through the status editor (FR-030).
      (when-not (hidden :status)
        (list [:dt (editors/field-label :status)]
              [:dd.panel-status-cell
               (editors/read-field {:field :status :id id :ws (:path ws) :surface :panel
                                    :editable? (boolean editable?) :value status})
               (when (and editable? (not= "closed" status))
                 (editors/close-control {:id id :ws (:path ws)
                                         :standalone? (nil? dismiss-js)}))]))
      (editable-row ed :type type)
      (editable-row ed :priority (some->> priority (str "P")))
      (editable-row ed :assignee assignee)
      (editable-row ed :estimate (some-> estimated-minutes (str " min")))
      ;; read-only, each for a stated reason (editors/read-only-fields)
      (meta-row ed :owner "Owner" owner)          ; bd exposes no --owner flag
      (meta-row ed :created-by "Created by" created-by)
      (date-row ed :created "Created" created-at)
      (date-row ed :updated "Updated" updated-at)
      (date-row ed :started "Started" started-at)
      (date-row ed :closed "Closed" closed-at)
      ;; set at close time, unamendable
      (meta-row ed :close-reason "Close reason" close-reason)
      (meta-row ed :comments "Comments" comment-count)
      (meta-row ed :dependencies "Dependencies" dependency-count)
      (meta-row ed :dependents "Dependents" dependent-count)]
     ;; The prompt is always rendered and shown by a signal, so it is a stable
     ;; morph target a REFUSED close can patch with the typed reason intact
     ;; (FR-028) rather than having to recreate it.
     ;; hiding the status row takes the close control with it, so the prompt it
     ;; reveals would be markup nothing can open
     (when (and editable? (not= "closed" status) (not (hidden :status)))
       ;; no dismiss-js means the standalone page: no list, no dismissible
       ;; panel, so the close re-renders THIS page in place (FR-029)
       (editors/close-prompt {:id id :ws (:path ws) :standalone? (nil? dismiss-js)}))
     (when (and parent (not (hidden :parent)))
       [:section.panel-relations
        [:h4 "Parent"]
        [:table.relation-table
         [:tbody [:tr.panel-relation [:td.rel-id (issue-link ws open-js parent)]]]]])
     (list (editable-longform ed :description description)
           (editable-longform ed :design design)
           (editable-longform ed :acceptance acceptance)
           (editable-longform ed :notes notes))
     (when-not (hidden :dependencies)
       (relation-list ws open-js "Dependencies" dependencies))
     (when-not (hidden :dependents)
       (relation-list ws open-js "Dependents" dependents))
     (when (and (seq comments) (not (hidden :comments)))
       [:section.panel-comments
        [:h4 "Comments"]
        [:ul (map comment-item comments)]]))))
