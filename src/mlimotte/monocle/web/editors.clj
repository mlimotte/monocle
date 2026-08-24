(ns mlimotte.monocle.web.editors
  "Click-to-edit rendering: the signal naming scheme, the field classification
   that decides which control a field gets, and the ONE function that stamps a
   field's morph target in every one of its four states. See
   docs/ui-conventions.md §10, which this namespace implements.

   **Rendering only. This namespace knows nothing about bd** — no argv, no
   process, no issue reads. That is what makes every editor unit-testable with
   nothing running (`web/writes.clj` owns the transport and the re-read).

   Three things are load-bearing and easy to get wrong:

   1. **Signal names encode the issue id as HEX** (002 research D1). Beads ids
      contain `-` and `.`, and `$monocle-4jc` is SUBTRACTION in a Datastar
      expression, not a signal reference. A `[^a-z0-9] → _` sanitiser collides
      (`a-b` and `a.b` both become `a_b`), and bd's id prefix is user
      configurable, so that collision is reachable rather than theoretical.
      Names are generated HERE and never reconstructed in JS glue.

   2. **Pending and baseline are seeded with `data-signals__ifmissing`, never
      plain `data-signals`** (Principle V.5 as read in docs/decisions.md
      2026-08-15). Plain `data-signals` re-applies on every morph and the
      user's in-progress edit silently reverts.

   3. **A generated Datastar expression is JavaScript** (Principle VI). Ids
      reach one only URL-encoded inside a `@get`/`@post` URL; signal seeds go
      through cheshire; **user-authored text never enters an expression at
      all** — an editor references its signal, it does not interpolate its
      value."
  (:require [cheshire.core :as cheshire]
            [clojure.string :as string]
            [mlimotte.monocle.web.labels :as labels])
  (:import (java.net URLEncoder)))

(defn- enc [s] (URLEncoder/encode (str s) "UTF-8"))

;; ---------------------------------------------------------------------------
;; Routes these expressions point at (contracts/http-routes.md)
;; ---------------------------------------------------------------------------

(def field-route
  "`GET` opens or closes an editor, `POST` commits it. Named here because this
   namespace generates every expression that targets it."
  "/issue/field")

;; ---------------------------------------------------------------------------
;; Signal naming (research D1)
;; ---------------------------------------------------------------------------

