(ns mlimotte.monocle.web.issue-panel-test
  "The detail panel's own rendering decisions: which rows the user's
   `hiddenFields` takes off the page, and the shape the relation lists render
   in. Rendering only — no bd, no handlers."
  (:require [clojure.string :as string]
            [clojure.test :refer [deftest is testing]]
            [hiccup2.core :as h]
            [mlimotte.monocle.web.issue-panel :as panel]))

(defn- render [hiccup] (str (h/html hiccup)))

(def ^:private ws {:path "/tmp/ws" :label "t"})

(def ^:private an-issue
  {:id "mc-1" :title "A title" :status "open" :type "task" :priority 2
   :assignee "marc" :owner "marc" :created-by "marc"
   :estimated-minutes 45 :labels ["polish"]
   :description "d" :design "de" :acceptance "ac" :notes "n"
   :comment-count 2 :dependency-count 1 :dependent-count 1
   :dependencies [{:id "mc-2" :title "Blocker" :status "open" :relation "blocks"}]
   :dependents [{:id "mc-3" :title "Follower" :status "closed"}]})

(defn- panel-html [& {:as opts}]
  (render (panel/render (merge {:ws ws :issue an-issue :comments [] :query "?page=1"
                                :editable? true}
                               opts))))

;; ── hiddenFields ────────────────────────────────────────────────────────────

