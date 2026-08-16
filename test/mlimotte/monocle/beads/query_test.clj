(ns mlimotte.monocle.beads.query-test
  "Filtering, sorting, and paging the assembled tree. The filter cases are
   compared against id sets real `bd` flags returned for the same snapshot —
   bd's semantics are authoritative, not our reading of them (FR-024c)."
  (:require [clojure.set :as set]
            [clojure.string :as string]
            [clojure.test :refer [deftest is testing]]
            [mlimotte.monocle.beads.issue :as issue]
            [mlimotte.monocle.beads.query :as query]
            [mlimotte.monocle.beads.tree :as tree]
            [mlimotte.monocle.test-fixtures :as fx]))

(def ^:private synthetic
  (tree/assemble
   [{:id "b" :title "Beta" :priority 1}
    {:id "b.1" :parent "b" :title "zz" :priority 0}
    {:id "b.2" :parent "b" :title "aa" :priority 2}
    {:id "a" :title "Alpha" :priority 2}
    {:id "c" :title "Gamma" :priority 0}]))

(deftest sort-reorders-roots-children-stay
  (let [sorted (query/sort-tree synthetic "title" "asc")]
    (is (= ["a" "b" "c"] (mapv :id sorted)) "roots reorder")
    (is (= ["b.2" "b.1"] (mapv :id (:children (second sorted))))
        "children sort among siblings by the same key, under their parent"))
  (let [by-pri (query/sort-tree synthetic "priority" "asc")]
    (is (= ["c" "b" "a"] (mapv :id by-pri)) "priority 0 is highest, sorts first")))

(deftest pagination-slices-roots-never-subtrees
  (let [pages (map #(query/paginate synthetic % 2) [1 2 3])]
    (is (= [["b" "a"] ["c"] []] (map #(mapv :id %) pages))
        "page size counts roots; boundaries fall between roots")
    (is (= 2 (count (:children (ffirst pages))))
        "a paged root keeps every descendant")))

(deftest filter-keeps-lineage-and-counts-matches
  (let [roots (tree/assemble [{:id "g"} {:id "g.1" :parent "g"}
                              {:id "g.1.1" :parent "g.1" :title "needle"}
                              {:id "other" :title "hay"}])
        kept  (query/filter-tree roots #(= "needle" (:title %)))
        rows  (tree/flatten-tree kept)]
    (is (= ["g" "g.1" "g.1.1"] (mapv :id rows))
        "ancestors retained, no-match subtree (other) dropped entirely")
    (is (= [false false true] (mapv :match? rows))
        "ancestors are context, not matches (FR-002f)")
    (is (= 1 (query/count-matches kept)) "the count counts matches only")
    (is (= ["g.1.1"] (mapv :id (query/matches kept)))
        "matches returns the matching nodes, context excluded")
    (is (= "g.1.1" (:id (query/sole-match kept)))
        "exactly one match — the caller opens it")))

(deftest sole-match-is-nil-unless-there-is-exactly-one
  (let [roots (tree/assemble [{:id "a" :title "needle"} {:id "b" :title "needle"}
                              {:id "c" :title "hay"}])]
    (is (nil? (query/sole-match (query/filter-tree roots #(= "needle" (:title %)))))
        "two matches is not an answer")
    (is (nil? (query/sole-match (query/filter-tree roots #(= "gold" (:title %)))))
        "no match is not an answer")
    (is (= "c" (:id (query/sole-match (query/filter-tree roots #(= "hay" (:title %)))))))))

(deftest an-id-in-the-search-box-is-a-jump-not-a-filter
  (let [issues [{:id "thread-xyz" :status "closed" :title "Gone"}
                {:id "thread-abc" :status "open" :title "thread-xyz mentioned here"}]]
    (testing "exact, case-insensitive, and the caller's params are already trimmed"
      (is (= "thread-xyz" (:id (query/id-jump "thread-xyz" issues))))
      (is (= "thread-xyz" (:id (query/id-jump "THREAD-XYZ" issues))))
      (is (= "thread-xyz" (:id (query/id-jump "  thread-xyz  " issues)))))
    (testing "no jump when nothing carries that id outright"
      (is (nil? (query/id-jump "thread" issues)) "a prefix is not a name")
      (is (nil? (query/id-jump "xyz" issues)) "nor is a suffix")
      (is (nil? (query/id-jump "" issues)))
      (is (nil? (query/id-jump nil issues))))
    (testing "the jump predicate selects that issue and only that issue"
      (let [pred (query/id-jump-pred "thread-xyz")]
        (is (true? (pred (first issues))))
        (is (false? (pred (second issues))))
        (is (= ["thread-xyz"]
               (mapv :id (query/matches (query/filter-tree (tree/assemble issues) pred))))
            "a closed issue is reachable by id — no status filter is consulted")))))

;; ── bd's flag semantics are authoritative (FR-024c) ─────────────────────────
;; Compared against id sets captured from real `bd list` flags at the same
;; moment as the issue snapshot (test/fixtures/bd-filter-sets.json).

(def ^:private thread-roots
  (delay (tree/assemble (issue/parse-list @fx/thread-issues))))

(defn- match-ids [params]
  (->> (query/filter-tree @thread-roots (query/filter-pred params))
       tree/flatten-tree
       (filter :match?)
       (map :id)
       sort
       vec))

(deftest filters-match-bd-semantics
  (let [sets @fx/bd-filter-sets]
    (is (= (get sets "default-set") (match-ids {}))
        "no params = bd's default set (closed excluded)")
    (is (= (get sets "label-US1-all") (match-ids {:label "US1" :status "all"}))
        "--label is AND / has-label")
    ;; :q matches title OR id — bd --title-contains remains authoritative for
    ;; the title half, so its result is a SUBSET of :q's (FR-024c + FR-003)
    (is (set/subset? (set (get sets "title-contains-panel-all"))
                     (set (match-ids {:q "panel" :status "all"})))
        "every --title-contains match is a :q match")
    (is (= (match-ids {:q "PANEL" :status "all"}) (match-ids {:q "panel" :status "all"}))
        "case-insensitivity")
    (is (= (get sets "status-open-type-task") (match-ids {:status "open" :type "task"})))
    (is (= (get sets "priority-1-all") (match-ids {:priority "1" :status "all"})))))

(deftest q-matches-id-substrings
  (let [hits    (set (match-ids {:q "biuh" :status "all"}))
        all-ids (map :id (tree/flatten-tree @thread-roots))]
    (is (contains? hits "thread-biuh") "a bare id fragment finds the issue")
    (is (every? hits (filter #(string/includes? % "biuh") all-ids))
        "every id containing the fragment matches")
    (is (contains? (set (match-ids {:q "thread-biuh.5" :status "all"})) "thread-biuh.5")
        "a full id matches too")))

(deftest date-sort-orders-by-displayed-value
  (let [sorted (query/sort-tree @thread-roots "date" "desc")
        ats    (map #(:at (issue/date-cell %)) sorted)]
    (is (every? (fn [[a b]] (or (nil? a) (nil? b) (not (neg? (compare a b)))))
                (partition 2 1 ats))
        "roots ordered by the value each row actually displays (FR-021a)")))
