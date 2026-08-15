(ns mlimotte.monocle.beads.client-test
  "^:integration — shells out to a real `bd`. Run with
   `clojure -M:test-integration` (NEVER `-M:test -i :integration` — the runner
   ANDs inclusion with exclusion and silently selects zero tests).

   Uses a persistent scratch workspace under the system temp dir, created with
   `bd init` on first run and reused after, so repeated runs don't accumulate
   Dolt databases."
  (:require [clojure.java.io :as io]
            [clojure.set :as set]
            [clojure.test :refer [deftest is testing]]
            [mlimotte.monocle.beads.client :as client]
            [mlimotte.monocle.beads.issue :as issue]))

(def ^:private c {:bd-bin "bd" :timeout-ms 10000})

(def ^:private repo-dir (System/getProperty "user.dir"))

(defn- scratch-ws!
  "A real Beads workspace under the temp dir, initialized once and reused.
   The name must NOT share the repo's issue-id prefix."
  []
  (let [dir (str (System/getProperty "java.io.tmpdir") "/beads-itest-scratch")]
    (when-not (.isDirectory (io/file dir ".beads"))
      (.mkdirs (io/file dir))
      (let [res (client/run c dir ["init"] :json? false)]
        (assert (:ok? res) (str "bd init failed: " res))))
    dir))

(deftest ^:integration workspace-selected-by-dir
  (testing "two :dir values → two different workspaces' issues (research.md M1)"
    (let [here    (client/run c repo-dir ["list" "--all" "--json" "-n" "5"])
          scratch (client/run c (scratch-ws!) ["list" "--all" "--json" "-n" "5"])
          ids     (fn [r] (set (map :id (:out r))))]
      (is (:ok? here))
      (is (:ok? scratch))
      (is (seq (ids here)))
      (is (empty? (set/intersection (ids here) (ids scratch)))
          "different :dir → disjoint issue sets"))))

(deftest ^:integration non-zero-exit-returns-exit-kind
  (let [res (client/run c repo-dir ["nonsense-subcommand"])]
    (is (not (:ok? res)))
    (is (= :exit (:kind res)))
    (is (seq (:stderr res)) "stderr is part of the error surface (FR-005)")
    (is (vector? (:cmd res)))))

(deftest ^:integration timeout-kills-and-reports
  (let [res (client/run (assoc c :timeout-ms 1) repo-dir ["list" "--json"])]
    (is (not (:ok? res)))
    (is (= :timeout (:kind res)))))

(deftest ^:integration unparseable-output-returns-parse-kind
  ;; bd --version emits plain text; asking run to parse it as JSON must fail soft
  (let [res (client/run c repo-dir ["--version"])]
    (is (not (:ok? res)))
    (is (= :parse (:kind res)))))

(deftest ^:integration spawn-failure-never-throws
  (let [res (client/run {:bd-bin "definitely-not-a-command" :timeout-ms 1000}
                        repo-dir ["list"])]
    (is (not (:ok? res)))
    (is (= :exit (:kind res)))))

(deftest ^:integration comment-shape-matches-the-verified-contract
  ;; resolves research.md O1: create a real comment, read it back, prove the
  ;; field names parse-comments depends on
  (let [dir (scratch-ws!)
        _   (when (empty? (:out (client/run c dir ["list" "--all" "--json" "-n" "1"])))
              (client/run c dir ["create" "--title=itest issue" "--type=task" "--priority=2"]
                          :json? false))
        id  (-> (client/run c dir ["list" "--all" "--json" "-n" "1"]) :out first :id)
        _   (client/run c dir ["comments" "add" id "integration probe"] :json? false)
        res (client/comments c dir id)]
    (is (:ok? res))
    (let [parsed (issue/parse-comments (:out res))
          probe  (last parsed)]
      (is (seq parsed))
      (is (string? (:author probe)))
      (is (string? (:text probe)))
      (is (instance? java.time.Instant (:created-at probe))))
    (testing "and `bd show --long` inlines that SAME array — the panel reads it
              from there and never forks a second time"
      (let [shown (issue/parse-show (:out (client/show-issue c dir id)))]
        (is (= (issue/parse-comments (:out res)) (:comments shown))
            "every comment, in order — if this fails the panel is showing a
             truncated list and issue-panel must call client/comments again")))))

(deftest ^:integration show-long-provides-what-list-cannot
  ;; --long is mandatory: without it bd omits acceptance_criteria, labels,
  ;; parent, started_at, close_reason, closed_at (contracts/bd-cli.md)
  (let [id  (-> (client/run c repo-dir ["list" "--all" "--json" "-n" "1"]) :out first :id)
        res (client/show-issue c repo-dir id)]
    (is (:ok? res))
    (is (some? (issue/parse-show (:out res))))))
