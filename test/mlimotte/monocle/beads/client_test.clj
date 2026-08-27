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
            [mlimotte.monocle.beads.issue :as issue]
            [mlimotte.monocle.web.kvstore :as kvstore]))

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

;; --- the write half (002) ---------------------------------------------------
;; Writes NEVER run against the repo's own tracker (quickstart.md): every test
;; below uses the scratch workspace.

(deftest ^:integration vocabulary-shape-holds-against-a-real-bd
  ;; The two arrays of each command do not agree on shape — `custom_types` is a
  ;; list of strings while every other array is a list of objects. If bd
  ;; changes that, this fails here rather than silently offering a chooser with
  ;; the workspace's custom values missing.
  (let [dir   (scratch-ws!)
        store (kvstore/atom-store)]
    (client/run c dir ["config" "set" "status.custom" "in_review:active"] :json? false)
    (client/run c dir ["config" "set" "types.custom" "research"] :json? false)
    (let [ss (client/statuses c store dir)
          ts (client/types c store dir)]
      (is (every? string? ss))
      (is (set/subset? #{"open" "in_progress" "blocked" "closed"} (set ss))
          "the built-ins bd documents")
      (is (some #{"in_review"} ss) "custom_statuses are objects carrying :name")
      (is (some #{"research"} ts) "custom_types are BARE STRINGS — both shapes must parse")
      (is (set/subset? #{"task" "bug" "epic"} (set ts))))))

(defn- seed!
  "A fresh issue in the scratch workspace, returning its id. Writes NEVER run
   against the repo's own tracker."
  [dir title]
  (let [res (client/create-issue! c dir {:title title})]
    (assert (= :written (:outcome res)) (str "seed failed: " res))
    (:id (issue/parse-write (:out res)))))

(defn- stored
  [dir id]
  (issue/parse-show (:out (client/show-issue c dir id))))

(deftest ^:integration a-write-changes-one-field-and-leaves-the-rest
  ;; FR-002 + FR-005: two writers touching DIFFERENT fields of one issue must
  ;; both survive. This is SC-005 stated as a test.
  (let [dir (scratch-ws!)
        id  (seed! dir "write probe")]
    (is (= :written (:outcome (client/update-issue! c dir id :assignee "alice"))))
    (is (= :written (:outcome (client/update-issue! c dir id :notes "some notes"))))
    (is (= :written (:outcome (client/update-issue! c dir id :title "renamed"))))
    (let [i (stored dir id)]
      (is (= "renamed" (:title i)))
      (is (= "alice" (:assignee i)) "the earlier write survived a later one")
      (is (= "some notes" (:notes i))))))

(deftest ^:integration a-leading-dash-value-is-stored-verbatim
  ;; research M1, against the real flag parser rather than our belief about it.
  (let [dir (scratch-ws!)
        id  (seed! dir "argv probe")]
    (is (= :written (:outcome (client/update-issue! c dir id :title "--db=/tmp/evil.db"))))
    (is (= "--db=/tmp/evil.db" (:title (stored dir id)))
        "stored as text — and --db was not honoured, or this workspace's issue
         would not be readable at all")))

(deftest ^:integration bd-rejects-a-bad-value-on-stdout-and-we-classify-it
  ;; The contract said write failures are "prose on stderr"; measured, bd puts
  ;; a rejected write's reason in JSON on STDOUT and leaves stderr empty. If
  ;; that ever flips, this fails instead of the user seeing a blank message.
  (let [dir (scratch-ws!)
        id  (seed! dir "reject probe")]
    (let [res (client/update-issue! c dir id :title "")]
      (is (= :invalid (:outcome res)))
      (is (re-find #"title" (str (:message res)))))
    (let [res (client/update-issue! c dir id :status "bogus")]
      (is (= :invalid (:outcome res)))
      (is (re-find #"invalid status" (str (:message res)))))
    (testing "and an unknown id is a not-found, not a failure"
      (is (= :not-found (:outcome (client/update-issue! c dir "tst-nosuchissue" :title "x")))))))

(deftest ^:integration closing-records-the-reason-the-user-typed
  ;; research M4 / FR-022 / SC-009: the ONLY close path records a real reason.
  (let [dir (scratch-ws!)
        id  (seed! dir "close probe")]
    (is (= :written (:outcome (client/close-issue! c dir id "superseded by the new plan"))))
    (let [i (stored dir id)]
      (is (= "closed" (:status i)))
      (is (= "superseded by the new plan" (:close-reason i)))
      (is (some? (:closed-at i)) "the tracker stamps the close date"))
    (testing "reopening runs through the ordinary status editor (FR-030, first half)"
      (is (= :written (:outcome (client/update-issue! c dir id :status "open"))))
      (is (= "open" (:status (stored dir id)))))
    (testing "and bd CLEARS the close reason on reopen, which is why FR-030 was
              amended rather than worked around (FR-030a)"
      ;; Measured 2026-08-15 against bd 1.0.3: `bd update --status open` on a
      ;; closed issue drops both close_reason and closed_at. Monocle holds no
      ;; cache of issue data (Principle I.2), so it cannot show what the
      ;; tracker no longer has, and a reopened issue shows no reason at all.
      ;;
      ;; This assertion is the tripwire: a future bd that PRESERVES the reason
      ;; fails HERE, loudly, so FR-030 gets reinstated instead of quietly
      ;; staying amended (docs/decisions.md 2026-08-16).
      (let [i (stored dir id)]
        (is (nil? (:close-reason i)))
        (is (nil? (:closed-at i)))))
    (testing "the path we must NEVER use records no reason at all"
      (let [other (seed! dir "status-closed probe")]
        (client/update-issue! c dir other :status "closed")
        (is (nil? (:close-reason (stored dir other)))
            "this is why FR-027 removes `closed` from the status editor")))))

(deftest ^:integration labels-are-added-and-removed-one-at-a-time
  (let [dir (scratch-ws!)
        id  (seed! dir "label probe")]
    (client/add-label! c dir id "keep")
    (is (= :written (:outcome (client/add-label! c dir id "has space")))
        "research M5: labels accept spaces, so there is no character validation")
    (testing "adding a label twice is not an error and does not duplicate it (FR-043)"
      (is (= :written (:outcome (client/add-label! c dir id "has space"))))
      (is (= 1 (count (filter #{"has space"} (:labels (stored dir id)))))))
    (testing "removal takes exactly one label (FR-039)"
      (is (= :written (:outcome (client/remove-label! c dir id "has space"))))
      (is (= ["keep"] (:labels (stored dir id)))))
    (testing "removing the last label leaves the key ABSENT, not an empty list"
      (client/remove-label! c dir id "keep")
      (is (not (contains? (stored dir id) :labels))))))

(deftest ^:integration the-ceiling-is-the-tracker-column-and-we-refuse-first
  ;; research M2. The point of checking first is the message: bd's own is
  ;; `Error 1105: string 'xxx…' too long`, quoting the whole value back.
  (let [dir     (scratch-ws!)
        id      (seed! dir "ceiling probe")
        limited (assoc c :max-field-bytes 65535)]
    (testing "60 000 characters go through argv fine — argv is not the constraint"
      (is (= :written (:outcome (client/update-issue!
                                 limited dir id :notes (apply str (repeat 60000 "x")))))))
    (testing "past the ceiling we refuse before forking, with our own words"
      (let [res (client/update-issue! limited dir id :notes (apply str (repeat 65536 "x")))]
        (is (= :invalid (:outcome res)))
        (is (re-find #"65536 bytes" (str (:message res))))
        (is (nil? (:cmd res)))))
    (testing "the tracker's own wall MOVED — our ceiling is now policy, not a mirror"
      ;; Under bd 1.0.3 this write reached bd and came back
      ;; `Error 1105: string 'xxx…' too long` — the Dolt TEXT column at 65535,
      ;; which is where MAX_FIELD_BYTES got its value (research M2).
      ;;
      ;; Measured again 2026-08-27 against bd 1.2.2 / Dolt 2.3.1: 65536 bytes
      ;; are ACCEPTED, and so are 1 000 000. The column widened, so 65535 no
      ;; longer describes the tracker — it is a deliberate cap of ours that
      ;; bd would not impose. This assertion is INVERTED from what it was;
      ;; the pre-check above is what still carries the feature's value.
      (let [res (client/update-issue! (dissoc c :max-field-bytes) dir id :notes
                                      (apply str (repeat 65536 "x")))]
        (is (= :written (:outcome res))
            "bd 1.2.2 takes what bd 1.0.3 refused")))))