(defn hex-id
  "Lowercase hex of `id`'s UTF-8 bytes — an unambiguous, collision-free,
   identifier-safe encoding of a Beads id for use in a signal name.

   Costs ~2× the id length: `monocle-4jc` → 22 hex characters, so a
   three-signal editor is ≈200 bytes of query string. That is the bound
   FR-048 requires be stated, and it is bounded by what a person has actually
   opened — editor signals are NEVER seeded on render."
  [id]
  (->> (.getBytes (str id) "UTF-8")
       (map #(format "%02x" %))
       string/join))

(defn signal-name
  "`<prefix>_<field>_<hex(id)>`. The only place a per-editor signal name is
   built; nothing else may assemble one, and JS glue must never reconstruct
   one (ui-conventions §2)."
  [prefix field id]
  (str prefix "_" (name field) "_" (hex-id id)))

(defn pending-signal
  "What the user has typed."
  [field id] (signal-name "ed" field id))

(defn baseline-signal
  "The stored value at the moment the editor opened — the CAS value FR-002a
   compares against, not merely a dirty marker."
  [field id] (signal-name "or" field id))

(defn dirty-signal
  "pending ≠ baseline. Per editor; `dcount` is the page-wide roll-up."
  [field id] (signal-name "pd" field id))

(def dirty-count-signal
  "The page-wide count of dirty editors. ONE signal of fixed size — it does not
   grow with the data, so Principle IV.2's bound is untouched. It drives the
   in-page navigation guards and the `beforeunload` listener (FR-008)."
  "dcount")

(def surfaces
  "Where a field can be rendered. The list row and the detail panel can show
   the SAME field of the SAME issue at once, and two elements cannot share an
   id — Datastar morphs by `getElementById`, which returns only the first, so
   one of the two would silently stop updating. A committed value therefore
   patches both surfaces (FR-011), which is only possible because they are
   addressable apart.

   The three SIGNALS stay surface-independent, and deliberately: two editors
   open on one field are one edit, so they mirror each other and count once
   toward `dcount`."
  [:list :panel])

(defn field-element-id
  "The `#fld-<surface>-<field>-<hex(id)>` morph target. A fragment whose
   top-level element carries a different id silently no-ops (ui-conventions
   §3), which is why this is computed and never typed."
  ([field id] (field-element-id field id :panel))
  ([field id surface]
   (str "fld-" (name (or surface :panel)) "-" (name field) "-" (hex-id id))))

;; ---------------------------------------------------------------------------
;; Field classification (data-model.md §1)
;; ---------------------------------------------------------------------------

(def fields
  "Every EDITABLE issue field and the control it gets. The write flag is NOT
   here — that belongs to `beads.client/write-flags`, at the bd boundary. The
   two tables must cover exactly the same fields; a test asserts it, so a field
   added to one and not the other fails rather than rendering an editor that
   cannot save.

   `:kind` selects the control:
     :text      single-line, commits on Enter or its commit control
     :choice    closed set — choosing IS the commit (FR-013)
     :open-set  suggestions offered, a new value still accepted (FR-016a)
     :number    whole number of minutes
     :longform  multi-line, monospaced, commits only explicitly (FR-015)

   `:issue-key` is where the field's stored value lives in a parsed issue map,
   named because two of them differ from the field name and a commit compares
   its baseline against exactly this value."
  {:title       {:label "Title"               :kind :text}
   :status      {:label "Status"              :kind :choice}
   :type        {:label "Type"                :kind :choice}
   :priority    {:label "Priority"            :kind :choice}
   :assignee    {:label "Assignee"            :kind :open-set}
   :estimate    {:label "Estimate"            :kind :number :issue-key :estimated-minutes}
   :description {:label "Description"         :kind :longform}
   :design      {:label "Design"              :kind :longform}
   :acceptance  {:label "Acceptance criteria" :kind :longform}
   :notes       {:label "Notes"               :kind :longform}})

(def read-only-fields
  "Never editable, each with the reason — because \"there is no editor for
   this\" and \"we forgot this\" look identical in a UI.

   **This is the SC-007 register**: every field bd will accept a value for
   appears either here or in `fields`. Audited against `bd update --help` and
   `bd create --help` on 2026-08-15 (bd 1.0.3); the entries marked
   \"not surfaced\" are fields bd stores and reports but that Monocle does not
   display at all — they are tracker plumbing rather than issue content, and
   Out of Scope's \"any tracker field the Requirements section does not name\"
   is what licenses that. They are listed rather than omitted so the next
   audit starts from a complete picture."
  {:id               "the tracker assigns it"
   :created-at       "tracker-stamped"
   :updated-at       "tracker-stamped"
   :started-at       "tracker-stamped"
   :closed-at        "tracker-stamped"
   :due              "out of scope"
   :defer            "out of scope"
   :created-by       "tracker-stamped"
   :owner            "bd exposes no --owner flag"
   :close-reason     "set at close time, and bd offers no way to amend it"
   :comment-count    "derived"
   :dependency-count "derived"
   :dependent-count  "derived"
   :parent           "out of scope"
   :dependencies     "out of scope"
   :dependents       "out of scope"
   :comments         "out of scope"
   ;; found by the SC-007 audit (monocle-n9e.8.2), not surfaced:
   :spec-id          "not surfaced — tracker plumbing, out of scope"
   :external-ref     "not surfaced — tracker plumbing, out of scope"
   :metadata         "not surfaced — arbitrary key/value, out of scope"
   :ephemeral        "not surfaced — an issue LIFETIME flag, not issue content"
   :no-history       "not surfaced — a Dolt history flag, not issue content"})

(defn editable?
  "True when `field` has an editor. Every route checks this — no request may
   name a field the data model does not (FR-018/FR-019)."
  [field]
  (contains? fields (keyword field)))

(defn field-kind [field] (get-in fields [(keyword field) :kind]))

(defn field-label [field] (get-in fields [(keyword field) :label] (name field)))

(defn stored-value
  "The field's current value out of a parsed issue map, as a string — which is
   the form the baseline comparison and every control need. Absent is \"\",
   never \"null\": bd omits empty fields entirely, and a UI that shows the
   word null for one has already lost."
  [issue field]
  (let [k (get-in fields [(keyword field) :issue-key] (keyword field))]
    (str (get issue k ""))))

;; ---------------------------------------------------------------------------
;; Generated expressions. Every one of these is JAVASCRIPT (Principle VI).
;; ---------------------------------------------------------------------------

(defn field-url
  "`/issue/field?id=…&field=…&ws=…`, every value URL-encoded. `extra` appends
   further already-safe `k=v` pairs (e.g. `mode=read`)."
  [{:keys [id field ws surface]} & extra]
  (str field-route "?id=" (enc id) "&field=" (enc (name field)) "&ws=" (enc ws)
       "&surface=" (enc (name (or surface :panel)))
       (apply str (map #(str "&" %) extra))))

(defn open-js
  "Open the editor: a plain read (rung a) that morphs the field shell into its
   editing state."
  [target]
  (str "@get('" (field-url target) "')"))

(defn read-js
  "Re-fetch the field's READ-ONLY state. The stored value has to come from the
   server — rendering it from the baseline signal would be data derivation on
   the client, which Principle III forbids."
  [target]
  (str "@get('" (field-url target "mode=read") "')"))

(defn commit-js
  "Commit this one editor. SSE, because the response patches the field element
   AND clears that editor's signals together (ui-conventions §4/§10).

   `extra` appends already-safe query pairs — `resolve=mine` (commit over a
   detected conflict) and `resolve=theirs` (abandon the edit and adopt the
   tracker's value) are the conflict block's two ways out."
  [target & extra]
  (str "@post('" (apply field-url target extra) "')"))

(defn- dirty-js
  "Recompute this editor's dirty flag and keep `dcount` in step. UI-state
   bookkeeping over signals the SERVER named, which is what rung (d) is for —
   no domain value is computed here, only compared.

   Dirty is pending ≠ BASELINE, not \"has been typed in\", so an edit typed and
   then hand-reverted counts as clean and does not trip the unsaved guard."
  [field id]
  (let [p (pending-signal field id)
        b (baseline-signal field id)
        d (dirty-signal field id)]
    (str "{let _d=($" p "!==$" b ");"
         "if(_d!==!!$" d "){$" d "=_d;$" dirty-count-signal
         "=Math.max(0,($" dirty-count-signal "||0)+(_d?1:-1))}}")))

(defn- undirty-js
  "Drop this editor out of the dirty roll-up — used by cancel, which abandons
   the edit without writing. A commit clears the signals from the server
   instead (only the SSE response knows the write succeeded)."
  [field id]
  (let [d (dirty-signal field id)]
    (str "if($" d "){$" d "=false;$" dirty-count-signal
         "=Math.max(0,($" dirty-count-signal "||0)-1)}")))

(defn cancel-js
  "Cancel: restore the pending value to the baseline, leave the dirty roll-up
   consistent, and re-read the field's read-only state. Writes nothing (FR-006).

   The signals are RESET rather than removed — a Datastar expression has no way
   to delete one. So re-opening this editor later re-uses the baseline captured
   at the FIRST open, since `__ifmissing` will not overwrite a signal that
   exists. That is safe rather than merely tolerable: if the tracker's value
   moved in the meantime, the commit's baseline comparison refuses the write
   and shows both values (FR-002a) — which is exactly the situation the
   comparison exists to catch."
  [{:keys [field id] :as target}]
  (str "$" (pending-signal field id) "=$" (baseline-signal field id) ";"
       (undirty-js field id) ";"
       (read-js target)))

(defn guarded-js
  "Wrap an in-page navigation in the unsaved-edit warning (FR-008). Declarative
   on purpose — only the `beforeunload` half needs real JS, because browsers
   require `preventDefault` from a genuine listener (docs/decisions.md
   2026-08-15). `confirm()` over a server-named signal is UI bookkeeping, which
   Principle IV.4 permits; the message is a server-computed literal and no
   user text enters it.

   `on-cancel` runs when the user declines, BEFORE the abort — a control that
   already moved (a `<select>` that navigates on change) has to be put back, or
   declining leaves it showing a workspace the page is not in."
  ([action] (guarded-js action nil))
  ([action on-cancel]
   (str "if(($" dirty-count-signal "||0)>0){"
        "if(!confirm(" (cheshire/generate-string
                        "You have unsaved edits on this page. Discard them?")
        ")){" (str on-cancel) "return}};"
        action)))

;; ---------------------------------------------------------------------------
;; The field shell — ONE stamp, four states
;; ---------------------------------------------------------------------------

(defn field-shell
  "The `#fld-<field>-<hex(id)>` morph target. **Every state goes through here**
   — read-only, editing, invalid, and conflict — because a state renderer that
   hand-copies the stamp is how the least-often-seen state ends up with the
   wrong id and silently stops updating (ui-conventions §3).

   `state` is :read | :edit | :invalid | :conflict and becomes a class hook, so
   state-dependent styling is CSS rather than an inline style (Principle VII).
   `attrs` merges into the element — the editing states' signal seed rides
   there rather than as a second attribute map, which hiccup would render as
   content."
  [{:keys [field id surface state class attrs]} & body]
  (into [:div (merge {:id    (field-element-id field id surface)
                      :class (cond-> (str "field field-" (name state))
                               class (str " " class))}
                     attrs)]
        body))

(defn read-body
  "How a field's stored value is DISPLAYED when it is not being edited.

   One function, because there are two callers — the panel's first render and
   the re-render an SSE commit patches back — and if they disagree, a
   long-form field silently loses its line structure the moment it is edited,
   which is precisely the case a reader would never think to check.

   Long-form text keeps 001's `<pre>` so the author's line structure survives
   and renders as text, never as markup (FR-030/FR-009). nil for an empty
   value: an absent field shows nothing, not an empty box."
  [field value]
  (when (seq (str value))
    (if (= :longform (field-kind field))
      [:pre.longform (str value)]
      (str value))))

(defn- edit-affordance
  "The pencil. `reveal?` keeps it out of the way in the dense list, where it
   appears on row hover OR keyboard focus — never hover alone, which cannot be
   reached from the keyboard at all (FR-010a). CSS reserves its space so the
   row does not reflow as it appears (FR-010b)."
  [target reveal? label]
  [:button {:type  "button"
            :class (cond-> "field-edit" reveal? (str " field-edit-reveal"))
            :title (str "Edit " label)
            :aria-label (str "Edit " label)
            "data-indicator:fetching" ""
            "data-on:click" (str "evt.preventDefault();evt.stopPropagation();"
                                 (open-js target))}
   "✎"])

(defn read-field
  "State 1 — the stored value, with the edit affordance when editing is offered
   at all. `editable?` is false on a render of an unreachable workspace, where
   no write affordance may appear (FR-007).

   `body` (optional) replaces the plain value, so a caller can render the field
   its own way (the list's title cell is a link, the panel's long-form fields
   are <pre>) without duplicating the stamp."
  [{:keys [field id value editable? reveal?] :as target} & body]
  (let [label (field-label field)]
    (field-shell
     (assoc target :state :read)
     ;; `remove nil?` matters: a caller passing an optional body passes ONE nil,
     ;; and `(seq '(nil))` is truthy — which would render an empty value while
     ;; looking correct in the source.
     [:span.field-value (or (seq (remove nil? body)) (read-body field value))]
     (when editable? (edit-affordance target reveal? label)))))

(defn- message-block
  "What went wrong, beside the still-open editor. Server-authored text through
   hiccup, so it renders as text (FR-009)."
  [kind text]
  (when text
    [:p {:class (str "field-message field-message-" (name kind))} text]))

(defn edit-field
  "States 2–4 — the editor itself. `message` (with `state` :invalid or :failed)
   renders beside it; `extra` is anything the state adds above the control (the
   conflict block).

   The three signals are seeded together with **`data-signals__ifmissing`**, so
   re-opening an editor that already holds an in-progress edit keeps it, and so
   the seed cannot reset the user's text. Plain `data-signals` here is
   prohibited (Principle V.5).

   `baseline` is the value the editor was seeded with — the CAS value. It is
   NOT re-seeded on a re-render for the same reason: `__ifmissing` leaves the
   original baseline in place, which is what makes the comparison meaningful."
  [{:keys [field id baseline state message message-kind control extra] :as target}]
  (let [p (pending-signal field id)
        b (baseline-signal field id)
        d (dirty-signal field id)]
    (field-shell
     (assoc target
            :state (or state :edit)
            :attrs {:data-signals__ifmissing
                    ;; through cheshire, never string concatenation — this
                    ;; attribute is parsed as a JS object literal (Principle VI)
                    (cheshire/generate-string
                     {p (str baseline) b (str baseline) d false})
                    ;; An open editor swallows clicks. In a list row EVERY
                    ;; enclosing click is the row's "open this issue" action,
                    ;; so without this, clicking into the input or onto ✓
                    ;; ALSO activates the row — which, with a dirty editor,
                    ;; puts a modal confirm() in front of the user in the
                    ;; middle of saving. The read-only state deliberately does
                    ;; NOT stop propagation: there, clicking the title IS
                    ;; "open this issue".
                    "data-on:click" "evt.stopPropagation()"})
     extra
     [:div.field-editor control]
     (message-block (or message-kind :invalid) message))))

(defn dirty-attrs
  "Attributes every editor control carries: bind the value to the pending
   signal and keep the dirty roll-up in step on each keystroke.

   The signal is set EXPLICITLY from the event rather than relying on
   `data-bind`'s listener firing first — the same ordering trap the grid's
   filter selects document.

   `extra-js` runs FIRST, before the signal is read off the event, so a
   normaliser (`collapse-js`) can rewrite the control's value and have the
   signal, the dirty flag, and what is on screen all agree."
  [field id & [extra-js]]
  {:data-bind (pending-signal field id)
   "data-on:input" (str (str extra-js)
                        "$" (pending-signal field id) "=evt.target.value;"
                        (dirty-js field id))})

(defn commit-controls
  "Commit and cancel, for the editors where committing is a separate act
   (everything but a closed-set chooser, where the choice IS the commit —
   FR-005)."
  [target]
  [:span.field-actions
   [:button.field-commit {:type "button" :title "Save"
                          "data-indicator:fetching" ""
                          "data-on:click" (commit-js target)} "✓"]
   [:button.field-cancel {:type "button" :title "Cancel"
                          "data-indicator:fetching" ""
                          "data-on:click" (cancel-js target)} "✕"]])

(defn conflict-block
  "State 4 — the field moved in the tracker after this editor opened (FR-002a).

   Shows BOTH values and offers both ways out; nothing is written until the
   user picks one, and a refused write is **never** retried automatically
   (FR-002b). The user's text survives either choice until they choose.

   Neither value is interpolated into an expression: the tracker's goes through
   hiccup as text, and the user's is rendered by `data-text` from the pending
   signal. `resolve=mine` and `resolve=theirs` carry the decision instead —
   there is no path here that puts stored text into JavaScript.

   The wording is deliberately not a promise. The tracker offers no
   compare-and-set, so this narrows the window rather than closing it: a change
   landing between the comparison and the write still wins by arriving last."
  [{:keys [field id] :as target} stored]
  [:div.field-conflict-block
   [:p [:strong (field-label field) " changed in the tracker"]
    " since you started editing, so nothing was written."]
   [:dl
    [:dt "Now in the tracker"]
    [:dd [:pre (str stored)]]
    [:dt "Your edit"]
    ;; `data-text` takes an EXPRESSION, so the signal needs its `$` — a bare
    ;; name evaluates to an undefined identifier and renders EMPTY, which is
    ;; the one thing this block must never do: it would show the user their
    ;; work had vanished at the exact moment it is being protected.
    [:dd [:pre {:data-text (str "$" (pending-signal field id))}]]]
   [:div.field-conflict-actions
    [:button.field-conflict-mine
     {:type "button" "data-indicator:fetching" ""
      :title "Write your value over the tracker's"
      "data-on:click" (commit-js target "resolve=mine")}
     "Keep mine"]
    [:button.field-conflict-theirs
     {:type "button" "data-indicator:fetching" ""
      :title "Discard your edit and keep the tracker's value"
      "data-on:click" (commit-js target "resolve=theirs")}
     "Take the tracker's"]]
   [:p.muted "Checking before writing narrows this window; it cannot close it. "
    "A change landing between the check and the write still wins by arriving last."]])

(def collapse-js
  "FR-016g. A single-line editor that RECEIVES multi-line text — a paste of a
   terminal-wrapped sentence, a paragraph out of an editor — collapses the
   newlines and whitespace runs to single spaces **in the editor, as the text
   arrives**, and leaves the result on screen for the user to inspect, edit, or
   abandon.

   Not a truncation at the first newline (that drops words), and not a
   normalisation at write time (that stores a value the user never saw, which
   is exactly the silent mangling this forbids).

   It fires only when a line break or tab is actually present, so typing two
   spaces on purpose still works — the collapse is for text that ARRIVED that
   way, not for every keystroke. `evt.target.value` is set as well as the
   signal so the change is visible immediately rather than after the next
   morph."
  (str "if(/[\\n\\r\\t]/.test(evt.target.value)){"
       "evt.target.value=evt.target.value.replace(/\\s+/g,' ').trim();}"))

(defn- text-input
  "Single-line editor (FR-016): commits on Enter as well as its commit control.
   Escape cancels, which is the affordance a keyboard user reaches for first.
   Multi-line text pasted in is collapsed on arrival (`collapse-js`)."
  [{:keys [field id] :as target}]
  [:input.field-input
   (merge (dirty-attrs field id collapse-js)
          {:type "text"
           :autocomplete "off"
           ;; autofocus so the pencil's round-trip lands with the caret in the
           ;; field — three interactions total (SC-001)
           :autofocus true
           "data-on:keydown"
           (str "if(evt.key==='Enter'){evt.preventDefault();" (commit-js target) "}"
                "else if(evt.key==='Escape'){evt.preventDefault();" (cancel-js target) "}")})])

(def closed-status
  "The one status the status editor never offers (FR-027). Filtered in exactly
   ONE place so the omission cannot drift.

   Not fussiness: `bd update --status closed` records NO close reason at all
   (research M4), so leaving `closed` in the chooser would make FR-022
   unenforceable BY CONSTRUCTION rather than merely unenforced. An issue enters
   the closed state through the control that asks why, and leaves it through
   this editor, which offers every non-closed value (FR-030)."
  "closed")

(defn status-options
  "The status chooser's values: the tracker's vocabulary minus `closed`."
  [statuses]
  (remove #{closed-status} statuses))

(defn- choice-control
  "Closed-set chooser (FR-013). **Choosing IS the commit** — there is no
   separate confirm step, which is what makes the status field a quick edit.

   It therefore holds no uncommitted value, so it needs no commit button and
   its \"cancel\" is choosing the original value again (FR-006); a cancel
   control is still offered so an editor opened by accident closes without a
   write.

   The chosen value is read off the event into the pending signal and the
   commit posted in the same expression — nothing is derived on the client."
  [{:keys [field id] :as target} options current]
  (list
   (into [:select.field-select
          {:data-bind (pending-signal field id)
           "data-indicator:fetching" ""
           "data-on:change" (str "$" (pending-signal field id) "=evt.target.value;"
                                 (commit-js target))}]
         (for [[v label] options]
           [:option (cond-> {:value v}
                      (= (str v) (str current)) (assoc :selected true))
            label]))
   [:span.field-actions
    [:button.field-cancel {:type "button" :title "Cancel"
                           "data-indicator:fetching" ""
                           "data-on:click" (cancel-js target)} "✕"]]))

(defn- number-control
  "Whole number of minutes (FR-017). `inputmode`/`step` are affordances, not
   validation — the server rejects a bad value with its own message, because a
   browser's own is neither ours to word nor guaranteed to appear.
   Clearable: an empty field is a legitimate value here."
  [{:keys [field id] :as target}]
  (list
   [:input.field-input
    (merge (dirty-attrs field id)
           {:type "number" :min 0 :step 1 :inputmode "numeric"
            :autocomplete "off" :autofocus true
            :placeholder "minutes"
            "data-on:keydown"
            (str "if(evt.key==='Enter'){evt.preventDefault();" (commit-js target) "}"
                 "else if(evt.key==='Escape'){evt.preventDefault();" (cancel-js target) "}")})]
   (commit-controls target)))

(defn- longform-control
  "Multi-line, monospaced (FR-015). The opposite of the single-line editor in
   two ways that matter: **Enter inserts a newline** rather than committing —
   so it commits only through its explicit affordance — and pasted text is
   NEVER collapsed, since line structure is the point. Escape still cancels.

   Sizing and scrolling are CSS (`.field-textarea`): the editor must stay
   usable on very long text rather than growing without bound."
  [{:keys [field id] :as target} value]
  (list
   [:textarea.field-textarea
    (merge (dirty-attrs field id)
           {:rows 12 :spellcheck "false" :autofocus true
            "data-on:keydown"
            (str "if(evt.key==='Escape'){evt.preventDefault();" (cancel-js target) "}")})
    ;; seeded as CONTENT: a textarea's value is its text node, and the stored
    ;; line breaks have to survive into the control verbatim
    (str value)]
   (commit-controls target)))

(defn- open-set-control
  "Open set (FR-016a): the values already in use are offered as CONVENIENCE,
   and a value that is not among them is still accepted — a tracker gains new
   assignees, and rejecting an unseen name would make the field unusable the
   first time anyone new picks up work.

   A native `<datalist>` is the whole mechanism (ladder rung b): it suggests
   without constraining, and it degrades to a plain text field when the
   suggestion list could not be produced (FR-016c) — a convenience must not
   become a precondition for editing. Clearable, like the field it edits."
  [{:keys [field id] :as target} suggestions]
  (let [list-id (str "sug-" (field-element-id field id (:surface target)))]
    (list
     [:input.field-input
      (merge (dirty-attrs field id collapse-js)
             {:type "text" :autocomplete "off" :autofocus true
              :list (when (seq suggestions) list-id)
              "data-on:keydown"
              (str "if(evt.key==='Enter'){evt.preventDefault();" (commit-js target) "}"
                   "else if(evt.key==='Escape'){evt.preventDefault();" (cancel-js target) "}")})]
     (when (seq suggestions)
       (into [:datalist {:id list-id}] (for [s suggestions] [:option {:value s}])))
     (commit-controls target))))

(defn control-for
  "The whole control for a field's `kind`: the input plus whatever affordances
   that kind needs. A closed-set chooser gets no commit button — choosing IS
   the commit (FR-005) — while every other kind commits explicitly, so the
   pairing belongs here rather than at each call site, where forgetting it
   produces an editor with no way out but Escape.

   `opts` carries what a kind needs from outside: `:options` for a chooser,
   `:suggestions` for an open set, `:value` to seed a textarea's content.

   nil for an unknown kind; the caller then renders read-only rather than an
   editor that cannot be typed into."
  ([kind target] (control-for kind target {}))
  ([kind target {:keys [options suggestions value]}]
   (case kind
     :text     (list (text-input target) (commit-controls target))
     :choice   (choice-control target options value)
     :number   (number-control target)
     :longform (longform-control target value)
     :open-set (open-set-control target suggestions)
     nil)))

;; ---------------------------------------------------------------------------
;; Closing — a whole-issue action, not a field commit (US3)
;; ---------------------------------------------------------------------------

(def close-route "/issue/close")

(defn closing-signal
  "Whether the close prompt is open for this issue."
  [id] (str "cl_" (hex-id id)))

(defn close-reason-signal
  "The reason typed into the prompt. Deliberately NOT part of `dcount`:
   abandoning the prompt leaves the issue untouched, and the reason is not a
   pending edit that gets saved later."
  [id] (str "cr_" (hex-id id)))

(defn close-element-id
  "The `#close-<hex(id)>` morph target — the prompt, which a refused close
   patches on its own while leaving the panel and the list alone (FR-028)."
  [id] (str "close-" (hex-id id)))

(defn close-url
  "`standalone?` tells the handler there is no list and no dismissible panel to
   patch (FR-029) — the same write path, a different set of patched elements."
  [{:keys [id ws standalone?]}]
  (str close-route "?id=" (enc id) "&ws=" (enc ws)
       (when standalone? "&standalone=1")))

(defn close-control
  "The close control, beside the status field (FR-020). Offered ONLY for an
   issue that is not closed; a closed one shows its stored reason instead.

   Activating it opens the prompt and writes nothing (FR-021). It is guarded,
   because a successful close dismisses the panel and takes any open editor's
   text with it (FR-008)."
  [{:keys [id] :as target}]
  [:button.close-control
   {:type "button"
    :title "Close this issue, with a reason"
    "data-on:click" (guarded-js (str "$" (closing-signal id) "=true"))}
   "Close…"])

(defn close-prompt
  "The reason prompt (FR-021/FR-022). **The prompt IS the confirmation** —
   there is no second are-you-sure, because typing why you are closing
   something is a better confirmation than a button that asks nothing.

   Always rendered, shown by a signal, so it is a stable morph target a refused
   close can patch with the typed reason still in it. Cancelling clears the
   reason and writes nothing (FR-023).

   The reason is required: left to itself the tracker stores the literal
   placeholder `Closed`, which is indistinguishable from data while saying
   nothing (research M4). The submit control is disabled until something is
   typed, and the server refuses a blank as well — the affordance is a
   courtesy, the server check is the rule."
  [{:keys [id] :as target} & [message]]
  (let [open?  (closing-signal id)
        reason (close-reason-signal id)]
    [:div {:id (close-element-id id)
           :class "close-prompt"
           :data-show (str "$" open?)}
     [:label {:for (str "reason-" (hex-id id))} "Why are you closing this?"]
     [:input.close-reason
      {:type "text" :id (str "reason-" (hex-id id))
       :data-bind reason
       :autocomplete "off"
       :placeholder "superseded by the new plan"
       "data-on:keydown"
       (str "if(evt.key==='Enter'){evt.preventDefault();"
            "if(($" reason "||'').trim()){" (str "@post('" (close-url target) "')") "}}"
            "else if(evt.key==='Escape'){evt.preventDefault();"
            "$" open? "=false;$" reason "=''}")}]
     [:div.close-prompt-actions
      [:button.close-submit
       {:type "button" "data-indicator:fetching" ""
        "data-attr:disabled" (str "!($" reason "||'').trim()")
        "data-on:click" (str "@post('" (close-url target) "')")}
       "Close issue"]
      [:button.close-cancel
       {:type "button"
        "data-on:click" (str "$" open? "=false;$" reason "=''")}
       "Cancel"]]
     (when message [:p.field-message.field-message-invalid message])]))

(defn- label-chip
  "One label with its remove affordance (FR-037). `remove-js` is what the ×
   runs for THIS label; nil renders a chip with no remove control at all."
  [idx label remove-js]
  (labels/pill
   idx label
   (when remove-js
     [:button.label-remove
      {:type "button"
       :title (str "Remove label " label)
       :aria-label (str "Remove label " label)
       "data-indicator:fetching" ""
       "data-on:click" remove-js}
      "×"])))

(defn- label-control
  "The chips and the ONE add control behind `＋ label` — the panel's label
   block and the new-issue form's Labels field are both this (monocle-s5v:
   \"just like ＋ label on the detail pane\" is the requirement, so it is one
   renderer rather than two that merely look alike today).

   The caller supplies the JavaScript, because that is the whole of what
   differs: which signals the editor uses, and what the ＋ / ✓ / × fetch. The
   panel writes to the tracker and asks before a remove; the create form is
   moving values around a draft and does not.

   One control takes the add, not two: a `<datalist>`-backed text field offers
   the labels that exist AND accepts one that does not, so a second grouped
   `<select>` beside it only ever repeated its own suggestions. The cost is the
   datalist's — it has no `<optgroup>`, so pinned labels lead the list instead
   of sitting under a heading.

   Choosing from that list commits on the spot; the ✓ is for a label typed out
   that the list does not hold."
  [{:keys [applied pinned suggestions editable? open pending list-id input-id
           open-js commit-js remove-js]}]
  (let [idx  (labels/by-name pinned)
        ;; a label already applied is not an add — it drops out of the
        ;; suggestions
        sugg (labels/suggestion-values pinned suggestions applied)
        ;; picking from the datalist IS the commit (FR-005's rule for a
        ;; chooser, which the list is for the length of the pick): the ✓ after
        ;; it would be a second click for a value the user already chose.
        ;; Only a PICK, never a keystroke — Chrome/Safari report the
        ;; datalist with no `inputType`, Firefox with `insertReplacementText`,
        ;; and typing a suggestion out by hand still commits on Enter or ✓.
        ;; The value is checked against the list's own options rather than an
        ;; interpolated array, so no stored label text reaches the expression
        ;; (ui-conventions §5); the id is server-generated.
        pick-js (when (seq sugg)
                  (str "if((!evt.inputType||evt.inputType==='insertReplacementText')"
                       "&&[...(document.getElementById('" list-id "')?.options||[])]"
                       ".some(o=>o.value===evt.target.value)){" commit-js "}"))]
    (list
     (when (seq applied)
       [:span.label-pills
        (for [l (labels/ordered pinned applied)]
          (label-chip idx l (when editable? (remove-js l))))])
     (when editable?
       (list
        [:button.label-add
         {:type "button" :title "Add a label"
          :data-show (str "!$" open)
          "data-indicator:fetching" ""
          ;; The signal opens the editor at once; the GET fills in the
          ;; suggestions behind it. FR-016b pays that read on the explicit
          ;; user action and nowhere else — a render must not cost a
          ;; workspace-wide read, and FR-016c means the editor works either
          ;; way if it never arrives.
          ;;
          ;; The caret follows the reveal (ui-conventions §14): this control
          ;; HIDES ITSELF, so without the hand-over a keyboard user is left on
          ;; `<body>` and has to tab forward to the box they just asked for.
          ;; One frame late, because focusing a `display:none` element fails
          ;; silently. The id is server-generated, so no request value reaches
          ;; the expression.
          "data-on:click" (str open-js ";requestAnimationFrame(()=>"
                               "document.getElementById('" input-id "')?.focus())")}
         "＋ label"]
        [:span.label-editor {:data-show (str "$" open)}
         ;; pick one that exists (the datalist) or type one that does not —
         ;; one field does both
         [:input.field-input
          (cond-> {:id input-id :type "text" :data-bind pending
                   :autocomplete "off" :placeholder "label"
                   ;; single-line, so pasted multi-line text collapses on
                   ;; arrival exactly as it does in a field editor (FR-016g)
                   "data-on:input" (str collapse-js "$" pending "=evt.target.value;"
                                        pick-js)
                   "data-on:keydown"
                   (str "if(evt.key==='Enter'){evt.preventDefault();"
                        "if(($" pending "||'').trim()){" commit-js "}}"
                        "else if(evt.key==='Escape'){evt.preventDefault();"
                        "$" open "=false;$" pending "=''}")}
            (seq sugg) (assoc :list list-id))]
         (when (seq sugg)
           (into [:datalist {:id list-id}] (for [s sugg] [:option {:value s}])))
         [:span.field-actions
          [:button.field-commit
           {:type "button" "data-indicator:fetching" ""
            "data-attr:disabled" (str "!($" pending "||'').trim()")
            "data-on:click" commit-js} "✓"]
          [:button.field-cancel
           {:type "button"
            "data-on:click" (str "$" open "=false;$" pending "=''")} "✕"]]])))))

;; ---------------------------------------------------------------------------
;; Creating — the new-issue form (US4)
;; ---------------------------------------------------------------------------

(def create-route "/issue/create")

(def create-label-route
  "The draft's OWN label endpoint. A label added before the issue exists is
   not a tracker write, but the set arithmetic is still the server's
   (ui-conventions §11: the client moves a value, it never works the next one
   out) — so add and remove are a round-trip that recomputes the draft's label
   list and re-renders the form from it."
  "/issue/create/label")

(def create-signals
  "The new-issue draft (data-model §5). Fixed names, not per-issue ones: there
   is exactly one create form on a page and the issue it will make has no id
   yet. Discarded on cancel, kept in place on failure (FR-036).

   Deliberately NOT part of `dcount`: an unsubmitted draft is not an unsaved
   edit to an existing issue, and warning about one on every navigation would
   train the user to dismiss the warning that matters."
  {:open        "nwopen"
   :title       "nwtitle"
   :type        "nwtype"
   :priority    "nwpriority"
   :description "nwdescription"
   :assignee    "nwassignee"
   ;; the label SET, as the comma-separated string bd takes. Nothing binds an
   ;; input to it: the server owns its arithmetic and the chips are rendered
   ;; from it (ui-conventions §11), so the two below are the editor that
   ;; feeds it — a pending value and whether it is open, exactly as the panel's
   ;; add-label editor has.
   :labels      "nwlabels"
   :label       "nwlabel"
   :label-open  "nwlopen"})

(def create-element-id "new-issue")

(defn- create-url
  "One of the create form's endpoints as a JS expression, with the workspace
   read from the SIGNAL rather than stamped in at render time: the form lives
   in the shell and outlives every grid fetch, so it must ask for the workspace
   that is selected now."
  [route & [q]]
  (str "'" route "?" (when q (str q "&")) "ws='+encodeURIComponent($gws||'')"))

(defn create-control
  "The create control, immediately left of the workspace selector (FR-031).
   Offered only when the active workspace can actually be written to (FR-007).

   Opens the form on the signal AND fetches it: the suggestion reads FR-016b
   pays on an explicit user action happen here, not on every page render, and
   the fetched copy re-renders the label chips from the draft — which is what
   makes Cancel, whose job is purely to clear signals, honest."
  []
  [:button.create-control
   {:type "button" :title "Create an issue in this workspace"
    "data-indicator:fetching" ""
    "data-on:click" (str "$" (:open create-signals) "=true;"
                         "@get(" (create-url create-route) ")")}
   "＋ New issue"])

(defn- create-field
  [label signal & [{:keys [type placeholder rows options suggestions selected]}]]
  [:div.create-field
   [:label {:for (str "nw-" signal)} label]
   (cond
     (= :longform type)
     [:textarea.field-textarea {:id (str "nw-" signal) :data-bind signal :rows (or rows 5)
                                :spellcheck "false"}]

     options
     (into [:select.field-select {:id (str "nw-" signal) :data-bind signal}]
           (for [[v txt] options]
             [:option (cond-> {:value v}
                        (= (str v) (str selected)) (assoc :selected true))
              txt]))

     :else
     (let [list-id (str "nwsug-" signal)]
       (list
        [:input.field-input
         (cond-> {:id (str "nw-" signal) :type "text" :data-bind signal
                  :autocomplete "off" :placeholder placeholder
                  ;; FR-034: the form's single-line inputs normalise pasted
                  ;; multi-line text exactly as a field editor does (FR-016g)
                  "data-on:input" (str collapse-js "$" signal "=evt.target.value;")}
           (seq suggestions) (assoc :list list-id))]
        (when (seq suggestions)
          (into [:datalist {:id list-id}] (for [s suggestions] [:option {:value s}]))))))])

(defn- create-labels-field
  "The draft's labels — the panel's ＋ label control, on a set with no issue
   behind it yet (monocle-s5v). A text box asked the user to remember what the
   workspace's labels are called and to spell them the same way twice; this
   offers them, and still takes one that does not exist.

   The set lives in ONE signal as the comma-separated string bd takes, and the
   chips are rendered from it by the server — which is also what computes it,
   because a draft is still a set-valued control (ui-conventions §11: the
   client moves a value, it never works the next one out).

   The × asks nothing. The panel's does, and the difference is the point:
   removing a label from an issue writes to the tracker, while dropping one
   from a draft loses a click."
  [{:keys [labels pinned label-suggestions]}]
  (let [{:keys [label label-open]} create-signals
        input-id (str "nw-" label)]
    [:div.create-field
     [:label {:for input-id} "Labels"]
     [:div.create-labels
      (label-control
       {:applied     labels
        :pinned      pinned
        :suggestions label-suggestions
        :editable?   true
        :open        label-open
        :pending     label
        :input-id    input-id
        :list-id     (str "nwsug-" label)
        :open-js     (str "$" label-open "=true;@get(" (create-url create-route) ")")
        :commit-js   (str "@post(" (create-url create-label-route "op=add") ")")
        :remove-js   (fn [l]
                       (str "@post("
                            (create-url create-label-route
                                        (str "op=remove&label=" (enc l)))
                            ")"))})]]))

(defn create-form
  "The new-issue form (FR-032). Always rendered, shown by a signal, so it is a
   stable morph target a FAILED create can patch with every entered value still
   in place (FR-036).

   Type and priority reuse the closed-set vocabulary of US2 rather than a
   form-specific list, and assignee reuses the open set — one control per kind,
   so a change to what the tracker accepts reaches the form too.

   `defaults` preselects the tracker's own (`bd create` documents --type task
   and --priority 2)."
  [{:keys [types priorities assignees defaults message] :as opts}]
  (let [{:keys [open title type priority description assignee labels
                label label-open]} create-signals]
    [:div {:id create-element-id :class "create-form" :data-show (str "$" open)
           ;; The tracker's defaults are seeded on the ROOT, before the
           ;; controls exist. Datastar processes attributes in document order:
           ;; seed after a `data-bind` select and the BIND wins, creating the
           ;; signal from whatever option happened to be first — which is how
           ;; a form silently defaults to P0 when bd's default is P2.
           ;; `__ifmissing`, so a failed create's re-render never overwrites
           ;; what the user typed (FR-036).
           :data-signals__ifmissing
           (cheshire/generate-string
            {type       (str (:type defaults))
             priority   (str (:priority defaults))
             ;; the label set and its editor: nothing binds an input to them,
             ;; so without a seed the first expression to read one would be
             ;; reading a signal that does not exist
             labels     ""
             label      ""
             label-open false})}
     [:h4 "New issue"]
     (create-field "Title" title {:placeholder "What needs doing?"})
     [:div.create-row
      (create-field "Type" type {:options  (map (juxt identity identity) types)
                                 :selected (:type defaults)})
      (create-field "Priority" priority
                    {:options  (map (fn [p] [p (str "P" p)]) priorities)
                     :selected (:priority defaults)})]
     (create-field "Assignee" assignee {:suggestions assignees})
     (create-labels-field opts)
     (create-field "Description" description {:type :longform})
     (when message [:p.field-message.field-message-invalid message])
     [:div.dialog-actions
      [:button.dialog-cancel
       {:type "button"
        ;; cancel DISCARDS the draft (FR-036's counterpart): it is not a
        ;; pending edit that gets submitted later
        "data-on:click" (str "$" open "=false;$" title "='';$" description "='';"
                             "$" assignee "='';$" labels "='';"
                             "$" label "='';$" label-open "=false;")}
       "Cancel"]
      [:button.create-submit
       {:type "button" "data-indicator:fetching" ""
        "data-attr:disabled" (str "!($" title "||'').trim()")
        "data-on:click" (str "@post(" (create-url create-route) ")")}
       "Create"]]]))

;; ---------------------------------------------------------------------------
;; Labels — a SET, added and removed one at a time (US5)
;; ---------------------------------------------------------------------------

(def label-route "/issue/label")

(defn labels-element-id
  "The `#labels-<hex(id)>` morph target: the whole label block, re-rendered
   from the tracker's current labels after every change (FR-045) so the user is
   never shown a label the tracker no longer holds."
  [id] (str "labels-" (hex-id id)))

(defn label-add-signal
  "The pending value of the add-label editor. Labels are a SET operation, so
   there is no baseline and no conflict check — FR-002a exempts them
   explicitly, and FR-043 makes adding idempotent anyway."
  [id] (str "la_" (hex-id id)))

(defn label-open-signal
  "Whether the add-label editor is open."
  [id] (str "lo_" (hex-id id)))

(defn- label-url [{:keys [id ws]} op & [label]]
  (str label-route "?id=" (enc id) "&ws=" (enc ws) "&op=" (name op)
       ;; `label` MUST be URL-encoded: labels accept spaces (research M5), so
       ;; an unencoded value is wrong on the first label anyone writes with
       ;; one — and Principle VI requires the encoding regardless of what
       ;; happens to parse today.
       (when label (str "&label=" (enc label)))))

(defn label-block
  "The label area (FR-040/FR-045). Always offers the add affordance — an
   unlabelled issue must be labellable — and shows no empty artifact when the
   last label is gone.

   The control itself is `label-control`, shared with the new-issue form. What
   this adds is the tracker: the morph target the write patches, and the
   confirmation a REMOVE asks for. Adding takes none — only one of the two
   loses information, and the remove affordance sits right beside the result of
   the add (FR-038; the label reaches the expression through cheshire, never
   raw, because it is stored text going into JavaScript — Principle VI).

   `:pinned` is the configured significant-label list (web/labels): it colors
   the chips and leads the datalist."
  [{:keys [id] :as target} applied {:keys [editable? suggestions message pinned]}]
  (let [open? (label-open-signal id)]
    [:div {:id (labels-element-id id) :class "panel-labels"}
     (label-control
      {:applied     applied
       :pinned      pinned
       :suggestions suggestions
       :editable?   editable?
       :open        open?
       :pending     (label-add-signal id)
       :input-id    (str "lbl-" (hex-id id))
       :list-id     (str "lsug-" (hex-id id))
       :open-js     (str "$" open? "=true;@get('" (label-url target :add) "')")
       :commit-js   (str "@post('" (label-url target :add) "')")
       :remove-js   (fn [label]
                      (str "if(confirm('Remove the label '+"
                           (cheshire/generate-string label)
                           "+' from this issue?')){@post('"
                           (label-url target :remove label) "')}"))})
     (when message [:p.field-message.field-message-invalid message])]))

;; ---------------------------------------------------------------------------
;; Comments — an append-only log, one entry at a time
;; ---------------------------------------------------------------------------

(def comment-route "/issue/comment")

(defn comments-element-id
  "The `#comments-<hex(id)>` morph target: the whole comment section,
   re-rendered from the tracker's current comments after every add — the same
   rule the label block follows, and for the stronger reason that a comment
   stream is the one place a SECOND author's writes show up."
  [id] (str "comments-" (hex-id id)))

(defn comment-draft-signal
  "The comment being written. There is no baseline and no dirty flag: a comment
   REPLACES nothing, so there is no stored value to compare it against and
   nothing for a conflict check to protect (ui-conventions §14).

   Deliberately outside `dcount`, like the new-issue draft and the close
   reason: an unsent draft is not an unsaved edit to a field, and warning about
   one on every navigation trains the user to dismiss the warning that does
   matter."
  [id] (str "cm_" (hex-id id)))

(defn comment-open-signal
  "Whether the add-comment editor is open."
  [id] (str "co_" (hex-id id)))

(defn comment-draft-element-id
  "The `<textarea>`'s own id. It exists so the affordance can hand it the
   caret: the add control HIDES ITSELF when it opens the editor, so a keyboard
   user who activates it is left with focus on `<body>` and has to tab forward
   through the rest of the document to reach the box they just asked for
   (ui-conventions §10 — an affordance a keyboard cannot use is not one).
   Moving focus is UI bookkeeping, which rung (d) permits; the id is
   server-generated hex, so no request value reaches the expression."
  [id] (str "cmt-" (hex-id id)))

(defn comment-url
  [{:keys [id ws]}]
  (str comment-route "?id=" (enc id) "&ws=" (enc ws)))
