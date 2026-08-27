(ns mlimotte.monocle.beads.issue-test
  "Parsing bd's JSON into issue maps: sparse records, every field `--long`
   adds, and the status-aware date the list column shows."
  (:require [clojure.set :as set]
            [clojure.string :as string]
            [clojure.test :refer [deftest is testing]]
            [mlimotte.monocle.beads.client :as client]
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

(deftest dep-edges-keep-what-dependencies-drops
  ;; monocle-8rd. The same array answers three questions; :dependencies is the
  ;; one with nothing to render on the list path, and it stays absent there.
  (testing "bd list's EDGE records become directed, typed edges"
    (let [parsed (issue/parse-issue
                  {:id "x-1" :dependencies
                   [{:issue_id "x-1" :depends_on_id "x-2" :type "blocks"}
                    {:issue_id "x-1" :depends_on_id "epic" :type "parent-child"}]})]
      (is (not (contains? parsed :dependencies)) "still nothing to render")
      (is (= [{:from "x-2" :to "x-1" :kind :blocks}
              {:from "epic" :to "x-1" :kind :parent-child}]
             (:dep-edges parsed)))))
  (testing "direction: the thing depended UPON is :from, so it ranks above"
    ;; the one thing a reader will second-guess, so it is asserted alone
    (is (= "x-2" (-> (issue/parse-issue
                      {:id "x-1" :dependencies
                       [{:issue_id "x-1" :depends_on_id "x-2" :type "blocks"}]})
                     :dep-edges first :from))))
  (testing "bd show --long's FULL records, where the record IS the far end"
    (is (= [{:from "x-2" :to "x-1" :kind :blocks}]
           (:dep-edges (issue/parse-issue
                        {:id "x-1" :dependencies
                         [{:id "x-2" :title "B" :status "open"
                           :dependency_type "blocks"}]})))))
  (testing "no dependencies leaves the key absent, like every other empty"
    (is (not (contains? (issue/parse-issue {:id "x-1"}) :dep-edges)))))

(deftest dep-edges-did-not-disturb-blocked-by
  ;; The whole risk of touching this namespace: query/ready-pred rides on
  ;; :blocked-by, and the `ready` filter is the DEFAULT view. Same input,
  ;; same two answers as before parse-edges existed.
  (let [m {:id "x-1" :dependencies [{:issue_id "x-1" :depends_on_id "x-2" :type "blocks"}
                                    {:issue_id "x-1" :depends_on_id "epic" :type "parent-child"}
                                    {:issue_id "x-1" :depends_on_id "x-3" :type "blocks"}]}
        parsed (issue/parse-issue m)]
    (is (= #{"x-2" "x-3"} (:blocked-by parsed)) "parent-child still does not block")
    (is (not (contains? parsed :dependencies)) "list edge records still render nothing")))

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

(deftest comments-come-back-oldest-first
  ;; The order is established by the parser, not taken on trust from bd.
  (is (= ["a" "b" "c"]
         (mapv :text (issue/parse-comments
                      [{:text "c" :created_at "2026-08-13T20:06:45Z"}
                       {:text "a" :created_at "2026-08-13T20:06:43Z"}
                       {:text "b" :created_at "2026-08-13T20:06:44Z"}])))))

(deftest comments-in-the-same-second-are-ordered-by-their-uuidv7-id
  ;; bd reports created_at to the SECOND (measured 2026-08-17: two comments
  ;; added in one second come back with identical timestamps), so the timestamp
  ;; alone cannot order them. The ids are UUIDv7 — time-ordered by construction.
  (let [at "2026-08-17T13:13:03Z"]
    (is (= ["first" "second"]
           (mapv :text (issue/parse-comments
                        [{:id "01a00fda-a773-7850-9c7e-261d6c26d11b"
                          :text "second" :created_at at}
                         {:id "01a00fda-a5e6-727c-9dbf-c459d1d6dac6"
                          :text "first" :created_at at}]))))))

(deftest a-comment-missing-its-timestamp-still-parses
  ;; bd never omits created_at, but a sort that throws on a sparse record would
  ;; take the whole panel down for one malformed entry.
  (is (= ["undated" "dated"]
         (mapv :text (issue/parse-comments
                      [{:text "dated" :created_at "2026-08-13T20:06:43Z"}
                       {:text "undated"}])))))

;; ── blockers: the one derived key ───────────────────────────────────────────

(deftest blockers-parse-from-both-wire-shapes
  (testing "bd list gives EDGE records — depends_on_id + type"
    (is (= #{"x-2"} (:blocked-by (issue/parse-issue
                                  {:id "x-1"
                                   :dependencies [{:issue_id "x-1" :depends_on_id "x-2"
                                                   :type "blocks"}]})))))
  (testing "bd show --long gives FULL records — id + dependency_type"
    (is (= #{"x-2"} (:blocked-by (issue/parse-issue
                                  {:id "x-1"
                                   :dependencies [{:id "x-2" :title "B" :status "open"
                                                   :dependency_type "blocks"}]}))))))

