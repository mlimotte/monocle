(ns mlimotte.monocle.beads.client-unit-test
  "The bd process boundary WITHOUT a real bd: how argv is built (a
   user-supplied id must never be parseable as a flag), the id guard, and the
   not-found classification. A bd-bin that cannot be spawned is enough to
   inspect the command line; a tiny stub executable stands in where only an
   exit code and stderr matter. The tests that need a real bd are
   ^:integration in client-test."
  (:require [clojure.test :refer [deftest is testing]]
            [mlimotte.monocle.beads.client :as client]
            [mlimotte.monocle.beads.issue]
            [mlimotte.monocle.web.kvstore :as kvstore])
  (:import (java.io File)))

(def ^:private missing-bd
  "Spawning fails, so nothing runs — but `run` still reports the argv it built."
  {:bd-bin "/nonexistent/monocle-test-bd" :timeout-ms 1000})

(defn- stub-bd!
  "An executable standing in for bd: writes `stderr` and exits with `code`."
  [stderr code]
  (let [f (File/createTempFile "monocle-stub-bd" ".sh")]
    (spit f (str "#!/bin/sh\nprintf '%s' " (pr-str stderr) " 1>&2\nexit " code "\n"))
    (.setExecutable f true)
    (.deleteOnExit f)
    {:bd-bin (str f) :timeout-ms 5000}))

(deftest ids-are-passed-after-a-flag-terminator
  ;; bd (cobra) parses flags in ANY position, so an id of --db=/other.db would
  ;; point bd at another database — `--` makes every id positional
  (testing "show"
    (is (= ["show" "--long" "--include-comments" "--json" "--" "mono-1"]
           (rest (:cmd (client/show-issue missing-bd "." "mono-1"))))))
  (testing "comments"
    (is (= ["comments" "--json" "--" "mono-1"]
           (rest (:cmd (client/comments missing-bd "." "mono-1")))))))

(deftest flag-shaped-ids-never-reach-argv
  (doseq [id ["--db=/tmp/other.db" "-h" "--help" "-" "" "a b" "x;y"]]
    (let [res (client/show-issue missing-bd "." id)]
      (is (false? (:ok? res)) id)
      (is (= :not-found (:kind res)) "a malformed id names no issue")
      (is (empty? (:cmd res)) "and no command was built, let alone spawned")))
  (testing "real bd ids still pass"
    (is (client/valid-id? "monocle-4mk.3.7"))
    (is (client/valid-id? "mono-1"))
    (is (client/valid-id? "bd_42"))))

(deftest unknown-id-is-classified-at-the-boundary
  ;; bd exits 1 with `no issue found matching "x"`. The wording is matched HERE
  ;; so no render path parses bd's prose (Principle I.3) — a reworded message
  ;; then breaks in one namespace.
  (let [res (client/show-issue (stub-bd! "Error fetching x: no issue found matching \"x\"" 1)
                               "." "mono-1")]
    (is (= :not-found (:kind res))))
  (testing "any other failure stays an error state"
    (let [res (client/show-issue (stub-bd! "database is locked" 1) "." "mono-1")]
      (is (= :exit (:kind res))))))

;; --- vocabulary (002 FR-014/FR-014a) ----------------------------------------

(def ^:private statuses-json
  "Captured from `bd statuses --json`, bd 1.0.3, 2026-08-15, in a workspace with
   `status.custom` set. Built-ins are objects; so are the customs."
  {:built_in_statuses [{:name "open" :category "active"}
                       {:name "in_progress" :category "wip"}
                       {:name "closed" :category "done"}]
   :custom_statuses   [{:name "in_review" :category "active"}]
   :schema_version    1})

(def ^:private types-json
  "Captured from `bd types --json` with `types.custom` set. NOTE the asymmetry:
   `core_types` are objects, `custom_types` are bare STRINGS."
  {:core_types     [{:name "task"} {:name "bug"}]
   :custom_types   ["research" "spike2"]
   :schema_version 1})

(defn- fake-run
  "Stands in for client/run, counting calls per command."
  [!calls outs]
  (fn [_ dir args & _]
    (swap! !calls conj [dir (first args)])
    (or (get outs (first args)) {:ok? false :kind :exit :stderr "boom"})))

