(ns mlimotte.monocle.beads.issue-test
  "Parsing bd's JSON into issue maps: sparse records, every field `--long`
   adds, and the status-aware date the list column shows."
  (:require [clojure.test :refer [deftest is testing]]
            [mlimotte.monocle.beads.issue :as issue]
            [mlimotte.monocle.test-fixtures :as fx]))

(deftest sparse-issue-parses
  (testing "only the always-present fields (bd omits empty fields entirely)"
    (let [parsed (issue/parse-issue {:id "x-1" :title "t" :status "open"
                                     :issue_type "task" :priority 2
                                     :created_at "2026-08-13T19:27:05Z"
                                     :updated_at "2026-08-13T19:27:05Z"})]
      (is (= "x-1" (:id parsed)))
      (is (= "task" (:type parsed)))
      (is (instance? java.time.Instant (:created-at parsed)))
      (is (not (contains? parsed :labels)) "absent stays absent — never []")
      (is (not (contains? parsed :assignee))))))

(deftest full-issue-parses
  (let [parsed (issue/parse-issue
                {:id "x-1" :title "t" :description "d" :design "dz"
                 :acceptance_criteria "a" :notes "n" :status "closed"
                 :priority 0 :issue_type "bug" :assignee "a" :owner "o"
                 :estimated_minutes 30 :created_at "2026-08-13T19:27:05Z"
                 :created_by "mlimotte" :updated_at "2026-08-13T19:45:37Z"
                 :started_at "2026-08-13T19:43:06Z"
                 :closed_at "2026-08-13T19:45:37Z" :close_reason "Closed"
                 :labels ["a" "b"] :parent "x" :comment_count 1
                 :dependency_count 2 :dependent_count 3
                 :dependencies [{:id "y" :title "yt" :status "open"
                                 :dependency_type "blocks"}]
                 :dependents [{:id "z" :title "zt" :status "closed"
                               :dependency_type "parent-child"}]})]
    (is (= "P0 is a long" (str "P" (:priority parsed) " is a long")))
    (is (= ["a" "b"] (:labels parsed)))
    (is (= "mlimotte" (:created-by parsed)) "created_by is an author, not a date")
    (is (string? (:created-by parsed)))
    (is (= "a" (:acceptance parsed)))
    (is (every? #(instance? java.time.Instant (get parsed %))
                [:created-at :updated-at :started-at :closed-at]))))

(deftest relations-reduced-to-four-keys
  (testing "bd show --long inlines whole records; only 4 keys survive (FR-031)"
    (let [parsed (issue/parse-issue
                  {:id "x" :dependencies
                   [{:id "y" :title "yt" :status "open" :dependency_type "blocks"
                     :description "SHOULD BE DISCARDED" :notes "ALSO"
                     :close_reason "AND THIS" :priority 1}]})]
      (is (= [{:id "y" :title "yt" :status "open" :relation "blocks"}]
             (:dependencies parsed))))))

(deftest list-edge-records-dropped
  (testing "bd list's dependencies are edge records with no id — dropped"
    (let [parsed (issue/parse-issue
                  {:id "x" :dependencies
                   [{:issue_id "x" :depends_on_id "y" :type "blocks"}]})]
      (is (not (contains? parsed :dependencies))))))

(deftest parse-show-unwraps-the-array
  (is (= "x" (:id (issue/parse-show [{:id "x"}]))))
  (is (nil? (issue/parse-show []))))

(deftest comments-shape-verified
  ;; shape verified against bd 1.0.3 (research.md O1)
  (let [[c] (issue/parse-comments
             [{:id "019f..." :issue_id "x-1" :author "mlimotte"
               :text "hello" :created_at "2026-08-13T20:06:43Z"}])]
    (is (= "mlimotte" (:author c)))
    (is (= "hello" (:text c)))
    (is (instance? java.time.Instant (:created-at c)))))

(deftest date-cell-branches-and-fallback
  (let [t #(java.time.Instant/parse %)]
    (is (= :closed (:event (issue/date-cell {:closed-at (t "2026-01-01T00:00:00Z")
                                             :created-at (t "2025-01-01T00:00:00Z")}))))
    (is (= :started (:event (issue/date-cell {:started-at (t "2026-01-01T00:00:00Z")
                                              :created-at (t "2025-01-01T00:00:00Z")}))))
    (is (= :created (:event (issue/date-cell {:created-at (t "2025-01-01T00:00:00Z")}))))
    (testing "a closed issue missing closed_at falls down the chain (FR-002c)"
      (let [cell (issue/date-cell {:status "closed"
                                   :started-at (t "2026-01-01T00:00:00Z")
                                   :created-at (t "2025-01-01T00:00:00Z")})]
        (is (= :started (:event cell)) "labels whichever date it settled on")))))

(deftest real-thread-snapshot-round-trips
  (let [parsed (issue/parse-list @fx/thread-issues)]
    (is (= 872 (count parsed)))
    (is (every? :id parsed))
    (is (every? #(instance? java.time.Instant (:created-at %)) parsed))
    (is (every? #(or (nil? (:labels %)) (seq (:labels %))) parsed)
        "labels are absent, never empty")
    (is (every? #(or (nil? (:created-by %)) (string? (:created-by %))) parsed))))
