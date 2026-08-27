(ns mlimotte.monocle.web.writes
  "The write half of the HTTP surface: opening and closing a field editor, and
   committing one. Owns the SSE responses and the **re-read-and-re-render
   loop** — `web/editors` renders, `beads/client` builds argv, and neither of
   them talks to the other.

   Two rules shape every handler here.

   **The request already names its target.** `?id=…&field=…` carries both, so
   the handler recomputes the three signal names and reads them out of the
   signals map. It never PARSES a signal name (002 research D2) — dropping that
   parser drops the anchored-regex constraint that would otherwise dictate what
   a field may be called.

   **A commit re-reads twice, and both reads are load-bearing.** The first is
   the baseline comparison (FR-002a): the value now in the tracker against the
   value the editor was seeded with. The second is FR-003 — `bd update` returns
   the SHORT record, which cannot re-render anything, so what the user sees
   afterwards is read back rather than assumed.

   **Only a successful commit clears the editor's signals.** Every other
   outcome leaves the user's text on screen and editable; that is SC-004 as a
   state machine, and it is the single worst thing this pipeline could get
   wrong."
  (:require [clojure.string :as string]
            [hiccup2.core :as h]
            [mlimotte.monocle.beads.client :as client]
            [mlimotte.monocle.beads.issue :as issue]
            [mlimotte.monocle.web.datastar :as datastar]
            [mlimotte.monocle.web.editors :as editors]
            [mlimotte.monocle.web.issue-panel :as panel]
            [mlimotte.monocle.web.graph :as graph]
            [mlimotte.monocle.web.views :as views]
            [mlimotte.monocle.web.viewstate :as vs]))

(defn- list-surface
  "The list morph target the page that issued this write is showing.

   A write patches by element id, and a patch whose id is not on the page
   **silently no-ops** (ui-conventions §3) — so without this a close on /graph
   would leave the bead drawn exactly as it was, with no error anywhere.

   `$gview` is seeded by each page's `view-shell` and rides on every request
   like every other signal, so the write does not have to be told in its URL.
   It is one fixed signal, server-named, and never in the address."
  [ctx resolved params signals]
  (if (= "graph" (get signals "gview"))
    (graph/render ctx resolved params)
    (views/issue-grid ctx resolved params)))

;; ---------------------------------------------------------------------------
;; Request shape
;; ---------------------------------------------------------------------------