(deftest vocabulary-reads-both-arrays-of-each-command
  (let [!calls (atom [])
        store  (kvstore/atom-store)]
    (with-redefs [client/run (fake-run !calls {"statuses" {:ok? true :out statuses-json}
                                               "types"    {:ok? true :out types-json}})]
      (testing "built-ins first, then the workspace's own additions"
        (is (= ["open" "in_progress" "closed" "in_review"] (client/statuses {} store "/ws"))))
      (testing "custom_types are bare strings, not objects — both shapes read"
        (is (= ["task" "bug" "research" "spike2"] (client/types {} store "/ws"))))
      (testing "closed IS in the raw vocabulary; the status EDITOR is what drops it"
        (is (some #{"closed"} (client/statuses {} store "/ws")))))))

(deftest vocabulary-is-cached-per-workspace
  (let [!calls (atom [])
        store  (kvstore/atom-store)]
    (with-redefs [client/run (fake-run !calls {"statuses" {:ok? true :out statuses-json}})]
      (dotimes [_ 3] (client/statuses {} store "/ws-a"))
      (is (= 1 (count @!calls)) "a second read within the TTL does not shell out")
      (client/statuses {} store "/ws-b")
      (is (= [["/ws-a" "statuses"] ["/ws-b" "statuses"]] @!calls)
          "FR-014a: keyed per workspace — one workspace's custom statuses must
           never be offered while editing another's"))))

(deftest a-failed-vocabulary-read-is-not-cached
  ;; A chooser with no values is a broken editor; caching one failure would
  ;; keep it broken for the whole TTL.
  (let [!calls (atom [])
        store  (kvstore/atom-store)]
    (with-redefs [client/run (fake-run !calls {})]
      (is (nil? (client/statuses {} store "/ws")))
      (is (nil? (client/statuses {} store "/ws")))
      (is (= 2 (count @!calls)) "it retried instead of serving a cached failure"))
    (with-redefs [client/run (fake-run !calls {"statuses" {:ok? true :out statuses-json}})]
      (is (seq (client/statuses {} store "/ws")) "and recovers once bd answers"))))

(deftest priorities-are-a-constant-with-a-reason
  ;; FR-014b: bd has `bd statuses` and `bd types` and NOTHING for priority.
  (is (= ["0" "1" "2" "3" "4"] client/priorities))
  (is (re-find #"no equivalent|NO equivalent" (:doc (meta #'client/priorities)))
      "the docstring must say why, so nobody 'fixes' it into a tracker read"))

;; --- write verbs (002 FR-002/FR-022/FR-028) ---------------------------------

(defn- stub-out!
  "An executable standing in for bd: writes `stdout` and exits with `code`.
   Needed because bd puts a rejected WRITE on stdout, not stderr."
  [stdout code]
  (let [f (File/createTempFile "monocle-stub-bd-out" ".sh")]
    (spit f (str "#!/bin/sh\nprintf '%s' " (pr-str stdout) "\nexit " code "\n"))
    (.setExecutable f true)
    (.deleteOnExit f)
    {:bd-bin (str f) :timeout-ms 5000}))

(deftest a-commit-sends-one-flag-and-nothing-else
  ;; FR-002: a write must not rewrite fields the user did not edit.
  (doseq [[field flag] client/write-flags]
    (let [cmd (:cmd (client/update-issue! missing-bd "." "mono-1" field "v"))]
      (is (= ["update" flag "v" "--json" "--" "mono-1"] (rest cmd)) (str field))
      (is (= [flag] (filter (set (vals client/write-flags)) cmd))
          "exactly one field flag rides the write"))))

(deftest a-leading-dash-value-is-a-value-not-a-flag
  ;; research M1: cobra assigns the NEXT argv element to the flag, so this is
  ;; stored verbatim and --db is not honoured. Argv is a VECTOR — nothing is
  ;; ever interpolated into one string, so there is no quoting to get wrong.
  (let [cmd (:cmd (client/update-issue! missing-bd "." "mono-1" :title "--db=/tmp/evil.db"))]
    (is (= ["update" "--title" "--db=/tmp/evil.db" "--json" "--" "mono-1"] (rest cmd)))
    (is (vector? cmd))))

(deftest a-field-outside-the-data-model-is-refused
  ;; FR-018/FR-019: no route may write a field the model does not name.
  (doseq [field [:owner :due :defer :created-at :id :close-reason :labels]]
    (let [res (client/update-issue! missing-bd "." "mono-1" field "v")]
      (is (= :failed (:outcome res)) (str field))
      (is (nil? (:cmd res)) "and no bd command was built"))))

(deftest an-over-long-value-is-refused-before-bd-runs
  ;; research M2: without this the user sees a raw `Error 1105: string 'xxx…'
  ;; too long` with the whole value quoted back at them.
  (let [client (assoc missing-bd :max-field-bytes 100)]
    (doseq [field client/long-form-fields]
      (let [res (client/update-issue! client "." "mono-1" field (apply str (repeat 101 "x")))]
        (is (= :invalid (:outcome res)) (str field))
        (is (clojure.string/includes? (:message res) "101 bytes"))
        (is (nil? (:cmd res)) "bd was never spawned")))
    (testing "measured in BYTES, not characters"
      (is (= :invalid (:outcome (client/update-issue!
                                 (assoc missing-bd :max-field-bytes 4)
                                 "." "mono-1" :notes "ééé")))))
    (testing "a value that fits is sent"
      (is (some? (:cmd (client/update-issue! client "." "mono-1" :notes "short")))))
    (testing "short fields are not length-checked — the ceiling is the prose columns"
      (is (some? (:cmd (client/update-issue! client "." "mono-1" :title
                                             (apply str (repeat 200 "x")))))))))

(deftest closing-always-carries-a-reason-and-never-forces
  ;; research M4: `bd close` with no reason stores the placeholder "Closed",
  ;; and `bd update --status closed` records nothing at all.
  (let [cmd (:cmd (client/close-issue! missing-bd "." "mono-1" "superseded"))]
    (is (= ["close" "--reason" "superseded" "--" "mono-1"] (rest cmd)))
    (is (not (some #{"--force"} cmd)) "FR-028: a refusal is shown, never overridden"))
  (testing "a blank reason never reaches bd (FR-022)"
    (doseq [r [nil "" "   " "\n"]]
      (let [res (client/close-issue! missing-bd "." "mono-1" r)]
        (is (= :invalid (:outcome res)))
        (is (nil? (:cmd res))))))
  (testing "no write verb can send --status closed"
    (is (not= "closed" (:status (client/write-flags :status))))
    (is (= ["update" "--status" "open" "--json" "--" "mono-1"]
           (rest (:cmd (client/update-issue! missing-bd "." "mono-1" :status "open")))))))

(deftest create-sends-only-what-the-form-carried
  (is (= ["create" "--title" "t" "--json"]
         (rest (:cmd (client/create-issue! missing-bd "." {:title "t"})))))
  (is (= ["create" "--title" "t" "--type" "bug" "--priority" "1"
          "--description" "d" "--assignee" "alice" "--labels" "a,b c" "--json"]
         (rest (:cmd (client/create-issue!
                      missing-bd "." {:title "t" :type "bug" :priority "1"
                                      :description "d" :assignee "alice"
                                      :labels ["a" "b c"]})))))
  (testing "a blank title never reaches bd (FR-034)"
    (doseq [t [nil "" "  "]]
      (is (= :invalid (:outcome (client/create-issue! missing-bd "." {:title t})))))))

(deftest label-ops-write-one-label
  (is (= ["update" "--add-label" "has space" "--json" "--" "mono-1"]
         (rest (:cmd (client/add-label! missing-bd "." "mono-1" "has space")))))
  (is (= ["update" "--remove-label" "has space" "--json" "--" "mono-1"]
         (rest (:cmd (client/remove-label! missing-bd "." "mono-1" "has space")))))
  (testing "blank is refused before bd (FR-044)"
    (is (= :invalid (:outcome (client/add-label! missing-bd "." "mono-1" "  "))))
    (is (nil? (:cmd (client/add-label! missing-bd "." "mono-1" ""))))))

(deftest write-outcomes-are-classified-here-not-in-a-render-path
  (testing "bd's validation verdict arrives as JSON on STDOUT with a non-zero exit"
    (let [res (client/update-issue! (stub-out! "{\"error\":\"title cannot be empty\"}" 1)
                                    "." "mono-1" :title "x")]
      (is (= :invalid (:outcome res)))
      (is (= "title cannot be empty" (:message res))
          "read from stdout — stderr is EMPTY for a rejected write")))
  (testing "an unknown id is a not-found, and that wording is stderr prose"
    (let [res (client/update-issue! (stub-bd! "Error resolving x: no issue found matching \"x\"" 1)
                                    "." "mono-1" :title "x")]
      (is (= :not-found (:outcome res)))))
  (testing "anything else is a failure, named"
    (let [res (client/update-issue! (stub-bd! "dolt: connection refused" 1)
                                    "." "mono-1" :title "x")]
      (is (= :failed (:outcome res)))
      (is (= "dolt: connection refused" (:message res)))))
  (testing "a spawn failure never throws"
    (is (= :failed (:outcome (client/update-issue! missing-bd "." "mono-1" :title "x")))))
  (testing "success carries bd's output for the id, and nothing is assumed from it"
    (let [res (client/update-issue! (stub-out! "[{\"id\":\"mono-1\",\"title\":\"x\"}]" 0)
                                    "." "mono-1" :title "x")]
      (is (= :written (:outcome res)))
      (is (= "mono-1" (:id (mlimotte.monocle.beads.issue/parse-write (:out res))))))))

(deftest the-flag-terminator-comes-last-not-before-the-id
  ;; `--` ends flag parsing. `update -- <id> --title v` makes --title a
  ;; POSITIONAL, and bd answers "No updates specified" having written nothing —
  ;; measured 2026-08-15. Every write verb must put its flags first.
  (doseq [cmd [(:cmd (client/update-issue! missing-bd "." "mono-1" :title "v"))
               (:cmd (client/close-issue! missing-bd "." "mono-1" "why"))
               (:cmd (client/add-label! missing-bd "." "mono-1" "l"))
               (:cmd (client/remove-label! missing-bd "." "mono-1" "l"))]]
    (let [i (.indexOf ^java.util.List (vec cmd) "--")]
      (is (pos? i) "there is a terminator")
      (is (= "mono-1" (nth cmd (inc i))) "the id follows it immediately")
      (is (= (count cmd) (+ i 2)) "and NOTHING follows the id"))))

(deftest a-missing-store-reads-through-instead-of-throwing
  ;; The cache is an optimisation. A chooser that dies because the memo table
  ;; was not wired takes the whole editor down with it.
  (let [!calls (atom [])]
    (with-redefs [client/run (fake-run !calls {"statuses" {:ok? true :out statuses-json}})]
      (is (= ["open" "in_progress" "closed" "in_review"] (client/statuses {} nil "/ws")))
      (is (= 2 (count (do (client/statuses {} nil "/ws") @!calls)))
          "and it simply reads every time, rather than pretending to cache"))))

(defn- version-run
  "client/run stand-in answering `bd --version` with one line of stdout."
  [out]
  (fn [_ _ _ & _] {:ok? true :out out}))

(deftest a-version-line-yields-its-number-and-the-whole-line
  (with-redefs [client/run (version-run "bd version 1.0.3 (Homebrew)\n")]
    (is (= {:version "1.0.3" :raw "bd version 1.0.3 (Homebrew)"}
           (client/version-info {}))
        "the chip gets the number, the title keeps the build detail"))
  (testing "a line bd formats some other way is still information"
    (with-redefs [client/run (version-run "bd (dev build)")]
      (is (= {:version "bd (dev build)" :raw "bd (dev build)"} (client/version-info {}))
          "the whole line rather than nil — an empty chip would hide the one
           case a reader most wants to see")))
  (testing "only the first line, whatever bd prints after it"
    (with-redefs [client/run (version-run "bd version 2.11.0\nbuilt 2026-01-01\n")]
      (is (= "2.11.0" (:version (client/version-info {})))))))

(deftest an-unreadable-bd-is-an-error-not-an-empty-chip
  ;; An absent chip and a healthy bd look identical, so a failed read has to
  ;; say something; bd's stderr is that something.
  (with-redefs [client/run (constantly {:ok? false :kind :exit :stderr "no such file\n"})]
    (is (= {:error "no such file"} (client/version-info {}))))
  (testing "a timeout writes no stderr, so it names itself"
    (with-redefs [client/run (constantly {:ok? false :kind :timeout
                                          :timeout-ms 250 :stderr ""})]
      (is (= {:error "timed out after 250ms"} (client/version-info {})))))
  (testing "and a silent failure still names its kind rather than nothing"
    (with-redefs [client/run (constantly {:ok? false :kind :parse :stderr ""})]
      (is (= {:error "parse"} (client/version-info {}))))))

(deftest the-bd-version-is-read-once-per-process
  ;; The binary's version cannot change under a running process in a way
  ;; Monocle could act on, so the nav must not fork a bd per page render.
  (let [!calls (atom [])]
    (with-redefs [client/run (fake-run !calls {"--version" {:ok? true :out "bd version 1.0.3\n"}})]
      (let [client (client/version-memo {})]
        (dotimes [_ 5] (client/version-info client))
        (is (= 1 (count @!calls)) "five renders, one fork"))
      (testing "a client the composition root never touched reads through"
        (reset! !calls [])
        (dotimes [_ 3] (client/version-info {}))
        (is (= 3 (count @!calls))
            "no memo means no cache — never a throw, which would take the nav
             and the whole page with it")))))
