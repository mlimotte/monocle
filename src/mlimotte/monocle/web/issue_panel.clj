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

   The comment log is the one section that is also a WRITE target
   (`comment-block`, ui-conventions.md §14): append-only, oldest first, with a
   pill for an all-caps keyword the author led with. It lives here rather than
   in `web/editors` because it is a section of the RECORD — its list is the
   bulk of it and only its box is an editor — and because these timestamps are
   formatted here. `web/editors` still owns every name it uses.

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

(def ^:private relation-labels
  "bd edge type → [what to call it on a DEPENDENCIES row, on a DEPENDENTS row].

   bd stores one directed edge per pair and reports the SAME `dependency_type`
   to both ends of it, so the raw value is only half a sentence: a `blocks`
   edge printed verbatim says \"blocks\" under Dependencies, where the relative
   is the one doing the blocking. Every row here reads `<this issue> <kind>
   <that issue>`, which is the only way the column means anything.

   The direction is bd's own: `bd dep add A B --type=T` records \"A depends on
   B\", so B lands in A's `dependencies` and A in B's `dependents`. Verified
   for `blocks` and `parent-child` against bd 1.0.3 (2026-08-18) — `bd show`
   prints the parent of an issue under its DEPENDS ON edges — and for `tracks`
   from `bd dep list --direction=up -t tracks` (\"show what tracks <id>\").

   An edge type absent from this table keeps bd's spelling on both sides: a
   wrong inverse is worse than an ambiguous one, and bd adds types faster than
   a viewer can guess at their grammar."
  {"blocks"          ["blocked by" "blocks"]
   "parent-child"    ["child of" "parent of"]
   "tracks"          ["tracks" "tracked by"]
   "discovered-from" ["discovered from" "led to"]
   "caused-by"       ["caused by" "caused"]
   "validates"       ["validates" "validated by"]
   "supersedes"      ["supersedes" "superseded by"]
   ;; symmetric — `bd dep relate` writes both directions
   "related"         ["related to" "related to"]
   "relates-to"      ["related to" "related to"]})

(defn relation-kind
  "An edge type as seen from `dir` (`:dependencies` or `:dependents`), falling
   back to bd's own spelling for a type this does not know."
  [dir relation]
  (when relation
    (get-in relation-labels
            [relation (if (= dir :dependents) 1 0)]
            relation)))

(defn- relation-row
  "One relative as a table row: id + title + relationship only (FR-031). A
   relative bd could not resolve (no title) renders as a raw id with no link.
   The relationship column is dropped entirely when no relative in the list
   has one — an all-blank column is a column of noise.

   A closed relative keeps its row but wears its id struck through: a blocker
   that is already done is not the thing holding this issue up, and the status
   column alone makes that a word to read rather than a shape to skip."
  [ws open-js dir kind? {:keys [id title status relation]}]
  [:tr.panel-relation
   (when kind? [:td.rel-kind (or (relation-kind dir relation) "")])
   [:td.rel-id {:class (when (= "closed" status) "rel-closed")}
    (if title (issue-link ws open-js id) [:span id])]
   [:td.rel-status (or status "")]
   [:td.rel-title (or title "")]])

(defn- relation-list
  "Dependencies / Dependents as a dense hairline table. These are scanned for
   an id, not read as prose, so the list is a table with no chrome: no header
   row (four self-evident columns), no borders except a faint rule between
   rows, and the id column sized to its content.

   `dir` is which end of the edge this list is, and it is the whole reason the
   kind column can be trusted — see `relation-labels`."
  [ws open-js dir label rels]
  (when (seq rels)
    (let [kind? (boolean (some :relation rels))]
      [:section.panel-relations
       [:h4 label]
       [:table.relation-table
        [:tbody (map #(relation-row ws open-js dir kind? %) rels)]]])))

;; ---------------------------------------------------------------------------
;; Comments — an append-only log (ui-conventions.md §14)
;; ---------------------------------------------------------------------------

(def ^:private prefix-re
  "A comment's leading KEYWORD, if it has one: an all-caps first word followed
   by a colon and then whitespace or nothing.

   The lookahead is what keeps it honest — without it `URL:https://…` and
   `TODO:see#4` become pills, and a pill that swallows the start of a sentence
   is worse than no pill. The 24-character ceiling is the other half: a shouted
   clause ending in a colon is prose, not a tag, and rendering it as a pill
   would be a chip the width of the panel."
  #"^([A-Z][A-Z0-9_-]{0,23}):(\s|$)")

(defn comment-prefix
  "A comment's text → `[prefix body]` when it opens with one, nil otherwise.

   The convention is the USER'S, not Monocle's: `QUESTION:` (answer before
   writing code) and `GUIDANCE:` (a constraint, just follow it) are the two
   that prompted this, but nothing here knows those two words. Any all-caps
   keyword reads as a pill, because a closed list would silently drop the third
   word the user invents.

   Display only — the prefix stays in the stored text and is never rewritten on
   the way in (comments are append-only, so a normalisation at write time could
   never be taken back)."
  [text]
  (let [s (str text)]
    (when-let [[_ word] (re-find prefix-re s)]
      [word (string/triml (subs s (inc (count word))))])))

(defn- comment-item
  "One entry: a single chrome line — the pill, who wrote it, when — and the
   text under it. Two lines rather than a table row because the body is prose
   of any length, and the chrome line stays one line so a run of short comments
   scans like a log."
  [{:keys [author text created-at]}]
  (let [[tag body] (or (comment-prefix text) [nil text])]
    [:li.panel-comment
     [:div.comment-head
      (when tag [:span.comment-tag tag])
      [:span.comment-author (or author "unattributed")]
      (when created-at
        [:span.comment-when {:title (str created-at)} (fmt-inst created-at)])]
     (when (seq (str body)) [:pre.longform.comment-text (str body)])]))

(defn comment-block
  "The `#comments-<hex(id)>` morph target: the log, oldest first, plus the one
   affordance that appends to it. Rendered by the panel AND patched back by the
   add handler, so — ui-conventions §3 — this is the only place its stamp is
   built.

   **Nothing removes a comment**, because bd offers no way to: `comments add`
   is the whole vocabulary. That is the one place this block is simpler than
   the label block it otherwise mirrors — no per-entry control, and so no
   confirmation to design.

   The add box sits BELOW the list because the list is chronological: the end
   of the conversation is where the next line goes."
  [{:keys [id] :as target} comments {:keys [editable? message]}]
  (let [draft (editors/comment-draft-signal id)
        open? (editors/comment-open-signal id)
        box   (editors/comment-draft-element-id id)
        post  (str "@post('" (editors/comment-url target) "')")]
    [:section {:id (editors/comments-element-id id) :class "panel-comments"}
     [:h4 "Comments"
      (when (seq comments) [:span.comment-count (count comments)])]
     (when (seq comments)
       [:ul.comment-list (map comment-item comments)])
     (when editable?
       (list
        [:button.comment-add
         {:type "button" :title "Add a comment"
          :data-show (str "!$" open?)
          ;; the caret follows the reveal — see `comment-draft-element-id`.
          ;; One frame late so the box is displayed before it is focused;
          ;; focusing a `display:none` element fails silently.
          "data-on:click" (str "$" open? "=true;requestAnimationFrame(()=>"
                               "document.getElementById('" box "')?.focus())")}
         "＋ comment"]
        [:div.comment-editor {:data-show (str "$" open?)}
         [:textarea.field-textarea.comment-draft
          {:id box :rows 4 :spellcheck "false"
           :data-bind draft
           :placeholder "QUESTION: should this wait for the schema change?"
           ;; set explicitly as well as bound, so the submit control's
           ;; disabled-until-typed expression sees the value on this keystroke
           ;; rather than after data-bind's own listener happens to run
           "data-on:input" (str "$" draft "=evt.target.value;")
           ;; Enter is DATA here — a comment is prose and its line structure is
           ;; the point — so the keyboard commit is the modified chord every
           ;; multi-line box uses, and the button beside it is the plain path.
           "data-on:keydown"
           (str "if(evt.key==='Enter'&&(evt.metaKey||evt.ctrlKey)){"
                "evt.preventDefault();if(($" draft "||'').trim()){" post "}}"
                "else if(evt.key==='Escape'){evt.preventDefault();"
                "$" open? "=false;$" draft "=''}")}]
         [:p.comment-hint
          "Optionally open with a word in CAPS and a colon — "
          [:code "QUESTION:"] " to be answered before any code, "
          [:code "GUIDANCE:"] " to just follow. It renders as a pill."]
         [:span.field-actions
          [:button.field-commit
           {:type "button" "data-indicator:fetching" ""
            "data-attr:disabled" (str "!($" draft "||'').trim()")
            "data-on:click" post}
           "Add comment"]
          [:button.field-cancel
           {:type "button"
            "data-on:click" (str "$" open? "=false;$" draft "=''")}
           "Cancel"]]]))
     (when message [:p.field-message.field-message-invalid message])]))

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
                created-by dependency-count dependent-count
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
      ;; No `Comments <n>` row: the section below carries its own count, and
      ;; bd does not report `comment_count` on `show --long` at all (measured
      ;; 2026-08-17 — three comments in, the key absent), so this row was a
      ;; number that was usually missing and, when present, could disagree with
      ;; the list right under it.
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
       (relation-list ws open-js :dependencies "Dependencies" dependencies))
     (when-not (hidden :dependents)
       (relation-list ws open-js :dependents "Dependents" dependents))
     ;; Last, and rendered even with nothing in it when the workspace can be
     ;; written to: an issue with no comments must still be commentable, the
     ;; same reason the label block is always there. Read-only and empty, it
     ;; would be a heading over nothing, so it is omitted.
     (when (and (not (hidden :comments)) (or editable? (seq comments)))
       (comment-block {:id id :ws (:path ws)} comments
                      {:editable? (boolean editable?)})))))
