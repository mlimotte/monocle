(ns mlimotte.monocle.beads.query-test
  "Filtering, sorting, and paging the assembled tree. The filter cases are
   compared against id sets real `bd` flags returned for the same snapshot —
   bd's semantics are authoritative, not our reading of them (FR-024c)."
  (:require [clojure.set :as set]
            [clojure.string :as string]
            [clojure.test :refer [deftest is testing]]
            [mlimotte.monocle.beads.client :as client]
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

;; ── ready work: bd ready's predicate, in-process ────────────────────────────

(def ^:private ready-fixture
  "One of every case bd's `ready` distinguishes (all measured 2026-08-17)."
  [{:id "plain"     :status "open"}
   {:id "blocked"   :status "open" :blocked-by #{"open-blocker"}}
   {:id "unblocked" :status "open" :blocked-by #{"done-blocker"}}
   {:id "waiting"   :status "open" :blocked-by #{"busy-blocker"}}
   {:id "child"     :status "open"}                    ; parent-child is not a blocker,
   {:id "epic"      :status "open"}                    ; so neither of these is held up
   {:id "dangling"  :status "open" :blocked-by #{"deleted-long-ago"}}
   {:id "wisp"      :status "open" :ephemeral true}
   {:id "busy-blocker" :status "in_progress"}
   {:id "deferred"  :status "deferred"}
   {:id "done-blocker" :status "closed"}
   {:id "open-blocker"  :status "open"}])

(defn- ready-ids [issues]
  (into #{} (comp (filter (query/ready-pred issues)) (map :id)) issues))

(deftest ready-is-open-unblocked-and-not-a-wisp
  (let [r (ready-ids ready-fixture)]
    (testing "open with nothing holding it up"
      (is (contains? r "plain"))
      (is (contains? r "child"))
      (is (contains? r "epic"))
      (is (contains? r "open-blocker") "being a blocker does not block you"))
    (testing "a blocker stops blocking only when it is CLOSED"
      (is (contains? r "unblocked") "closed blocker")
      (is (not (contains? r "blocked")) "open blocker")
      (is (not (contains? r "waiting")) "in_progress blocker still blocks"))
    (testing "a blocker id that resolves to nothing cannot be shown to block"
      (is (contains? r "dangling")))
    (testing "everything that is not open is out"
      (is (not (contains? r "busy-blocker")))
      (is (not (contains? r "deferred")))
      (is (not (contains? r "done-blocker"))))
    (testing "and a wisp is out — bd needs --include-ephemeral for those"
      (is (not (contains? r "wisp"))))))

(deftest ready-replaces-the-status-filter-and-composes-with-the-rest
  (let [issues [{:id "a" :status "open"  :type "bug"  :priority 1 :assignee "me"}
                {:id "b" :status "open"  :type "task" :priority 1 :assignee "me"}
                {:id "c" :status "closed" :type "bug" :priority 1 :assignee "me"}]
        ids    (fn [params]
                 (into #{} (comp (filter (query/filter-pred params issues)) (map :id))
                       issues))]
    (testing "a status selection is DISREGARDED under ready — bd ready is open-only"
      (is (= #{"a" "b"} (ids {:ready "1" :status "all"})))
      (is (= #{"a" "b"} (ids {:ready "1" :status "closed"}))
          "even one that would otherwise select nothing open"))
    (testing "the filters bd ready itself accepts still narrow"
      (is (= #{"a"} (ids {:ready "1" :type "bug"})))
      (is (= #{"a" "b"} (ids {:ready "1" :priority "1"})))
      (is (= #{} (ids {:ready "1" :assignee "someone-else"}))))
    (testing "without it the status filter is back in charge"
      (is (= #{"a" "b" "c"} (ids {:status "all"}))))))

(deftest the-1-arity-filter-pred-is-the-no-ready-form
  ;; query/filter-pred's other caller has no issue set to give it
  (is (= 2 (count (filter (query/filter-pred {:status "all"})
                          [{:id "a" :status "open"} {:id "b" :status "closed"}])))))

(deftest ready-runs-over-the-real-snapshot
  ;; 872 real issues with 621 dependency arrays: proves the parse and the join
  ;; hold up on shapes no synthetic fixture would think to build
  (let [issues (issue/parse-list @fx/thread-issues)
        r      (ready-ids issues)
        by-id  (into {} (map (juxt :id identity)) issues)]
    (is (seq r) "the snapshot has ready work in it")
    (doseq [id r]
      (is (= "open" (:status (by-id id))))
      (is (every? #(= "closed" (:status (by-id %) "closed"))
                  (:blocked-by (by-id id)))
          (str id " is ready, so every blocker it names is closed or gone")))))

;; ── the oracle: bd's own answer ─────────────────────────────────────────────

(defn- ready-scratch!
  "A workspace holding one of every shape `bd ready` distinguishes. Issues
   accumulate across runs, which is harmless: the assertion compares two views
   of WHATEVER the workspace holds rather than a hardcoded set."
  []
  (let [c   {:bd-bin "bd" :timeout-ms 20000}
        dir (str (System/getProperty "java.io.tmpdir") "/beads-itest-ready")
        mk  (fn [& args]
              (:id (issue/parse-write
                    (:out (client/run c dir (into ["create" "--json"] args))))))]
    (when-not (.isDirectory (java.io.File. dir ".beads"))
      (.mkdirs (java.io.File. dir))
      (assert (:ok? (client/run c dir ["init"] :json? false))))
    (let [blocker (mk "--title" "an open blocker")
          done    (mk "--title" "a blocker that gets closed")
          busy    (mk "--title" "a blocker in progress")
          epic    (mk "--title" "an epic" "--type" "epic")]
      (mk "--title" "plain open work")
      (mk "--title" "a wisp" "--ephemeral")
      (doseq [[child parent] [[(mk "--title" "blocked by an open one") blocker]
                              [(mk "--title" "blocked by a closed one") done]
                              [(mk "--title" "blocked by a busy one") busy]]]
        (client/run c dir ["dep" "add" child parent] :json? false))
      (client/run c dir ["dep" "add" (mk "--title" "a child of the epic") epic] :json? false)
      (client/run c dir ["close" "--reason" "done" "--" done] :json? false)
      (client/run c dir ["update" busy "--status" "in_progress" "--json"]))
    [c dir]))

(deftest ^:integration ready-pred-agrees-with-bd-ready
  ;; bd documents `ready` as "open issues with no active blockers" and warns in
  ;; the same breath that `bd list --ready` is NOT equivalent — so the only
  ;; trustworthy specification is bd's own output. This is the drift detector:
  ;; if bd changes what counts as ready, this fails instead of the grid quietly
  ;; showing the wrong work.
  (let [[c scratch] (ready-scratch!)]
    (doseq [dir [scratch (System/getProperty "user.dir")]]
      (let [listed (issue/parse-list (:out (client/run c dir ["list" "--all" "--json" "-n" "0"])))
            theirs (set (map :id (:out (client/run c dir ["ready" "--json" "-n" "0"]))))
            mine   (ready-ids listed)]
        (is (seq listed) (str dir " has issues to compare"))
        (is (= theirs mine)
            (str dir " — only bd: " (sort (set/difference theirs mine))
                 " / only ours: " (sort (set/difference mine theirs))))))))