(deftest parent-child-is-not-a-blocker
  ;; measured: bd reports an open child of an open epic as ready
  (let [i (issue/parse-issue {:id "x-1"
                              :dependencies [{:issue_id "x-1" :depends_on_id "epic"
                                              :type "parent-child"}
                                             {:issue_id "x-1" :depends_on_id "x-9"
                                              :type "blocks"}]})]
    (is (= #{"x-9"} (:blocked-by i)) "only the blocks edge counts"))
  (is (not (contains? (issue/parse-issue
                       {:id "x-1" :dependencies [{:issue_id "x-1" :depends_on_id "epic"
                                                  :type "parent-child"}]})
                      :blocked-by))
      "blocked by nothing leaves the key absent, like every other empty"))

(deftest ephemeral-rides-through-the-parser
  ;; bd's `ready` excludes wisps, so the flag has to survive the parse
  (is (true? (:ephemeral (issue/parse-issue {:id "w" :ephemeral true}))))
  (is (not (contains? (issue/parse-issue {:id "x"}) :ephemeral))
      "an ordinary issue carries no such key"))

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

;; --- the write half (002) ---------------------------------------------------

(def ^:private update-json
  "Captured verbatim from `bd update tst-77v --title \"new title\" --json`
   against bd 1.0.3 on 2026-08-15. An ARRAY of one SHORT record."
  [{:id "tst-77v" :title "new title" :status "open" :priority 2
    :issue_type "task" :owner "mslimotte@gmail.com"
    :created_at "2026-08-15T19:36:54Z" :created_by "mlimotte"
    :updated_at "2026-08-15T19:36:54Z"}])

(def ^:private create-json
  "Captured verbatim from `bd create --title … --json`. A bare OBJECT, not an
   array, and it carries schema_version (which is not an issue field)."
  {:assignee "alice" :created_at "2026-08-15T19:37:41.358991Z"
   :created_by "mlimotte" :description "desc here" :id "tst-6og"
   :issue_type "feature" :owner "mslimotte@gmail.com" :priority 1
   :schema_version 1 :status "open" :title "created via flag"
   :updated_at "2026-08-15T19:37:41.358991Z"})

(deftest write-record-parses-both-wire-shapes
  (testing "bd update returns an array of one"
    (is (= "tst-77v" (:id (issue/parse-write update-json)))))
  (testing "bd create returns a bare object"
    (let [parsed (issue/parse-write create-json)]
      (is (= "tst-6og" (:id parsed)))
      (is (= "feature" (:type parsed)))
      (is (nil? (:schema-version parsed)) "schema_version is not an issue field")))
  (testing "empty output is nil, not a blank record"
    (is (nil? (issue/parse-write [])))
    (is (nil? (issue/parse-write nil)))))

(deftest write-record-omits-are-absent-not-nil
  ;; The short record cannot re-render the panel — FR-003 makes the follow-up
  ;; `bd show --long` a correctness requirement. A caller must be FORCED to
  ;; notice, so the omitted keys must be absent rather than nil-filled.
  (let [parsed (issue/parse-write update-json)]
    (doseq [k [:labels :acceptance :close-reason :closed-at :started-at :parent
               :description :design :notes]]
      (is (not (contains? parsed k)) (str k " must be absent, not nil")))))

(deftest ^:integration dep-edges-agree-with-bds-own-graph-export
  ;; The drift detector for monocle-8rd, following the pattern of
  ;; query-test/ready-pred-agrees-with-bd-ready: `parse-edges` reimplements bd's
  ;; view of the dependency graph out of `bd list`'s edge records, so the only
  ;; trustworthy specification is bd's own output. `bd list --format=digraph`
  ;; prints one "<from> <to>" line per edge — it is used HERE and nowhere near
  ;; the render path, which makes one bd call per page and must keep doing so.
  (let [c   {:bd-bin "bd" :timeout-ms 10000}
        dir (System/getProperty "user.dir")
        ours (into #{}
                   (comp (mapcat :dep-edges)
                         ;; the digraph export is dependencies; :parent-child
                         ;; restates :parent and is drawn from that instead
                         (remove #(= :parent-child (:kind %)))
                         (map (juxt :to :from)))
                   (issue/parse-list (:out (client/run c dir ["list" "--all" "--json" "-n" "0"]))))
        theirs (into #{}
                     (comp (map string/trim)
                           (remove string/blank?)
                           (map #(vec (string/split % #"\s+")))
                           (map (fn [[a b]] [a b])))
                     (string/split-lines
                      (:out (client/run c dir ["list" "--all" "-n" "0" "--format" "digraph"]
                                        :json? false))))]
    (is (seq ours) "there are edges to compare")
    ;; SUBSET, not equality, and deliberately: the digraph export carries the
    ;; parent-child pairs too, and those are drawn from :parent instead (see
    ;; beads.graph), so `theirs` is a superset by construction. What this
    ;; catches is the direction flipping or an edge being invented — the two
    ;; ways parse-edges could silently stop describing bd's graph.
    (is (empty? (set/difference ours theirs))
        (str "edges we report that bd does not: "
             (sort (set/difference ours theirs))))))