(deftest hidden-field-names-are-normalised-and-unknown-ones-skipped
  (testing "the key's own spelling, the visible label, and the loose forms"
    (is (= #{:estimate} (panel/normalize-hidden ["estimate"])))
    (is (= #{:estimate} (panel/normalize-hidden ["Estimate"])))
    (is (= #{:estimate} (panel/normalize-hidden ["estimated-minutes"])))
    (is (= #{:close-reason} (panel/normalize-hidden ["Close reason"])))
    (is (= #{:close-reason} (panel/normalize-hidden ["close_reason"])))
    (is (= #{:acceptance} (panel/normalize-hidden ["Acceptance criteria"])))
    (is (= #{:created} (panel/normalize-hidden ["created-at"]))))
  (testing "one bad entry costs the user that entry and nothing else"
    (is (= #{:estimate} (panel/normalize-hidden ["estmiate" "estimate"])))
    (is (= #{} (panel/normalize-hidden ["nonesuch"]))))
  (testing "anything that is not a list is the unconfigured case"
    (is (= #{} (panel/normalize-hidden nil)))
    (is (= #{} (panel/normalize-hidden "estimate")))
    (is (= #{} (panel/normalize-hidden {:a 1})))))

(deftest an-unconfigured-panel-renders-every-row
  (let [html (panel-html)]
    (doseq [label ["Estimate" "Owner" "Assignee" "Acceptance criteria" "Notes"
                   "Dependencies" "Dependents"]]
      (is (string/includes? html label) label))))

(deftest a-hidden-field-loses-its-row-and-nothing-else-does
  (let [html (panel-html :hidden #{:estimate})]
    (is (not (string/includes? html ">Estimate<")) "the row is gone")
    (is (not (string/includes? html "45 min")) "and so is its value")
    (is (string/includes? html "Assignee") "its neighbours are untouched")
    (is (string/includes? html "Owner"))))

(deftest hiding-a-section-hides-its-count-row-too
  ;; "Dependents" names both a <dl> count and a list; someone hiding it means
  ;; both, or the page still says "Dependents 1" with nothing under it.
  (let [html (panel-html :hidden #{:dependents})]
    (is (not (string/includes? html "Dependents")))
    (is (not (string/includes? html "mc-3")))
    (is (string/includes? html "Dependencies") "the other list is untouched")
    (is (string/includes? html "mc-2"))))

(deftest hiding-status-takes-the-close-prompt-with-it
  ;; The close control lives in the status row; leaving the prompt behind would
  ;; be markup with nothing able to reveal it.
  (let [html (panel-html :hidden #{:status})]
    (is (not (string/includes? html "close-prompt")))
    (is (not (string/includes? html "panel-status-cell")))))

(deftest longform-and-title-are-hideable-like-any-other-row
  (let [html (panel-html :hidden #{:title :notes :labels})]
    (is (not (string/includes? html "panel-title")))
    (is (not (string/includes? html ">Notes<")))
    (is (string/includes? html "Description") "the other long-form fields stay")))

;; ── relations ───────────────────────────────────────────────────────────────

(deftest relations-render-as-a-hairline-table
  (let [html (panel-html)]
    (is (string/includes? html "relation-table"))
    (is (not (string/includes? html "<li class=\"panel-relation\""))
        "the <ul> shape is gone")
    (is (string/includes? html "rel-kind") "this list has a relationship to show")
    (is (string/includes? html "blocked by"))
    (is (string/includes? html "Blocker") "id, status and title all present")
    (is (string/includes? html "closed"))))

(deftest the-relationship-column-is-dropped-when-no-relative-has-one
  (let [html (render (panel/render {:ws ws :query "?page=1" :comments []
                                    :issue (dissoc an-issue :dependencies)}))]
    (is (string/includes? html "mc-3"))
    (is (not (string/includes? html "rel-kind"))
        "an all-blank column is a column of noise")))

(deftest one-edge-type-reads-differently-from-each-end
  ;; bd reports the same `dependency_type` to both ends of one edge, so the raw
  ;; value said "blocks" under Dependencies, where the relative is the blocker.
  (testing "the table names each type from this issue's side"
    (is (= "blocked by" (panel/relation-kind :dependencies "blocks")))
    (is (= "blocks" (panel/relation-kind :dependents "blocks")))
    (is (= "child of" (panel/relation-kind :dependencies "parent-child")))
    (is (= "parent of" (panel/relation-kind :dependents "parent-child"))))
  (testing "an unknown type keeps bd's spelling rather than a guessed inverse"
    (is (= "until" (panel/relation-kind :dependencies "until")))
    (is (= "until" (panel/relation-kind :dependents "until")))
    (is (nil? (panel/relation-kind :dependents nil))))
  (testing "and each list renders its own end"
    (let [html (render (panel/render
                        {:ws ws :query "?page=1" :comments []
                         :issue (assoc an-issue
                                       :dependencies [{:id "mc-2" :title "Blocker"
                                                       :status "open" :relation "blocks"}]
                                       :dependents [{:id "mc-3" :title "Follower"
                                                     :status "open" :relation "blocks"}])}))]
      (is (string/includes? html "blocked by"))
      (is (re-find #"<td class=\"rel-kind\">blocks</td>" html)))))

(deftest a-closed-relative-is-struck-through
  ;; a blocker that is already done is not what holds this issue up, and the
  ;; status word alone is read rather than skipped
  (let [html (panel-html)]
    (is (string/includes? html "rel-id rel-closed") "mc-3 is closed")
    (is (= 1 (count (re-seq #"rel-closed" html)))
        "and mc-2, which is open, is not")))

;; ── comments ────────────────────────────────────────────────────────────────

(def ^:private a-comment
  {:id "01a0-1" :author "mlimotte" :text "plain remark"
   :created-at (java.time.Instant/parse "2026-08-17T13:13:03Z")})

(deftest an-all-caps-first-word-with-a-colon-is-a-prefix
  (is (= ["QUESTION" "answer first?"] (panel/comment-prefix "QUESTION: answer first?")))
  (is (= ["GUIDANCE" "just follow it"] (panel/comment-prefix "GUIDANCE: just follow it")))
  (is (= ["FOLLOW-UP" "later"] (panel/comment-prefix "FOLLOW-UP: later"))
      "hyphens and digits are allowed after the first letter")
  (is (= ["NOTE" "line one\nline two"] (panel/comment-prefix "NOTE:\nline one\nline two"))
      "a newline is whitespace, and the body keeps its own line structure")
  (is (= ["NOTE" ""] (panel/comment-prefix "NOTE:")) "a bare keyword is still one"))

(deftest anything-else-is-just-text
  (testing "the word has to be shouted"
    (is (nil? (panel/comment-prefix "Question: answer first?")))
    (is (nil? (panel/comment-prefix "question: answer first?"))))
  (testing "and the colon has to end the word"
    ;; without this a pill would swallow the start of a sentence
    (is (nil? (panel/comment-prefix "URL:https://example.com")))
    (is (nil? (panel/comment-prefix "TODO:see#4"))))
  (testing "a shouted clause is prose, not a tag"
    (is (nil? (panel/comment-prefix "THIS IS NOT A TAG: it is a sentence")))
    (is (nil? (panel/comment-prefix "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAA: too long"))))
  (testing "nothing at all"
    (is (nil? (panel/comment-prefix nil)))
    (is (nil? (panel/comment-prefix "")))))

(deftest a-prefix-renders-as-a-pill-and-leaves-the-body-once
  (let [html (panel-html :comments [(assoc a-comment :text "GUIDANCE: no new deps")])]
    (is (string/includes? html "<span class=\"comment-tag\">GUIDANCE</span>"))
    (is (string/includes? html "no new deps"))
    (is (not (string/includes? html "GUIDANCE: no new deps"))
        "the keyword is shown once, as the pill — not again at the head of the body")))

(deftest a-comment-with-no-prefix-keeps-all-of-its-text
  (let [html (panel-html :comments [a-comment])]
    (is (not (string/includes? html "comment-tag")))
    (is (string/includes? html "plain remark"))))

(deftest the-log-is-a-dense-list-in-the-order-it-was-given
  (let [html (panel-html :comments [(assoc a-comment :id "1" :text "oldest")
                                    (assoc a-comment :id "2" :text "newest")])]
    (is (string/includes? html "comment-list"))
    (is (string/includes? html "<span class=\"comment-count\">2</span>"))
    (is (< (string/index-of html "oldest") (string/index-of html "newest"))
        "chronological, and this renderer does not reorder what the parser sorted")
    (is (string/includes? html "mlimotte") "attribution is what makes a comment usable")
    (is (string/includes? html "2026-08-17") "and so is when")))

(deftest an-issue-with-no-comments-is-still-commentable
  (let [html (panel-html :comments [])]
    (is (string/includes? html "panel-comments") "the section is there")
    (is (string/includes? html "comment-add") "and so is the way to add one")
    (is (not (string/includes? html "comment-list")) "with no empty list artifact")
    (is (not (string/includes? html "comment-count")))))

(deftest a-read-only-panel-offers-no-way-to-comment
  (let [html (panel-html :editable? false :comments [a-comment])]
    (is (string/includes? html "plain remark") "the log still reads")
    (is (not (string/includes? html "comment-add")))
    (is (not (string/includes? html "comment-editor"))))
  (is (not (string/includes? (panel-html :editable? false :comments []) "panel-comments"))
      "and with nothing to show it is a heading over nothing"))

(deftest the-add-box-hints-at-the-prefix-convention
  (let [html (panel-html :comments [])]
    (is (string/includes? html "comment-hint"))
    (is (string/includes? html "QUESTION:"))
    (is (string/includes? html "GUIDANCE:"))))

(deftest enter-is-data-in-the-comment-box-not-a-commit
  ;; a comment is prose; committing on Enter would truncate every multi-line one
  (let [html (panel-html :comments [])]
    (is (string/includes? html "evt.metaKey||evt.ctrlKey")
        "the keyboard commit is the modified chord")
    (is (string/includes? html "Add comment") "and the plain path is a button")))

(deftest hiding-comments-takes-the-whole-section
  (let [html (panel-html :hidden #{:comments} :comments [a-comment])]
    (is (not (string/includes? html "panel-comments")))
    (is (not (string/includes? html "plain remark")))
    (is (not (string/includes? html "comment-add")))
    (is (string/includes? html "Dependencies") "its neighbours are untouched")))

;; ── the copy control ────────────────────────────────────────────────────────

(deftest the-header-copy-control-is-offered-only-when-a-caller-supplies-one
  (is (not (string/includes? (panel-html) "copy-id"))
      "no expression, no control — this namespace generates none of its own")
  (is (string/includes? (panel-html :copy-js (fn [id] (str "COPY(" id ")")))
                        "COPY(mc-1)")))

;; ── the sticky identity strip ───────────────────────────────────────────────

(deftest the-identity-strip-holds-everything-that-says-which-issue-this-is
  ;; ui-conventions §9: the panel scrolls its own body, so the id, the title,
  ;; the labels and both exits ride in ONE sticky wrapper. Several stacked
  ;; stickies would need computed offsets, and the title wraps to a variable
  ;; number of lines.
  (let [html  (panel-html :dismiss-js "DISMISS" :copy-js (fn [id] (str "COPY(" id ")")))
        strip (re-find #"(?s)<div class=\"panel-sticky\">.*?</header>.*?(?=<dl)" html)]
    (is (some? strip))
    (doseq [part ["mc-1" "copy-id" "panel-fullpage" "panel-dismiss"
                  "panel-title" "A title" "panel-labels" "polish"]]
      (is (string/includes? strip part) (str part " is inside the strip")))
    (is (not (string/includes? strip "panel-meta"))
        "and the scrolling body is not")))

(deftest a-hidden-title-or-label-row-still-leaves-a-strip
  ;; hiddenFields subtracts rows; it must not leave a wrapper the CSS pins with
  ;; nothing in it but the header, nor drop the wrapper the header needs.
  (let [html (panel-html :dismiss-js "DISMISS" :hidden #{:title :labels})]
    (is (string/includes? html "panel-sticky"))
    (is (string/includes? html "panel-dismiss"))
    (is (not (string/includes? html "panel-title")))
    (is (not (string/includes? html "panel-labels")))))
