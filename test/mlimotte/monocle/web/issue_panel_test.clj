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
    (is (string/includes? html "blocks"))
    (is (string/includes? html "Blocker") "id, status and title all present")
    (is (string/includes? html "closed"))))

(deftest the-relationship-column-is-dropped-when-no-relative-has-one
  (let [html (render (panel/render {:ws ws :query "?page=1" :comments []
                                    :issue (dissoc an-issue :dependencies)}))]
    (is (string/includes? html "mc-3"))
    (is (not (string/includes? html "rel-kind"))
        "an all-blank column is a column of noise")))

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
