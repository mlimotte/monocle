(ns mlimotte.monocle.web.editors-test
  "Editor rendering with NOTHING running — no bd, no server, no browser. That
   is the point of the render/transport split: every invariant below is a
   property of the generated HTML.

   The security assertions live here because this namespace generates every
   Datastar expression in the feature, and a generated expression is
   JavaScript (Principle VI)."
  (:require [cheshire.core :as cheshire]
            [clojure.string :as string]
            [clojure.test :refer [deftest is testing]]
            [hiccup2.core :as h]
            [mlimotte.monocle.beads.client :as client]
            [mlimotte.monocle.web.editors :as editors]))

(defn- render [el] (str (h/html el)))

(def ^:private target {:field :title :id "monocle-4jc" :ws "/abs/ws"})

;; --- signal naming (research D1) --------------------------------------------

(deftest signal-names-hex-encode-the-issue-id
  (is (= "6d6f6e6f636c652d346a63" (editors/hex-id "monocle-4jc")))
  (is (= "ed_title_6d6f6e6f636c652d346a63" (editors/pending-signal :title "monocle-4jc")))
  (is (= "or_title_6d6f6e6f636c652d346a63" (editors/baseline-signal :title "monocle-4jc")))
  (is (= "pd_title_6d6f6e6f636c652d346a63" (editors/dirty-signal :title "monocle-4jc")))
  (testing "a signal name is a valid JS identifier — `$monocle-4jc` is SUBTRACTION"
    (doseq [id ["monocle-4jc" "monocle-4mk.3.7" "a-b" "a.b" "x_1"]]
      (is (re-matches #"[A-Za-z_][A-Za-z0-9_]*" (editors/pending-signal :title id)) id)))
  (testing "ids a sanitiser would collide on stay distinct"
    (is (not= (editors/pending-signal :title "a-b") (editors/pending-signal :title "a.b"))
        "[^a-z0-9] → _ maps both to a_b, and bd's id prefix is user-configurable")
    (is (not= (editors/pending-signal :title "a-b") (editors/pending-signal :title "a_b"))))
  (testing "and fields do not collide across issues, or issues across fields"
    (is (not= (editors/pending-signal :title "x") (editors/pending-signal :notes "x")))
    (is (not= (editors/pending-signal :title "x") (editors/pending-signal :title "y")))))

(deftest the-signal-budget-is-stated-and-small
  ;; FR-048 / Principle IV.2: ≈200 bytes of query string per OPEN editor, and
  ;; editors are never seeded on render.
  (let [seeds (cheshire/generate-string
               {(editors/pending-signal :title "monocle-4jc")  "a title of ordinary length"
                (editors/baseline-signal :title "monocle-4jc") "a title of ordinary length"
                (editors/dirty-signal :title "monocle-4jc")    false})]
    (is (< (count seeds) 250) (str "one editor is " (count seeds) " bytes")))
  (is (= "dcount" editors/dirty-count-signal) "the page-wide roll-up is ONE signal"))

;; --- classification (data-model §1) -----------------------------------------

(deftest the-editable-table-and-the-write-table-agree
  ;; A field in one and not the other is either an editor that cannot save or a
  ;; write verb nothing reaches. Neither fails loudly on its own.
  (is (= (set (keys editors/fields)) (set (keys client/write-flags))))
  (testing "every editable field names a control"
    (is (every? #{:text :choice :open-set :number :longform}
                (map :kind (vals editors/fields)))))
  (testing "SC-007: nothing is silently unaddressed — a field is editable or
            explicitly read-only, with a reason"
    (is (empty? (clojure.set/intersection (set (keys editors/fields))
                                          (set (keys editors/read-only-fields)))))
    (is (every? (comp seq val) editors/read-only-fields)))
  (testing "no route may name a field outside the table"
    (is (editors/editable? "title"))
    (is (editors/editable? :notes))
    (doseq [f ["owner" "id" "created-at" "close-reason" "labels" "" "../etc"]]
      (is (not (editors/editable? f)) (str f)))))

;; --- the four states, ONE stamp ---------------------------------------------

(deftest every-state-carries-the-same-stamp
  ;; ui-conventions §3: a fragment whose id does not match the live element
  ;; silently no-ops, and the state you render least often is the one that
  ;; ends up hand-copied and wrong.
  (let [expected (str "id=\"" (editors/field-element-id :title "monocle-4jc") "\"")
        states   {"read"     (editors/read-field (assoc target :value "t" :editable? true))
                  "edit"     (editors/edit-field (assoc target :baseline "t"))
                  "invalid"  (editors/edit-field (assoc target :baseline "t" :state :invalid
                                                        :message "A title is required."))
                  "conflict" (editors/edit-field (assoc target :baseline "t" :state :conflict
                                                        :extra [:div.conflict "…"]))}]
    (doseq [[label el] states]
      (is (string/includes? (render el) expected) label)))
  (testing "the state is a class hook, so styling is CSS and never inline"
    (doseq [[state el] {"field-read"  (editors/read-field (assoc target :value "t"))
                        "field-edit"  (editors/edit-field (assoc target :baseline "t"))
                        "field-invalid" (editors/edit-field (assoc target :baseline "t"
                                                                   :state :invalid))}]
      (is (string/includes? (render el) state)))
    (is (not (string/includes? (render (editors/edit-field (assoc target :baseline "t")))
                               "style=")))))

(deftest the-editing-seed-is-ifmissing-and-never-plain-data-signals
  ;; Principle V.5 as read in docs/decisions.md 2026-08-15. Plain data-signals
  ;; re-applies on every morph and the user's edit "randomly" reverts.
  (let [html (render (editors/edit-field (assoc target :baseline "the stored title")))]
    (is (string/includes? html "data-signals__ifmissing"))
    (is (not (re-find #"data-signals=" html)) "plain data-signals is prohibited here")
    (testing "all three signals are seeded together"
      (doseq [s [(editors/pending-signal :title "monocle-4jc")
                 (editors/baseline-signal :title "monocle-4jc")
                 (editors/dirty-signal :title "monocle-4jc")]]
        (is (string/includes? html s))))))

(deftest editors-are-never-seeded-on-a-read-only-render
  ;; FR-048: the set of unsaved editors is bounded by what a person opened.
  (let [html (render (editors/read-field (assoc target :value "t" :editable? true)))]
    (is (not (string/includes? html "data-signals")))
    (is (not (string/includes? html "ed_title")))))

(deftest a-read-only-render-offers-no-write-affordance-when-editing-is-refused
  ;; FR-007: an unreachable workspace must not show controls that cannot work.
  (is (string/includes? (render (editors/read-field (assoc target :value "t" :editable? true)))
                        "field-edit"))
  (is (not (string/includes? (render (editors/read-field (assoc target :value "t")))
                             "field-edit"))))

(deftest the-list-pencil-is-revealed-and-the-panel-pencil-is-not
  ;; FR-010a: hover ALONE cannot be reached from the keyboard, so the reveal is
  ;; hover OR focus — expressed as a class, with the CSS owning both.
  (is (string/includes? (render (editors/read-field (assoc target :value "t"
                                                           :editable? true :reveal? true)))
                        "field-edit-reveal"))
  (is (not (string/includes? (render (editors/read-field (assoc target :value "t"
                                                                :editable? true)))
                             "field-edit-reveal"))))

;; --- Principle VI: a generated expression is JavaScript ----------------------

(deftest ids-reach-an-expression-only-url-encoded
  (let [nasty  {:field :title :id "monocle-4jc" :ws "/ws/a b&c'd"}
        exprs  [(editors/open-js nasty) (editors/read-js nasty)
                (editors/commit-js nasty) (editors/cancel-js nasty)]]
    (doseq [e exprs]
      (is (not (string/includes? e "a b&c'd")) "raw workspace path never appears")
      (is (string/includes? e "%26") "& is encoded")
      (is (string/includes? e "%27") "' is encoded — a raw quote here is reflected XSS"))
    (testing "an id with regex/JS-significant characters survives encoding"
      (let [e (editors/open-js {:field :title :id "a'b\"c" :ws "/ws"})]
        (is (not (string/includes? e "'b")))
        (is (string/includes? e "%27"))))))

(defn- on-attrs
  "Every generated Datastar EXPRESSION in a rendered element — the attributes
   whose contents the browser evaluates as JavaScript."
  [html]
  (map second (re-seq #"data-on:[a-z]+=\"([^\"]*)\"" html)))

(deftest user-text-never-enters-an-expression
  ;; An editor references its SIGNAL; it never interpolates the value. This is
  ;; what makes stored text safe no matter what it contains — and it is the one
  ;; property that has to hold for EVERY field, since bd stores text verbatim.
  (let [evil "');alert(1);//"
        html (render (editors/edit-field (assoc target :baseline evil
                                                :control (editors/control-for :text target))))]
    (testing "no evaluated attribute carries the value"
      (is (seq (on-attrs html)) "there are expressions to check")
      (doseq [e (on-attrs html)]
        (is (not (string/includes? e "alert")) e)))
    (testing "it appears ONLY inside the cheshire seed, as a JSON string"
      ;; the quote is HTML-escaped to &apos; and sits inside a JSON string, so
      ;; it cannot terminate the object literal Datastar parses
      (is (re-find #"data-signals__ifmissing=\"[^\"]*&apos;\);alert\(1\);//" html))
      (is (not (re-find #"data-signals__ifmissing=\"[^\"]*'\);alert" html))
          "an unescaped quote here would break out of the seed")))
  (testing "and a read-only value renders as text, never as markup (FR-009)"
    (is (string/includes? (render (editors/read-field (assoc target :value "<b>hi</b>")))
                          "&lt;b&gt;hi&lt;/b&gt;"))))

(deftest expressions-use-v1-colon-syntax
  ;; The RC-era dash forms fail SILENTLY — no console error, the attribute is
  ;; simply ignored (ui-conventions §8).
  (let [html (str (render (editors/read-field (assoc target :value "t" :editable? true)))
                  (render (editors/edit-field (assoc target :baseline "t"
                                                     :control (editors/control-for :text target)))))]
    (is (string/includes? html "data-on:click"))
    (is (string/includes? html "data-on:keydown"))
    (is (string/includes? html "data-on:input"))
    (is (not (re-find #"data-on-[a-z]" html)))
    (testing "and a valueless keyed attribute renders EMPTY, not `true` —
              KeyAndValueProvided halts attribute processing for the whole page"
      (is (string/includes? html "data-indicator:fetching=\"\""))
      (is (not (string/includes? html "data-indicator:fetching=\"data-indicator"))))))

;; --- dirty bookkeeping and cancel -------------------------------------------

(deftest dirty-is-measured-against-the-baseline-not-against-typing
  ;; An edit typed and then hand-reverted is CLEAN and must not trip the
  ;; unsaved-edit guard.
  (let [js (get (editors/dirty-attrs :title "monocle-4jc") "data-on:input")
        p  (editors/pending-signal :title "monocle-4jc")
        b  (editors/baseline-signal :title "monocle-4jc")]
    (is (string/includes? js (str "$" p "!==$" b)))
    (is (string/includes? js "dcount"))
    (testing "the signal is set explicitly rather than trusting data-bind's ordering"
      (is (string/includes? js (str "$" p "=evt.target.value"))))))

(deftest cancel-writes-nothing-and-leaves-the-roll-up-consistent
  (let [js (editors/cancel-js target)
        p  (editors/pending-signal :title "monocle-4jc")
        b  (editors/baseline-signal :title "monocle-4jc")]
    (is (string/includes? js (str "$" p "=$" b ";")) "pending restored to the stored value")
    (is (string/includes? js "dcount"))
    (is (string/includes? js "@get(") "it re-READS the stored value from the server")
    (is (not (string/includes? js "@post(")) "FR-006: cancel writes nothing")
    (is (string/includes? js "mode=read"))))

(deftest committing-is-explicit-and-goes-over-sse
  (let [html (render (editors/edit-field (assoc target :baseline "t"
                                                :control (editors/control-for :text target))))]
    (is (string/includes? html "@post(") "the commit is a POST — SSE (ui-conventions §4)")
    (testing "FR-005: moving focus away neither commits nor discards"
      (is (not (string/includes? html "data-on:blur")))
      (is (not (string/includes? html "data-on:change"))))
    (testing "FR-016: a single-line editor commits on Enter, and Escape cancels"
      ;; asserted on the expression, not the escaped HTML — hiccup renders the
      ;; JS string quotes as &apos;
      (let [js (get (into {} (map (fn [[_ k v]] [k v])
                                  (re-seq #"(data-on:[a-z]+)=\"([^\"]*)\"" html)))
                    "data-on:keydown")]
        (is (some? js))
        (is (string/includes? js "Enter"))
        (is (string/includes? js "Escape"))
        (is (string/includes? js "@post(") "Enter commits")
        (is (string/includes? js "mode=read") "Escape cancels")))))

(deftest an-in-page-navigation-guard-is-declarative
  ;; Only the beforeunload half needs real JS (browsers require preventDefault
  ;; from a genuine listener). Everything else stays an expression.
  (let [js (editors/guarded-js "@get('/panel')")]
    (is (string/includes? js "$dcount"))
    (is (string/includes? js "confirm("))
    (is (string/includes? js "@get('/panel')"))
    (testing "the message is a server-computed literal — no user text in it"
      (is (string/includes? js "\"You have unsaved edits on this page. Discard them?\"")))))

;; --- FR-016g: multi-line text in a single-line editor ------------------------

(deftest pasted-multiline-text-collapses-in-the-editor
  (let [js (get (editors/dirty-attrs :title "monocle-4jc" editors/collapse-js)
                "data-on:input")]
    (testing "it collapses whitespace runs rather than truncating at the newline"
      (is (string/includes? js "replace(/\\s+/g,' ')"))
      (is (not (string/includes? js "split")))
      (is (not (string/includes? js "indexOf('\\n')"))))
    (testing "only when a line break actually arrived — typing two spaces still works"
      (is (string/includes? js "/[\\n\\r\\t]/.test(")))
    (testing "the control's own value is rewritten, so the user SEES the result
              before committing — a value never shown is the silent mangling
              FR-016g forbids"
      (is (string/includes? js "evt.target.value=evt.target.value.replace")))
    (testing "and it happens BEFORE the pending signal is read off the event"
      (is (< (string/index-of js "replace")
             (string/index-of js (str "$" (editors/pending-signal :title "monocle-4jc")
                                      "=evt.target.value")))))))

(deftest a-longform-editor-does-the-opposite
  ;; FR-015: a newline keystroke inserts a newline; a long-form editor must
  ;; never collapse or commit on Enter.
  (is (not (string/includes? (str (editors/dirty-attrs :notes "monocle-4jc"))
                             "replace(/"))))

;; --- FR-008: the declarative half of the unsaved-edit guard ------------------

(deftest a-declined-guard-can-put-a-moved-control-back
  (let [js (editors/guarded-js "el.form.requestSubmit()" "el.value='x';")]
    (is (string/includes? js "el.value='x';return"))
    (is (< (string/index-of js "el.value='x'") (string/index-of js "requestSubmit"))
        "the cleanup runs before the abort, not after the action")))

(deftest the-conflict-block-shows-the-users-text-as-a-signal-expression
  ;; `data-text` evaluates an EXPRESSION. A bare signal name is an undefined
  ;; identifier and renders EMPTY — which in THIS block would tell the user
  ;; their work had vanished at the moment it is being protected.
  (let [html (render (editors/conflict-block target "the tracker's value"))]
    (is (string/includes? html (str "data-text=\"$" (editors/pending-signal :title "monocle-4jc") "\"")))
    (is (not (re-find (re-pattern (str "data-text=\"" (editors/pending-signal :title "monocle-4jc")))
                      html)))
    (testing "and both ways out are offered, with neither an auto-retry"
      (is (string/includes? html "resolve=mine"))
      (is (string/includes? html "resolve=theirs")))
    (testing "the tracker's value renders as text, not markup"
      (is (string/includes? (render (editors/conflict-block target "<script>x</script>"))
                            "&lt;script&gt;")))
    (testing "and FR-002b's honesty is in the wording, not just the docstring"
      (is (string/includes? html "cannot close it")))))

(deftest an-open-editor-swallows-clicks-but-a-read-only-field-does-not
  ;; In a list row every enclosing click is the row's "open this issue"
  ;; action. Without stopPropagation, clicking into the input or onto ✓ also
  ;; activates the row — and with a dirty editor that puts a modal confirm()
  ;; in front of the user mid-save, which freezes the page until dismissed.
  (doseq [[label el] {"editing"  (editors/edit-field (assoc target :baseline "t"))
                      "invalid"  (editors/edit-field (assoc target :baseline "t" :state :invalid))
                      "conflict" (editors/edit-field (assoc target :baseline "t" :state :conflict))}]
    (is (string/includes? (render el) "evt.stopPropagation()") label))
  (testing "but the read-only state must NOT — there, clicking the title IS
            'open this issue'"
    (let [html (render (editors/read-field (assoc target :value "t" :editable? true)))]
      ;; only the pencil stops it, and only so the pencil does not also open
      ;; the panel it is being clicked inside
      (is (= 1 (count (re-seq #"stopPropagation" html))))
      (is (re-find #"field-edit[^>]*stopPropagation|stopPropagation[^>]*field-edit"
                   (string/replace html #"\n" ""))))))

;; --- editor kinds (US2) ------------------------------------------------------

(deftest a-chooser-commits-on-choice-and-holds-nothing
  ;; FR-013/FR-005: choosing IS the explicit act, which is what makes the
  ;; status field a quick edit. It therefore has no commit button and nothing
  ;; uncommitted to hold.
  (let [html (render (editors/edit-field
                      (assoc target :field :status :baseline "open"
                             :control (editors/control-for
                                       :choice (assoc target :field :status)
                                       {:options [["open" "open"] ["in_progress" "in_progress"]]
                                        :value "open"}))))]
    (is (string/includes? html "data-on:change"))
    (is (string/includes? html "@post("))
    (is (not (string/includes? html "field-commit")) "no separate confirm step")
    (is (string/includes? html "field-cancel") "but an accidental open still closes")
    (testing "the current value is preselected"
      (is (re-find #"<option[^>]*selected[^>]*value=\"open\"|<option[^>]*value=\"open\"[^>]*selected" html)))))

(deftest closed-is-dropped-in-exactly-one-place
  ;; FR-027. `bd update --status closed` records NO close reason at all, so
  ;; leaving it in the chooser would make FR-022 unenforceable by construction.
  (let [vocab ["open" "in_progress" "blocked" "deferred" "closed" "pinned" "hooked"]]
    (is (not (some #{"closed"} (editors/status-options vocab))))
    (is (= ["open" "in_progress" "blocked" "deferred" "pinned" "hooked"]
           (editors/status-options vocab))
        "every NON-closed value the tracker accepts is still offered (FR-030 reopen)"))
  (testing "a workspace's custom statuses come through untouched"
    (is (some #{"in_review"} (editors/status-options ["open" "in_review" "closed"]))))
  (testing "and the filter lives in ONE place, so it cannot drift back in"
    (is (= 1 (count (filter #(string/includes? (str %) "closed-status")
                            (map str (vals (ns-publics 'mlimotte.monocle.web.editors))))))
        "status-options is the only reader of closed-status")))

(deftest a-longform-editor-inserts-newlines-and-never-collapses
  ;; FR-015: the opposite of the single-line editor in both directions.
  (let [html (render (editors/edit-field
                      (assoc target :field :notes :baseline "line one\nline two"
                             :control (editors/control-for
                                       :longform (assoc target :field :notes)
                                       {:value "line one\nline two"}))))]
    (is (string/includes? html "<textarea"))
    (is (string/includes? html "line one\nline two") "seeded WITH its line breaks")
    (is (not (string/includes? html "evt.key==='Enter'"))
        "Enter inserts a newline; it must not commit")
    (is (string/includes? html "Escape") "Escape still cancels")
    (is (not (string/includes? html "replace(/")) "pasted line structure is the point")
    (is (string/includes? html "field-commit") "so it commits only explicitly")))

(deftest a-number-editor-is-clearable-and-server-validated
  (let [html (render (editors/edit-field
                      (assoc target :field :estimate :baseline "30"
                             :control (editors/control-for :number (assoc target :field :estimate)))))]
    (is (string/includes? html "type=\"number\""))
    (is (string/includes? html "min=\"0\""))
    (is (not (string/includes? html "required"))
        "clearable: an empty estimate is a legitimate value (FR-017)")))

(deftest an-open-set-suggests-without-constraining
  ;; FR-016a/c: a datalist suggests and never rejects, and the editor stays
  ;; usable when the suggestion read produced nothing.
  (let [with    (render (editors/edit-field
                         (assoc target :field :assignee :baseline "alice"
                                :control (editors/control-for
                                          :open-set (assoc target :field :assignee)
                                          {:suggestions ["alice" "bob"]}))))
        without (render (editors/edit-field
                         (assoc target :field :assignee :baseline "alice"
                                :control (editors/control-for
                                          :open-set (assoc target :field :assignee) {}))))]
    (is (string/includes? with "<datalist"))
    (is (string/includes? with "alice"))
    (is (string/includes? with "type=\"text\"") "still free text — a new name is accepted")
    (testing "no suggestions is a working plain text field, not a broken editor"
      (is (not (string/includes? without "<datalist")))
      (is (string/includes? without "field-input"))
      (is (not (string/includes? without "list="))))
    (testing "and pasted multi-line text collapses, as for any single-line editor"
      (is (string/includes? with "replace(/")))))

(deftest one-function-decides-how-a-read-only-value-is-displayed
  ;; Two callers render it — the panel's first render, and the re-render an SSE
  ;; commit patches back. If they disagree, a long-form field silently loses
  ;; its line structure the moment it is edited, which is exactly the case
  ;; nobody thinks to check.
  (testing "long-form keeps 001's <pre>, so authored lines survive"
    (is (= [:pre.longform "a\nb"] (editors/read-body :notes "a\nb")))
    (is (string/includes? (render (editors/read-field {:field :notes :id "x" :value "a\nb"}))
                          "<pre")))
  (testing "everything else is plain text"
    (is (= "open" (editors/read-body :status "open")))
    (is (not (string/includes? (render (editors/read-field {:field :status :id "x" :value "open"}))
                               "<pre"))))
  (testing "an empty value shows nothing, not an empty box"
    (is (nil? (editors/read-body :notes nil)))
    (is (nil? (editors/read-body :notes ""))))
  (testing "and it still renders as text, never as markup (FR-009/FR-030)"
    (is (string/includes? (render (editors/read-field {:field :notes :id "x"
                                                       :value "<script>x</script>"}))
                          "&lt;script&gt;"))))

;; --- US3: the close control and its prompt -----------------------------------

(deftest the-close-control-is-guarded-and-writes-nothing
  ;; FR-021: activating it opens the prompt; nothing is written until that is
  ;; submitted. FR-008: a close dismisses the panel and takes any open editor's
  ;; text with it, so it warns first.
  (let [html (render (editors/close-control {:id "monocle-4jc" :ws "/ws"}))]
    (is (string/includes? html "$dcount") "guarded")
    (is (string/includes? html "confirm("))
    (is (string/includes? html (editors/closing-signal "monocle-4jc")))
    (is (not (string/includes? html "@post(")) "opening the prompt writes nothing")))

(deftest the-prompt-is-the-confirmation-and-the-reason-is-required
  (let [target {:id "monocle-4jc" :ws "/ws"}
        html   (render (editors/close-prompt target))]
    (is (string/includes? html (str "id=\"" (editors/close-element-id "monocle-4jc") "\""))
        "a stable morph target, so a refused close can patch it in place")
    (is (string/includes? html "data-show"))
    (is (string/includes? html (editors/close-reason-signal "monocle-4jc")))
    (testing "the prompt IS the confirmation — no second are-you-sure"
      (is (not (string/includes? html "confirm(")))
      ;; two ways to submit the SAME action (Enter and the button), both
      ;; pointing at the close route and nothing else
      (is (= 2 (count (re-seq #"@post\(&apos;/issue/close" html)))))
    (testing "submitting is blocked until something is typed (FR-022)"
      (is (string/includes? html "data-attr:disabled"))
      (is (string/includes? html "trim()")))
    (testing "cancelling clears the reason and writes nothing (FR-023)"
      (is (re-find (re-pattern (str "\\$" (editors/closing-signal "monocle-4jc") "=false"))
                   html)))
    (testing "and a failure message rides on the same element"
      (is (string/includes? (render (editors/close-prompt target "bd refused: pinned"))
                            "bd refused: pinned")))))

(deftest the-create-form-seeds-the-trackers-defaults-before-its-controls
  ;; Datastar processes attributes in document order. Seed AFTER a data-bind
  ;; select and the bind wins, creating the signal from whichever option came
  ;; first — which is how a form silently defaults to P0 when bd's default is
  ;; P2 (observed in the browser, 2026-08-15).
  (let [html (render (editors/create-form {:types ["task" "bug"]
                                           :priorities ["0" "1" "2" "3" "4"]
                                           :defaults {:type "task" :priority "2"}}))
        seed-at (string/index-of html "data-signals__ifmissing")
        bind-at (string/index-of html "data-bind")]
    (is (some? seed-at))
    (is (< seed-at bind-at) "the seed must come first")
    (testing "and the control itself carries the default as a rendered attribute,
              since morph syncs `selected` by ATTRIBUTE"
      (is (re-find #"<option[^>]*selected[^>]*value=\"2\"|<option[^>]*value=\"2\"[^>]*selected" html)))
    (testing "the draft is discarded on cancel, not left to be submitted later"
      (is (string/includes? html (str "$" (:title editors/create-signals) "=&apos;&apos;"))))
    (testing "and a blank title cannot be submitted (FR-034)"
      (is (string/includes? html "data-attr:disabled")))))

;; --- US5: labels -------------------------------------------------------------

(deftest removing-a-label-names-it-in-the-confirmation
  ;; FR-038 — the only destructive action in this feature. The label is stored
  ;; text going into JavaScript, so it reaches the expression through cheshire
  ;; and never raw (Principle VI).
  (let [tgt  {:id "monocle-4jc" :ws "/ws"}
        html (render (editors/label-block tgt ["needs review"] {:editable? true}))]
    (is (string/includes? html "confirm("))
    (is (string/includes? html "needs review") "the confirmation NAMES the label")
    (is (string/includes? html "op=remove"))
    (is (string/includes? html "label=needs+review") "URL-encoded — labels take spaces")
    (testing "a label containing a quote cannot break out of the expression"
      (let [evil (render (editors/label-block tgt ["it's \"quoted\""] {:editable? true}))]
        (is (string/includes? evil "\\&quot;") "cheshire escaped it")
        (is (not (re-find #"confirm\('Remove the label '\+'it" evil)))))))

(deftest an-unlabelled-issue-is-still-labellable
  ;; FR-040, and no empty artifact when the last label goes.
  (let [html (render (editors/label-block {:id "monocle-4jc" :ws "/ws"} nil {:editable? true}))]
    (is (string/includes? html "label-add"))
    (is (not (string/includes? html "label-pills")) "no empty pill row")
    (is (string/includes? html (editors/labels-element-id "monocle-4jc"))))
  (testing "adding takes no confirmation — only removing does"
    (let [html (render (editors/label-block {:id "x" :ws "/ws"} ["a"] {:editable? true}))]
      (is (= 1 (count (re-seq #"confirm\(" html))) "exactly one, on the remove")))
  (testing "and FR-007: no affordance at all on an unwritable workspace"
    (let [html (render (editors/label-block {:id "x" :ws "/ws"} ["a"] {:editable? false}))]
      (is (string/includes? html "a") "the labels are still shown")
      (is (not (string/includes? html "label-add")))
      (is (not (string/includes? html "label-remove"))))))

(deftest opening-the-add-label-editor-fetches-its-suggestions
  ;; FR-016b pays the suggestion read on the explicit user action and nowhere
  ;; else. The add editor is shown by a SIGNAL rather than by a round-trip, so
  ;; without this fetch there is no moment to pay it on — and the panel render
  ;; must not cost a workspace-wide read.
  (let [html (render (editors/label-block {:id "monocle-4jc" :ws "/ws"} nil {:editable? true}))
        expr (second (re-find #"class=\"label-add\"[^>]*data-on:click=\"([^\"]*)\"" html))]
    (is (some? expr) "the add affordance carries a click expression")
    (is (string/includes? expr "@get(") "which fetches the suggestions")
    (is (string/includes? expr (editors/label-open-signal "monocle-4jc"))
        "and opens the editor immediately, without waiting for it")))

;; --- US5: the one add control -----------------------------------------------

(def ^:private pinned
  [{:name "polish" :color "#f5c542"} {:name "agent-candidate"}])

(deftest one-control-takes-the-add-not-two
  ;; The datalist-backed field offers what exists AND accepts what does not, so
  ;; a grouped <select> beside it only repeated its own suggestions.
  (let [html (render (editors/label-block {:id "monocle-4jc" :ws "/ws"} nil
                                          {:editable? true :pinned pinned
                                           :suggestions ["zebra"]}))]
    (is (not (string/includes? html "<select")) "no second chooser")
    (is (string/includes? html "<datalist"))
    (is (string/includes? html (str "list=\"lsug-" (editors/hex-id "monocle-4jc") "\""))
        "and the field points at it")))

(deftest the-suggestions-lead-with-the-pinned-labels
  ;; A datalist has no <optgroup>, so order is the only signal it offers.
  (let [html (render (editors/label-block {:id "monocle-4jc" :ws "/ws"} nil
                                          {:editable? true :pinned pinned
                                           :suggestions ["zebra"]}))]
    (is (< (string/index-of html "polish") (string/index-of html "zebra")))))

(deftest the-suggestions-are-offered-before-any-suggestion-read-lands
  ;; FR-016c: pinned labels come from config, so the field suggests with the
  ;; suggestion GET still in flight, or failed.
  (let [html (render (editors/label-block {:id "x" :ws "/ws"} nil
                                          {:editable? true :pinned pinned}))]
    (is (string/includes? html "<datalist"))
    (is (string/includes? html "<option value=\"polish\""))))

(deftest nothing-to-suggest-still-takes-a-new-label
  ;; an empty suggestion list is worse than none — but the field stays, because
  ;; it is the one that takes a label the workspace has never seen
  (let [html (render (editors/label-block {:id "x" :ws "/ws"} nil {:editable? true}))]
    (is (not (string/includes? html "<datalist")))
    (is (not (string/includes? html "list=\"lsug-")))
    (is (string/includes? html "field-input")))
  (testing "and a label the issue already has is not offered as an add"
    (let [html (render (editors/label-block {:id "x" :ws "/ws"} ["polish"]
                                            {:editable? true :pinned pinned}))]
      (is (not (string/includes? html "<option value=\"polish\"")))
      (is (string/includes? html "<option value=\"agent-candidate\"")))))

(deftest picking-a-suggestion-commits-it
  ;; The pick IS the add — a ✓ after it is a second click for a value the user
  ;; already chose. It fires on a PICK and not on a keystroke, and only for a
  ;; value the datalist actually holds.
  (let [html (render (editors/label-block {:id "monocle-4jc" :ws "/ws"} nil
                                          {:editable? true :pinned pinned
                                           :suggestions ["zebra"]}))
        expr (second (re-find #"class=\"field-input\"[^>]*data-on:input=\"([^\"]*)\"" html))]
    (is (some? expr))
    (is (string/includes? expr "inputType") "a keystroke is not a pick")
    (is (string/includes? expr (str "lsug-" (editors/hex-id "monocle-4jc")))
        "and the value is checked against the list's own options")
    (is (string/includes? expr "@post") "which commits the add")
    (testing "with nothing to pick from, the input handler only tracks the value"
      (let [bare (render (editors/label-block {:id "x" :ws "/ws"} nil {:editable? true}))
            expr (second (re-find #"class=\"field-input\"[^>]*data-on:input=\"([^\"]*)\"" bare))]
        (is (some? expr))
        (is (not (string/includes? expr "@post")))))))

(deftest a-pinned-chip-carries-its-configured-color
  (let [html (render (editors/label-block {:id "x" :ws "/ws"} ["polish" "zebra"]
                                          {:editable? true :pinned pinned}))]
    (is (string/includes? html "label-pill pinned"))
    (is (string/includes? html "--mc-pill-bg:#f5c542"))
    (is (< (string/index-of html "polish") (string/index-of html "zebra"))
        "and sorts ahead of the unpinned chips")))

(deftest the-new-issue-form-takes-labels-through-the-panels-own-control
  ;; monocle-s5v. The text box asked the user to remember what the workspace's
  ;; labels are called and to spell them the same way twice; the panel already
  ;; had the control that does not.
  (let [html (render (editors/create-form
                      {:types ["task"] :priorities ["2"]
                       :labels ["polish" "zebra"]
                       :label-suggestions ["zebra" "apple"]
                       :pinned pinned
                       :defaults {:type "task" :priority "2"}}))]
    (is (not (string/includes? html "comma, separated")) "the free-text list is gone")
    (is (string/includes? html "＋ label") "the panel's control, under its own name")
    (is (string/includes? html "<datalist"))
    (is (not (string/includes? html (str "data-bind=\"" (:labels editors/create-signals) "\"")))
        "and nothing binds an input to the SET — the server owns it")
    (testing "the draft's labels are chips, pinned first and colored"
      (is (string/includes? html "--mc-pill-bg:#f5c542"))
      (is (< (string/index-of html "polish") (string/index-of html "zebra"))))
    (testing "a label already on the draft is not offered as an add"
      (is (not (string/includes? html "<option value=\"zebra\"")))
      (is (string/includes? html "<option value=\"apple\"")))
    (testing "every change is a round-trip — the browser never works the set out
              (ui-conventions §11)"
      (is (string/includes? html "op=add"))
      (is (string/includes? html "op=remove"))
      (is (not (string/includes? html "split("))))
    (testing "and dropping one from a draft costs a click, so it does not ask"
      (is (not (string/includes? html "confirm(")))))
  (testing "cancel discards the label editor along with the rest of the draft"
    (let [html (render (editors/create-form {:types ["task"] :priorities ["2"]}))]
      (is (string/includes? html (str "$" (:labels editors/create-signals) "=&apos;&apos;")))
      (is (string/includes? html (str "$" (:label-open editors/create-signals) "=false")))))
  (testing "with nothing on the draft the add control still stands alone (FR-040's shape)"
    (let [html (render (editors/create-form {:types ["task"] :priorities ["2"]
                                             :pinned pinned}))]
      (is (not (string/includes? html "label-pills")) "no empty chip row")
      (is (string/includes? html "＋ label"))
      (is (string/includes? html "<option value=\"polish\"")
          "and config alone suggests, with no read landed yet (FR-016c)"))))

(deftest opening-the-new-issue-form-fetches-what-a-page-render-must-not-cost
  ;; FR-016b: the assignee and label suggestions are a workspace-wide read, and
  ;; the form is rendered in the SHELL on every page. The open is the explicit
  ;; user action that pays for them — and the fetched copy re-renders the label
  ;; chips, which is what lets Cancel be a pure signal clear.
  (let [html (render (editors/create-control))]
    (is (string/includes? html (str "$" (:open editors/create-signals) "=true")))
    (is (string/includes? html "@get(") "and asks for the form behind it")))

(deftest a-longform-editor-preserves-line-structure-without-forcing-a-scrollbar
  ;; monocle-n9e.8.1, measured against this tracker's real content: long-form
  ;; values are mostly single unbroken paragraphs (median ~450 chars, p90 ~700).
  ;; `white-space: pre` would give every one of them a horizontal scrollbar.
  ;; Soft wrapping does not insert newlines into the value, so the authored
  ;; line structure still round-trips verbatim (FR-015).
  (let [css (slurp (clojure.java.io/resource "public/css/app.css"))]
    (is (re-find #"\.field-textarea\s*\{[^}]*white-space:\s*pre-wrap" css))
    (is (not (re-find #"\.field-textarea\s*\{[^}]*white-space:\s*pre;" css)))
    (testing "and it scrolls rather than growing without bound"
      (is (re-find #"\.field-textarea\s*\{[^}]*max-height" css))
      (is (re-find #"\.field-textarea\s*\{[^}]*overflow:\s*auto" css))))
  (testing "the textarea itself never sets wrap=hard, which WOULD insert newlines"
    (is (not (string/includes?
              (render (editors/control-for :longform {:field :notes :id "x" :ws "/w"}
                                           {:value "a"}))
              "wrap=")))))
