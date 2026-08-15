(ns mlimotte.monocle.beads.client-unit-test
  "The bd process boundary WITHOUT a real bd: how argv is built (a
   user-supplied id must never be parseable as a flag), the id guard, and the
   not-found classification. A bd-bin that cannot be spawned is enough to
   inspect the command line; a tiny stub executable stands in where only an
   exit code and stderr matter. The tests that need a real bd are
   ^:integration in client-test."
  (:require [clojure.test :refer [deftest is testing]]
            [mlimotte.monocle.beads.client :as client])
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
    (is (= ["show" "--long" "--json" "--" "mono-1"]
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