(defn- field-params
  "id, field, ws and mode/resolve from the query string. `field` comes back as
   a keyword ONLY when the data model names it — an unknown field is nil here
   and refused by the caller, so no request can reach a field FR-018/FR-019
   made read-only."
  [req]
  (let [qp (:query-params req)
        p  #(let [v (get qp %)] (when-not (string/blank? v) v))
        f  (p "field")]
    {:id      (p "id")
     :field   (when (editors/editable? f) (keyword f))
     :ws      (p "ws")
     :mode    (p "mode")
     :surface (let [s (keyword (p "surface"))]
                (if (some #{s} editors/surfaces) s :panel))
     :resolve (p "resolve")}))

(defn- target
  "What every generated expression for this editor needs."
  [{:keys [id field surface]} ws]
  {:id id :field field :ws (:path ws) :surface surface})

(defn- ->patch
  "An outcome map ({:element … :signals …}, one element being the common case)
   in the shape `datastar/patch!` takes. Written out rather than left to the
   caller because `:element` silently patching nothing is exactly the kind of
   near-miss a morph target cannot report."
  [{:keys [element elements signals]}]
  {:elements (or elements (when element [element]))
   :signals  signals})

(defn- chooser-options
  "The values a closed-set chooser offers (FR-013/FR-014).

   Status and type come from the TRACKER's own vocabulary, cached per
   workspace, so a workspace with custom statuses or types is editable and an
   unaccepted value is never offered. **Priority does not**, and that is a
   limit of bd rather than a shortcut: it publishes `bd statuses` and
   `bd types` and NOTHING for priority (FR-014b), so there is no read to make.

   The status list drops `closed` in exactly one place — `editors/status-options`
   — because two places is one place for it to drift back in."
  [bd store dir field]
  (case field
    :status   (some->> (client/statuses bd store dir)
                       editors/status-options
                       (map (juxt identity identity)))
    :type     (some->> (client/types bd store dir) (map (juxt identity identity)))
    :priority (map (fn [p] [p (str "P" p)]) client/priorities)
    nil))

(defn- in-use-values
  "{field -> the distinct values in use}, from ONE `bd list`. Only the open-set
   fields have an answer; anything else maps to nil, and so does a read that
   failed."
  [bd dir fields]
  (let [picks (into {} (keep (fn [f] (when-let [pick (case f
                                                       :assignee (comp list :assignee)
                                                       :labels   :labels
                                                       nil)]
                                       [f pick])))
                    fields)]
    (when (seq picks)
      (let [res (client/list-issues bd dir)]
        (when (:ok? res)
          (let [issues (issue/parse-list (:out res))]
            (update-vals picks #(->> (mapcat % issues)
                                     (remove nil?)
                                     distinct
                                     sort
                                     not-empty))))))))

(defn- suggestions-for
  "The values already in use for an OPEN-set field (FR-016a/b).

   Read HERE, on the editor open, and never cached: unlike the status/type
   vocabulary these are derived from the issues themselves and go stale the
   moment anyone assigns or labels anything (FR-016b). They are also never
   computed on a render that offers no editor, so viewing an issue costs no
   more than it did before.

   Drawn from the FULL issue set, every status included (FR-016e): a value in
   use only on closed issues is still part of the workspace's vocabulary, and a
   list assembled from the current view would offer a different set depending
   on which filters happened to be applied.

   No recency window is applied (FR-016f permits one as a bound but requires
   its span be recorded); no size threshold either (FR-016d) — the read costs
   what the list already spends on every render and is paid only on an explicit
   user action.

   nil on failure, and the editor stays usable without it (FR-016c): a
   convenience must not become a precondition for editing.

   Several fields come out of ONE read (`in-use-values`): the new-issue form
   offers assignee and label suggestions together, and two calls would shell
   out twice for the same list."
  [bd dir field]
  (get (in-use-values bd dir [field]) field))

(defn- editor-control
  "The control for this field, with whatever that kind needs from outside — the
   tracker's vocabulary for a chooser, the in-use values for an open set, the
   stored text for a textarea. nil when the kind is unknown; the caller then
   falls back to read-only rather than showing an editor that cannot be used."
  [ctx ws field tgt value]
  (let [kind (editors/field-kind field)
        bd   (:beads/client ctx)
        dir  (:path ws)]
    (editors/control-for
     kind tgt
     {:value       value
      :options     (when (= :choice kind)
                     (chooser-options bd (:ui/state-store ctx) dir field))
      :suggestions (when (= :open-set kind) (suggestions-for bd dir field))})))

;; ---------------------------------------------------------------------------
;; GET /issue/field — open an editor, or close it back to read-only
;; ---------------------------------------------------------------------------

(defn- read-state
  "The field's read-only state. `message` names a failure when there is one —
   an editor is NEVER opened over a value we could not read (contracts/
   http-routes.md), because the baseline it would capture would be a guess."
  [tgt value {:keys [editable? message]}]
  (editors/read-field (assoc tgt :value value :editable? editable?)
                      (when message [:span.field-message.field-message-invalid message])))

(defn field-fragment
  "GET /issue/field — the editing state by default, the read-only state with
   `?mode=read` (which is where cancel lands).

   A read, so GET + text/html (rung a). The three signals are seeded by
   `editors/edit-field` with `data-signals__ifmissing`, so re-opening an editor
   that already holds an in-progress edit keeps it.

   Failure is a read-only render naming what failed, never an open editor: an
   editor seeded from a value bd could not produce would capture a baseline
   that means nothing, and the conflict check would then be theatre."
  [ctx req]
  (let [{:keys [field] :as params} (field-params req)
        {:keys [ws unknown-ws]}    (views/resolve-request ctx req)
        bd                         (:beads/client ctx)
        tgt                        (target params ws)]
    (datastar/html-fragment
     (cond
       (not field)
       (read-state (assoc tgt :field (or (:field params) :title)) nil
                   {:message "That field cannot be edited here."})

       unknown-ws
       (read-state tgt nil {:message (str "Unknown workspace: " unknown-ws)})

       (not (:reachable? ws))
       (read-state tgt nil {:message (str "Workspace unreachable: " (:path ws))})

       :else
       (let [res (client/show-issue bd (:path ws) (:id params))]
         (if-let [parsed (and (:ok? res) (issue/parse-show (:out res)))]
           (let [value (editors/stored-value parsed field)]
             (if (= "read" (:mode params))
               (read-state tgt value {:editable? true})
               (if-let [control (editor-control ctx ws field tgt value)]
                 (editors/edit-field (assoc tgt :baseline value :control control))
                 (read-state tgt value {:editable? true}))))
           (read-state tgt nil
                       {:message (if (= :not-found (:kind res))
                                   (str "No issue " (:id params) " in this workspace.")
                                   (str "Could not read the issue: "
                                        (or (not-empty (str (:stderr res))) (:kind res))))})))))))

;; ---------------------------------------------------------------------------
;; POST /issue/field — commit one editor
;; ---------------------------------------------------------------------------

(defn- validate
  "Monocle's own pre-write checks — the ones with a better message than bd's,
   or that bd does not make at all. nil when the value is acceptable.

   These run BEFORE any write (FR-012, FR-017): a rejected value must never
   reach the tracker, and the user's text must survive the rejection."
  [field value]
  (or
   ;; FR-016g's other half: a single-line field must never STORE a newline.
   ;; The editor collapses pasted text on arrival, so this only fires if that
   ;; was bypassed — and it REJECTS rather than normalising, because silently
   ;; rewriting at write time is the thing FR-016g forbids.
   (when (and (#{:text :open-set} (editors/field-kind field))
              (re-find #"[\n\r]" (str value)))
     "This field is a single line. Remove the line breaks and commit again.")
   (case field
     :title    (when (string/blank? value) "A title cannot be blank.")
     :estimate (when-not (string/blank? value)
                 (let [n (parse-long (string/trim value))]
                   (when (or (nil? n) (neg? n))
                     "An estimate is a whole number of minutes, and cannot be negative.")))
     nil)))

(defn- signals-for
  "The three values this editor posted. Computed from the request's own id and
   field — never parsed out of the signals map (research D2)."
  [signals field id]
  {:pending  (get signals (editors/pending-signal field id))
   :baseline (get signals (editors/baseline-signal field id))
   :dirty    (get signals (editors/dirty-signal field id))})

(defn- clear-signals
  "The signal patch a SUCCESSFUL commit sends: remove this editor's three
   signals and take it out of the dirty roll-up.

   nil removes rather than blanks (JSON Merge Patch), so the next open re-seeds
   from the tracker instead of restoring a stale pending value. `dcount` is
   decremented from the value the client just posted — it rides in the signals
   payload like everything else, so the server does not have to remember it."
  [signals field id]
  (let [was-dirty? (boolean (get signals (editors/dirty-signal field id)))
        dcount     (or (get signals editors/dirty-count-signal) 0)]
    (cond-> {(editors/pending-signal field id)  nil
             (editors/baseline-signal field id) nil
             (editors/dirty-signal field id)    nil}
      was-dirty? (assoc editors/dirty-count-signal
                        (max 0 (dec (if (number? dcount) dcount 0)))))))

(defn- visible-surfaces
  "Which surfaces this page is actually showing this issue on, so a commit
   patches both (FR-011) WITHOUT patching an element that is not there.

   Datastar reports a missing morph target as `PatchElementsNoTargetsFound`.
   The other element in the same event still applies, so blind-patching both
   works — but it logs an error on every successful commit, and a console that
   always has errors in it is a console nobody reads when a real one arrives.

   The signals already carry the answer, and they ride on every request:
     - the panel shows this issue when `gissue` names it;
     - the list exists when the view shell seeded `gpage` — the standalone
       /issue/:id page has no shell and no grid.
   The requesting surface is always included: it asked, so it is there."
  [signals id surface]
  (distinct
   (cons (or surface :panel)
         (cond-> []
           (= (str (get signals "gissue")) (str id)) (conj :panel)
           (contains? signals "gpage")               (conj :list)))))

(defn- commit-outcome
  "Run one field commit and return what to patch: `{:element … :signals …}`.
   Pure decision-making over bd calls — the SSE plumbing is the caller's."
  [ctx ws {:keys [id field resolve]} signals tgt]
  (let [{:keys [pending baseline]} (signals-for signals field id)
        pending  (str pending)
        editing  (fn [state message]
                   {:element (editors/edit-field
                              (assoc tgt :baseline (str baseline) :state state
                                     :message message
                                     :control (editor-control ctx ws field tgt (str baseline))))})
        bd       (:beads/client ctx)
        re-read  (fn [] (let [r (client/show-issue bd (:path ws) id)]
                          (when (:ok? r) (issue/parse-show (:out r)))))]
    (if-let [invalid (validate field pending)]
      (editing :invalid invalid)
      ;; FR-002a: compare what the tracker holds NOW against what this editor
      ;; was seeded with, before writing anything.
      (if-let [current (re-read)]
        (let [stored (editors/stored-value current field)]
          (cond
            ;; "Take the tracker's": abandon the edit, write nothing, and clear
            ;; the signals so a re-open starts from the tracker's value.
            (= "theirs" resolve)
            {:elements (for [surface (visible-surfaces signals id (:surface tgt))]
                         (read-state (assoc tgt :surface surface) stored {:editable? true}))
             :signals  (clear-signals signals field id)}

            (and (not= stored (str baseline)) (not= "mine" resolve))
            {:element (editors/edit-field
                       (assoc tgt :baseline (str baseline) :state :conflict
                              :extra (editors/conflict-block tgt stored)
                              :control (editor-control ctx ws field tgt (str baseline))))}

            :else
            (let [res (client/update-issue! bd (:path ws) id field pending)]
              (case (:outcome res)
                ;; FR-003: what the user sees is READ BACK, never the value
                ;; posted — bd's own write output is the short record and
                ;; cannot re-render anything.
                ;; FR-011: patch every surface SHOWING this issue, because the
                ;; list row and the panel can both display this field and only
                ;; one of them asked.
                :written  (if-let [after (re-read)]
                            {:elements (for [surface (visible-surfaces signals id (:surface tgt))]
                                         (read-state (assoc tgt :surface surface)
                                                     (editors/stored-value after field)
                                                     {:editable? true}))
                             :signals (clear-signals signals field id)}
                            (editing :invalid "Saved, but the issue could not be re-read."))
                :invalid   (editing :invalid (:message res))
                :not-found (editing :invalid (str "No issue " id " in this workspace."))
                (editing :invalid (or (:message res) "The write failed."))))))
        (editing :invalid (str "Could not read " id " to check for concurrent changes."))))))

(defn commit-field
  "POST /issue/field — commit ONE field, over SSE.

   SSE because the response patches the field element AND clears that editor's
   signals together; doing it as two round-trips would let them interleave with
   a concurrent change, and patching the element alone would leave the stale
   pending value to reappear on the next morph.

   Only `:written` (and the deliberate `resolve=theirs` abandon) clears
   signals. Invalid, conflict, failed, and not-found all keep them, so the
   user's text stays on screen and editable (FR-004, SC-004)."
  [ctx req]
  (let [{:keys [field] :as params} (field-params req)
        {:keys [ws unknown-ws]}    (views/resolve-request ctx req)
        signals                    (datastar/read-signals req)
        tgt                        (target params ws)]
    (datastar/sse-response
     req
     (fn [gen]
       (datastar/patch!
        gen
        (->patch
         (cond
           (not field)
           {:element (read-state (assoc tgt :field (or (:field params) :title)) nil
                                 {:message "That field cannot be edited here."})}

          ;; FR-007: a write against a workspace we cannot reach is refused
          ;; with the workspace named, never allowed to look like a success.
           unknown-ws
           {:element (read-state tgt nil {:message (str "Unknown workspace: " unknown-ws)})}

           (not (:reachable? ws))
           {:element (read-state tgt nil
                                 {:message (str "Workspace unreachable: " (:path ws)
                                                " — nothing was written.")})}

           :else
           (commit-outcome ctx ws params signals tgt))))))))

;; ---------------------------------------------------------------------------
;; POST /issue/close — close with a reason (US3)
;; ---------------------------------------------------------------------------

(defn- close-params [req]
  (let [qp (:query-params req)
        p  #(let [v (get qp %)] (when-not (string/blank? v) v))]
    {:id (p "id") :ws (p "ws") :standalone? (= "1" (p "standalone"))}))

(defn close-issue
  "POST /issue/close — close one issue, with the reason the user typed.

   Three elements in ONE response is exactly the case SSE exists for: a
   successful close dismisses `#issue-panel`, refreshes `#issue-grid`, and
   writes `#notice`. Doing that as three GETs would show three separate
   flickers and could interleave with a concurrent change.

   Closing is the ONE write in this feature that re-fetches the list (FR-025),
   and deliberately: every other commit updates in place precisely so the list
   cannot move under the user, but a closed issue left sitting in an
   \"open issues\" list misrepresents what the tracker holds. The refresh
   re-runs the query the ADDRESS describes, so the filters, sort, and page in
   effect before the close are still in effect after it.

   A refusal patches the prompt and nothing else: the reason stays typed, the
   panel is not dismissed, the list is not refreshed, and it is never retried
   with `--force` (FR-028)."
  [ctx req]
  (let [{:keys [id standalone?]} (close-params req)
        {:keys [ws unknown-ws] :as resolved} (views/resolve-request ctx req)
        signals (datastar/read-signals req)
        reason  (str (get signals (editors/close-reason-signal id)))
        tgt     {:id id :ws (:path ws)}
        prompt  (fn [message]
                  {:element (editors/close-prompt tgt message)})]
    (datastar/sse-response
     req
     (fn [gen]
       (datastar/patch!
        gen
        (->patch
         (cond
           unknown-ws     (prompt (str "Unknown workspace: " unknown-ws))
           (not ws)       (prompt "No workspace is selected.")
           ;; FR-007: refused with the workspace named, never made to look
           ;; like a success
           (not (:reachable? ws))
           (prompt (str "Workspace unreachable: " (:path ws) " — nothing was written."))

           :else
           (let [res (client/close-issue! (:beads/client ctx) (:path ws) id reason)]
             (if (not= :written (:outcome res))
               ;; refused or failed: the prompt ONLY (FR-028)
               (prompt (or (:message res) "The close failed."))
               ;; the view state comes from the SIGNALS, which ride on every
               ;; request — the close URL names the issue, not the view
               (let [params (assoc (vs/signal-params signals) :ws (:path ws))]
                 (if standalone?
                   ;; FR-029: no list and no dismissible panel here — the page
                   ;; re-renders in place, showing the closed status, the
                   ;; reason, and the tracker-stamped close date. Same write
                   ;; path; only the set of patched elements differs.
                   {:elements [(:element (views/issue-panel ctx resolved
                                                            (assoc params :issue id)
                                                            :standalone? true))
                               (views/notice {:kind :ok :text (str "Closed " id ".")})]
                    :signals  {(editors/closing-signal id) nil
                               (editors/close-reason-signal id) nil}}
                   ;; FR-024/FR-025/FR-026, in one response. The panel and the
                   ;; grid come from the SAME renderers their GET routes return
                   ;; (Principle V.2) — a second renderer for either drifts
                   ;; silently and the fragment stops matching the page.
                   (let [cleared (assoc params :issue nil)]
                     {:elements [(:element (views/issue-panel ctx resolved cleared))
                                 (list-surface ctx resolved cleared signals)
                                 (views/notice {:kind :ok :text (str "Closed " id ".")})]
                      ;; the address must no longer name the closed issue
                      :signals  {"gissue" ""
                                 (editors/closing-signal id) nil
                                 (editors/close-reason-signal id) nil}}))))))))))))

;; ---------------------------------------------------------------------------
;; POST /issue/create — create in the active workspace (US4)
;; ---------------------------------------------------------------------------

(defn- draft-labels
  "The draft's label SET out of the signals payload. One comma-separated
   string, because that is how bd takes them and how the form carries them;
   this is the only place it is taken apart."
  [signals]
  (some->> (get signals (get editors/create-signals :labels))
           str
           (#(string/split % #","))
           (map string/trim)
           (remove string/blank?)
           distinct
           vec
           not-empty))

(defn- draft
  "The new-issue draft out of the signals payload (data-model §5)."
  [signals]
  (let [s #(some-> (get signals (get editors/create-signals %)) str)]
    {:title       (s :title)
     :type        (s :type)
     :priority    (s :priority)
     :description (s :description)
     :assignee    (s :assignee)
     :labels      (draft-labels signals)}))

(defn- create-form-for
  "The form, with the vocabulary its choosers need and the draft's own labels
   as chips. Rendered on failure too, which is the point: every entered value
   is held in signals, so re-rendering the form does not disturb them (FR-036).

   The two open-set reads are paid HERE and never on a page render (FR-016b):
   every path that reaches this function is an explicit user action — opening
   the form, opening its label editor, adding a label, or a create that
   failed."
  [ctx {:keys [ws pinned]} labels & [message]]
  (let [dir  (:path ws)
        sugg (in-use-values (:beads/client ctx) dir [:assignee :labels])]
    (editors/create-form
     {:types             (client/types (:beads/client ctx) (:ui/state-store ctx) dir)
      :priorities        client/priorities
      :assignees         (:assignee sugg)
      :labels            labels
      :label-suggestions (:labels sugg)
      :pinned            pinned
      :defaults          {:type "task" :priority "2"}
      :message           message})))

(defn create-fragment
  "GET /issue/create — the form itself, re-rendered from the draft in the
   signals. A read, so GET + html.

   It exists for the same reason the panel's `label-editor` does: the form is
   shown by a SIGNAL rather than by a round-trip, so without this route there
   is no moment to pay the suggestion read on. It also re-renders the label
   chips, which is what lets Cancel be a pure signal clear — the chips a
   discarded draft left behind are replaced the next time the form opens."
  [ctx req]
  (let [{:keys [ws] :as resolved} (views/resolve-request ctx req)]
    (datastar/html-fragment
     (when (:reachable? ws)
       (create-form-for ctx resolved (draft-labels (datastar/read-signals req)))))))

(defn create-label-op
  "POST /issue/create/label — add or remove ONE label on the DRAFT.

   Nothing is written to the tracker: the issue does not exist yet. What this
   is for is the arithmetic. A set-valued control never works the next value
   out in the browser (ui-conventions §11), so the new list is computed here,
   patched back as the one signal that holds it, and re-rendered as chips —
   the same round-trip the panel makes, minus the write.

   Adding is idempotent and blank adds nothing, so the only way to reach an
   error state is a workspace that stopped being writable; there is no
   message, because the form the response carries is the whole answer."
  [ctx req]
  (let [{:keys [ws] :as resolved} (views/resolve-request ctx req)
        signals (datastar/read-signals req)
        qp      (:query-params req)
        remove? (= "remove" (get qp "op"))
        current (draft-labels signals)
        ;; `add` reads its value from the editor's pending signal; `remove`
        ;; from the query string, which is where the chip's own value lives —
        ;; the same asymmetry, for the same reason, as the panel's `label-op`
        value   (string/trim (str (if remove?
                                    (get qp "label")
                                    (get signals (:label editors/create-signals)))))
        next'   (cond
                  (string/blank? value) current
                  remove?               (not-empty (vec (remove #{value} current)))
                  :else                 (vec (distinct (conj (vec current) value))))]
    (datastar/sse-response
     req
     (fn [gen]
       (datastar/patch!
        gen
        (->patch
         {;; nothing to re-render when the workspace went away under the
          ;; draft: the create itself refuses, and with a message
          :element (when (:reachable? ws) (create-form-for ctx resolved next'))
          ;; the label set is the server's to state; the add editor is spent
          ;; (the remove control has none). Set to false/"" rather than
          ;; REMOVED — `data-show` reads these signals, and removing one does
          ;; not re-trigger the expression that depends on it.
          :signals (cond-> {(:labels editors/create-signals) (string/join "," next')}
                     (not remove?)
                     (assoc (:label editors/create-signals) ""
                            (:label-open editors/create-signals) false))}))))))

(defn create-issue
  "POST /issue/create — create an issue in the ACTIVE workspace (FR-033).

   On success ONE response closes the dialog, opens the new issue in
   `#issue-panel`, refreshes `#issue-grid`, and writes `#notice`. The notice
   says when the new issue falls outside the filters currently applied
   (FR-035) — without that, a create that lands outside the view looks like it
   did nothing.

   On failure the dialog stays open with every entered value intact (FR-036):
   the values live in signals, so re-rendering the form does not touch them."
  [ctx req]
  (let [{:keys [ws unknown-ws] :as resolved} (views/resolve-request ctx req)
        signals (datastar/read-signals req)
        d       (draft signals)]
    (datastar/sse-response
     req
     (fn [gen]
       (datastar/patch!
        gen
        (->patch
         (cond
           unknown-ws {:element (create-form-for ctx resolved (:labels d)
                                                 (str "Unknown workspace: " unknown-ws))}
           (not ws)   {:element (create-form-for ctx resolved (:labels d)
                                                 "No workspace is selected.")}
           (not (:reachable? ws))
           {:element (create-form-for ctx resolved (:labels d)
                                      (str "Workspace unreachable: " (:path ws)
                                           " — nothing was created."))}

           :else
           (let [res (client/create-issue! (:beads/client ctx) (:path ws) d)]
             (if (not= :written (:outcome res))
               {:element (create-form-for ctx resolved (:labels d)
                                          (or (:message res) "The create failed."))}
               (let [id     (:id (issue/parse-write (:out res)))
                     params (assoc (vs/signal-params signals) :ws (:path ws) :issue id)
                     grid   (list-surface ctx resolved params signals)
                     ;; FR-035: did the new issue actually land in the view?
                     ;; The rendered grid is the authority — re-deriving the
                     ;; filter predicate here would be a second implementation
                     ;; that can disagree with the one the user is looking at.
                     ;;
                     ;; Matched on the ROW's own element id, not on the bare
                     ;; issue id: the id also appears in the grid's data-query
                     ;; (the address carries the open issue), so a bare
                     ;; substring test says "visible" for every create.
                     shown? (string/includes? (str (h/html grid))
                                              (editors/field-element-id :title id :list))]
                 {:elements [(:element (views/issue-panel ctx resolved params))
                             grid
                             (views/notice
                              {:kind (if shown? :ok :warn)
                               :text (if shown?
                                       (str "Created " id ".")
                                       (str "Created " id
                                            " — it is open in the panel, but the filters"
                                            " currently applied do not show it in the list."))})]
                  ;; the dialog closes and the draft is spent; the address now
                  ;; names the new issue
                  :signals (merge {"gissue" id
                                   (:open editors/create-signals)  false
                                   (:title editors/create-signals) ""
                                   (:description editors/create-signals) ""
                                   (:assignee editors/create-signals) ""
                                   (:labels editors/create-signals) ""
                                   (:label editors/create-signals) ""
                                   (:label-open editors/create-signals) false})}))))))))))

;; ---------------------------------------------------------------------------
;; POST /issue/label — add or remove ONE label (US5)
;; ---------------------------------------------------------------------------

(defn label-editor
  "GET /issue/label — open the add-label editor, with the labels already in use
   offered as suggestions.

   A read, so GET + html. It exists at all because FR-016b pays the suggestion
   read on the EDITOR OPEN and nowhere else: rendering the panel must not cost
   a workspace-wide read, and the add editor is shown by a signal rather than
   by a round-trip, so without this route there would be no moment to pay it
   on. The affordance sets the signal AND fetches this, so the editor appears
   at once and its suggestions fill in behind it (FR-016c — it is usable
   either way)."
  [ctx req]
  (let [qp   (:query-params req)
        id   (get qp "id")
        {:keys [ws pinned]} (views/resolve-request ctx req)
        bd   (:beads/client ctx)
        res  (client/show-issue bd (:path ws) id)]
    (datastar/html-fragment
     (editors/label-block {:id id :ws (:path ws)}
                          (when (:ok? res) (:labels (issue/parse-show (:out res))))
                          {:editable?   (boolean (:reachable? ws))
                           :pinned      pinned
                           :suggestions (suggestions-for bd (:path ws) :labels)}))))

(defn label-op
  "POST /issue/label — add or remove exactly one label.

   The two operations take their value from different places, and the
   asymmetry is the affordance rather than an oversight: `add` has an open-set
   editor with a pending signal to read, while `remove` is a per-chip control
   with nothing open, so it carries the exact label text in a URL-ENCODED
   query param.

   **No baseline, no conflict check.** Labels are a SET operation, not a value
   replacement, so FR-002a exempts them explicitly — and bd makes adding
   idempotent, so FR-043 costs nothing here.

   The response re-renders the label block from a fresh `bd show --long`
   (FR-045): the short write record omits labels entirely, and the user must
   never be shown a label the tracker no longer holds.

   Removal requires the confirmation to have been given client-side (FR-038);
   the server writes what it is asked to write."
  [ctx req]
  (let [qp      (:query-params req)
        p       #(let [v (get qp %)] (when-not (string/blank? v) v))
        id      (p "id")
        op      (p "op")
        {:keys [ws unknown-ws pinned]} (views/resolve-request ctx req)
        signals (datastar/read-signals req)
        bd      (:beads/client ctx)
        tgt     {:id id :ws (:path ws)}
        ;; `add` reads its value from the editor's pending signal; `remove`
        ;; from the query string, which is where the chip's own value lives
        value   (if (= "remove" op)
                  (p "label")
                  (some-> (get signals (editors/label-add-signal id)) str))
        block   (fn [labels message]
                  {:element (editors/label-block tgt labels
                                                 {:editable? (boolean (:reachable? ws))
                                                  :pinned    pinned
                                                  :message   message})})
        current (fn [] (let [r (client/show-issue bd (:path ws) id)]
                         (when (:ok? r) (:labels (issue/parse-show (:out r))))))]
    (datastar/sse-response
     req
     (fn [gen]
       (datastar/patch!
        gen
        (->patch
         (cond
           unknown-ws (block nil (str "Unknown workspace: " unknown-ws))
           (not (:reachable? ws))
           (block nil (str "Workspace unreachable: " (:path ws) " — nothing was written."))
           (not (#{"add" "remove"} op)) (block (current) "Unknown label operation.")

           :else
           (let [res (if (= "add" op)
                       (client/add-label! bd (:path ws) id value)
                       (client/remove-label! bd (:path ws) id value))]
             (if (= :written (:outcome res))
               ;; FR-045: from the tracker's CURRENT labels, never from what we
               ;; think we just wrote
               {:element (:element (block (current) nil))
                ;; The add editor is spent (the remove control had none).
                ;; Set to false/"" rather than REMOVED: the label block's
                ;; `data-show` reads these signals, and removing one does not
                ;; re-trigger the expression that depends on it — the editor
                ;; then stays open after a successful add. (A field editor can
                ;; be removed instead, because its read-only state references
                ;; no signal at all.)
                :signals (when (= "add" op)
                           {(editors/label-add-signal id)  ""
                            (editors/label-open-signal id) false})}
               (block (current) (or (:message res) "The label change failed.")))))))))))

;; ---------------------------------------------------------------------------
;; POST /issue/comment — append ONE comment
;; ---------------------------------------------------------------------------

(defn comment-add
  "POST /issue/comment — append the drafted comment to the issue's log.

   Structurally the label ADD with two things taken away and one added.

   Taken away: there is **no baseline and no conflict check**, and here that is
   not an exemption but an impossibility — a comment replaces no stored value,
   so there is nothing for a CAS to compare. And there is no matching remove:
   bd's comment vocabulary is `add` alone.

   Added: the re-read is doing real work rather than merely being honest. The
   label block re-reads so the user is never shown a label the tracker no
   longer holds; the comment log re-reads because it is the one surface where a
   SECOND author's writes belong, and they arrive on this response or not until
   the next panel open.

   Only a successful add clears the draft: every refusal patches the block with
   the message and leaves the text in the box, which is SC-004 applied to the
   longest thing a user types on this page."
  [ctx req]
  (let [qp      (:query-params req)
        id      (let [v (get qp "id")] (when-not (string/blank? v) v))
        {:keys [ws unknown-ws]} (views/resolve-request ctx req)
        signals (datastar/read-signals req)
        bd      (:beads/client ctx)
        tgt     {:id id :ws (:path ws)}
        text    (some-> (get signals (editors/comment-draft-signal id)) str)
        block   (fn [comments message]
                  {:element (panel/comment-block
                             tgt comments
                             {:editable? (boolean (:reachable? ws)) :message message})})
        current (fn [] (let [r (client/show-issue bd (:path ws) id)]
                         (when (:ok? r) (:comments (issue/parse-show (:out r))))))]
    (datastar/sse-response
     req
     (fn [gen]
       (datastar/patch!
        gen
        (->patch
         (cond
           unknown-ws (block nil (str "Unknown workspace: " unknown-ws))

           (not (:reachable? ws))
           (block nil (str "Workspace unreachable: " (:path ws) " — nothing was written."))

           :else
           (let [res (client/add-comment! bd (:path ws) id text)]
             (if (= :written (:outcome res))
               ;; from the tracker's CURRENT log, never from what we just sent:
               ;; that is what puts someone else's comment on screen too
               (assoc (block (current) nil)
                      ;; the draft is spent. Set to ""/false rather than
                      ;; REMOVED: the editor's `data-show` reads these, and a
                      ;; removed signal does not re-trigger the expression that
                      ;; depends on it — the box would stay open, holding the
                      ;; comment that was just filed.
                      :signals {(editors/comment-draft-signal id) ""
                                (editors/comment-open-signal id)  false})
               (block (current) (or (:message res) "The comment was not added.")))))))))))
