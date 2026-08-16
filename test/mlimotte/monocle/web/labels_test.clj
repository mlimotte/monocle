(ns mlimotte.monocle.web.labels-test
  "Pinned labels: the pill's color and ink, the ordering, and the grouped
   chooser options. Pure rendering — nothing runs."
  (:require [clojure.string :as string]
            [clojure.test :refer [deftest is testing]]
            [hiccup2.core :as h]
            [mlimotte.monocle.web.labels :as labels]))

(defn- render [el] (str (h/html el)))

(def ^:private pinned
  [{:name "polish" :color "#f5c542"}
   {:name "agent-candidate" :color "#6f42c1"}
   {:name "needs-triage"}])

;; ── normalize: the one gate between the config file and every renderer ──────

(deftest an-entry-may-be-a-bare-name-or-a-map
  ;; both spellings a hand-edited JSON file will actually contain
  (is (= [{:name "polish" :color "#f5c542"} {:name "agent-candidate"}]
         (labels/normalize [{:name "polish" :color "#f5c542"} "agent-candidate"]))))

(deftest declaration-order-is-the-display-order
  (is (= ["b" "a"] (map :name (labels/normalize ["b" "a"])))))

(deftest nothing-configured-is-an-empty-list-not-an-error
  (is (= [] (labels/normalize nil)))
  (is (= [] (labels/normalize [])))
  (testing "and neither is a value of the wrong shape entirely"
    ;; a hand-edited file can hold anything; one bad line must not cost the
    ;; user the whole feature, and must not throw on a page render
    (is (= [] (labels/normalize "polish")))
    (is (= [] (labels/normalize {:name "polish"})))))

(deftest a-blank-name-is-not-a-label
  (is (= [] (labels/normalize ["" "   " {:name nil} {:color "#fff"}]))))

(deftest duplicates-keep-the-first
  (is (= [{:name "polish" :color "#111111"}]
         (labels/normalize [{:name "polish" :color "#111111"}
                            {:name "polish" :color "#222222"}]))))

(deftest names-are-trimmed
  (is (= [{:name "polish"}] (labels/normalize ["  polish  "]))))

(deftest a-color-that-is-not-hex-is-dropped-and-the-label-still-pins
  ;; The value lands in a `style` attribute, so anything that can carry a `;`
  ;; or a `(` is CSS injection rather than a color. A typo must cost the pill
  ;; its color, never the label its place.
  (doseq [bad ["red" "rgb(1,2,3)" "#12345g" "#f5c542; background:url(x)"
               "" nil 42 "#12"]]
    (is (= [{:name "polish"}] (labels/normalize [{:name "polish" :color bad}]))
        (str "rejected: " (pr-str bad)))))

(deftest every-hex-form-is-accepted-and-lower-cased
  (doseq [good ["#FFF" "#ffff" "#F5C542" "#f5c542aa"]]
    (is (= [{:name "p" :color (string/lower-case good)}]
           (labels/normalize [{:name "p" :color good}])))))

(def ^:private idx (labels/by-name pinned))

;; ── the pill ────────────────────────────────────────────────────────────────

(deftest an-unpinned-label-renders-exactly-what-it-always-did
  ;; the whole feature is opt-in: with no config, nothing about a pill changes
  (let [html (render (labels/pill (labels/by-name nil) "whatever"))]
    (is (string/includes? html "class=\"label-pill\""))
    (is (not (string/includes? html "style=")) "no inline style without a color")
    (is (not (string/includes? html "pinned")))))

(deftest a-pinned-label-is-marked-even-with-no-color-configured
  (let [html (render (labels/pill idx "needs-triage"))]
    (is (string/includes? html "class=\"label-pill pinned\""))
    (is (not (string/includes? html "style="))
        "the class carries the default pinned pill; no style attribute to write")))

(deftest a-configured-color-overrides-the-pill-tokens-inline
  ;; §7 licenses an inline style for a data-driven value, and this one comes
  ;; from a config file — it cannot be a stylesheet rule.
  (let [html (render (labels/pill idx "polish"))]
    (is (string/includes? html "--mc-pill-bg:#f5c542"))
    (is (string/includes? html "--mc-pill-fg:var(--mc-pill-ink-dark)")
        "dark ink on a light yellow")))

(deftest the-ink-is-picked-from-luminance-not-from-a-channel-average
  ;; a plain average calls #ffff00 dark and puts white text on yellow
  (is (labels/light-bg? "#ffff00"))
  (is (labels/light-bg? "#ffffff"))
  (is (not (labels/light-bg? "#000000")))
  (is (not (labels/light-bg? "#6f42c1")) "saturated purple takes light ink")
  (testing "the short forms are read the same way"
    (is (labels/light-bg? "#ff0"))
    (is (not (labels/light-bg? "#000")))
    (is (not (labels/light-bg? "#000f")) "alpha is ignored, not read as a channel")))

(deftest label-text-is-still-escaped
  (is (string/includes? (render (labels/pill idx "<script>")) "&lt;script&gt;")))

;; ── ordering ────────────────────────────────────────────────────────────────

(deftest pinned-labels-sort-first-in-config-order
  (is (= ["polish" "agent-candidate" "zebra" "apple"]
         (labels/ordered pinned ["zebra" "apple" "agent-candidate" "polish"]))
      "config order among the pinned; arrival order among the rest"))

(deftest without-config-the-order-is-untouched
  (is (= ["zebra" "apple"] (labels/ordered nil ["zebra" "apple"]))))

;; ── chooser options ─────────────────────────────────────────────────────────

(deftest a-chooser-puts-the-pinned-labels-in-their-own-group-first
  (let [[a b :as groups] (labels/chooser-options pinned ["zebra" "polish" "apple"])]
    (is (= 2 (count groups)))
    (is (= "Pinned" (:group a)))
    (is (= [["polish" "polish"] ["agent-candidate" "agent-candidate"]
            ["needs-triage" "needs-triage"]]
           (:options a))
        "every configured label is offered, in use or not")
    (is (= "In use" (:group b)))
    (is (= [["apple" "apple"] ["zebra" "zebra"]] (:options b))
        "sorted, and a pinned label is not repeated here")))

(deftest an-empty-group-is-omitted-rather-than-rendered-empty
  (is (= ["In use"] (map :group (labels/chooser-options nil ["a"]))))
  (is (= ["Pinned"] (map :group (labels/chooser-options pinned nil))))
  (is (= [] (labels/chooser-options nil nil))))

(deftest labels-already-applied-drop-out-of-both-groups
  ;; offering to add a label the issue already has is offering a no-op
  (let [groups (labels/chooser-options pinned ["zebra" "apple"] ["polish" "apple"])]
    (is (= [["agent-candidate" "agent-candidate"] ["needs-triage" "needs-triage"]]
           (:options (first groups))))
    (is (= [["zebra" "zebra"]] (:options (second groups))))))

;; ── datalist values ─────────────────────────────────────────────────────────

(deftest the-datalist-leads-with-the-pinned-values
  ;; a <datalist> has no groups, so ordering is the only signal it has
  (is (= ["polish" "agent-candidate" "needs-triage" "apple" "zebra"]
         (labels/suggestion-values pinned ["zebra" "apple"])))
  (testing "deduplicated across the two sources, and blanks dropped"
    (is (= ["polish" "agent-candidate" "needs-triage" "apple"]
           (labels/suggestion-values pinned ["polish" "apple" "" nil]))))
  (testing "nil rather than an empty datalist"
    (is (nil? (labels/suggestion-values nil nil)))))
