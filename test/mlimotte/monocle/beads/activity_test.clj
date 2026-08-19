(ns mlimotte.monocle.beads.activity-test
  "Reading `.beads/interactions.jsonl`: what survives parsing, what order it
   comes back in, and which failures are answers rather than errors. A real
   temp file — the whole point of this namespace is that it reads a file, so
   stubbing the read would test nothing."
  (:require [cheshire.core :as json]
            [clojure.java.io :as io]
            [clojure.string :as string]
            [clojure.test :refer [deftest is testing]]
            [mlimotte.monocle.beads.activity :as activity])
  (:import (java.nio.file Files)
           (java.nio.file.attribute FileAttribute)))

(defn- entry
  "One line in bd's shape (captured from bd 1.0.3, 2026-08-19)."
  [id at actor issue field old new & [reason]]
  (json/generate-string
   {:id id :kind "field_change" :created_at at :actor actor :issue_id issue
    :extra (cond-> {:field field :old_value old :new_value new}
             reason (assoc :reason reason))}))

(defn- workspace!
  "A temp workspace whose activity log holds `lines` (nil writes no file)."
  [lines]
  (let [dir (str (Files/createTempDirectory "monocle-activity" (make-array FileAttribute 0)))]
    (.mkdirs (io/file dir ".beads"))
    (when lines
      (spit (io/file dir activity/log-path) (str (string/join "\n" lines) "\n")))
    dir))

(deftest entries-come-back-newest-first
  (let [dir (workspace! [(entry "int-1" "2026-08-01T10:00:00Z" "mlimotte" "m-1" "status" "open" "in_progress")
                         (entry "int-3" "2026-08-03T10:00:00Z" "claude" "m-3" "priority" "2" "0")
                         (entry "int-2" "2026-08-02T10:00:00Z" "mlimotte" "m-2" "assignee" "" "alice")])
        res (activity/read-log dir)]
    (is (:ok? res))
    (is (= ["int-3" "int-2" "int-1"] (map :id (:entries res)))
        "the file's order is not the answer — created_at is")
    (is (= 3 (:total res)))
    (is (zero? (:skipped res)))
    (testing "the row shape the feed renders"
      (is (= {:field "assignee" :old "" :new "alice" :actor "mlimotte" :issue-id "m-2"}
             (-> (second (:entries res))
                 (select-keys [:field :old :new :actor :issue-id])))))))

(deftest entries-sharing-a-timestamp-keep-file-order
  ;; A close writes its status entry immediately after the update before it, so
  ;; same-millisecond pairs are ordinary, not a corner case.
  (let [dir (workspace! [(entry "int-a" "2026-08-01T10:00:00Z" "m" "m-1" "priority" "2" "1")
                         (entry "int-b" "2026-08-01T10:00:00Z" "m" "m-1" "status" "open" "closed")])]
    (is (= ["int-b" "int-a"] (map :id (:entries (activity/read-log dir))))
        "later in the file is later in time, so it leads")))

(deftest a-missing-log-is-an-answer-not-a-failure
  ;; A workspace where no status, priority or assignee has ever moved has no
  ;; log; that is a real and common state, and an error page for it would be a
  ;; lie about the workspace's health.
  (let [res (activity/read-log (workspace! nil))]
    (is (:ok? res))
    (is (true? (:absent? res)))
    (is (= [] (:entries res)))
    (is (zero? (:total res))))
  (testing "an empty log file is the same answer, minus the explanation"
    (let [res (activity/read-log (workspace! []))]
      (is (:ok? res))
      (is (not (:absent? res)))
      (is (= [] (:entries res))))))

(deftest an-unreadable-line-is-counted-not-swallowed
  ;; The log is machine-written, so this should be 0 — which is exactly why a
  ;; non-zero one is worth surfacing rather than hiding.
  (let [res (activity/read-log
             (workspace! [(entry "int-1" "2026-08-01T10:00:00Z" "m" "m-1" "status" "open" "closed")
                          "{not json"
                          ""
                          "[1,2,3]"]))]
    (is (:ok? res))
    (is (= 1 (:total res)))
    (is (= 2 (:skipped res)) "the blank line is not a failure; the other two are")))

(deftest bds-placeholder-close-reason-never-reaches-a-row
  ;; `bd close` with no reason stores the literal word "Closed" (002 research
  ;; M4). Rendering it would put a reason on the row that nobody wrote.
  (let [dir (workspace! [(entry "int-1" "2026-08-01T10:00:00Z" "m" "m-1" "status" "open" "closed" "Closed")
                         (entry "int-2" "2026-08-02T10:00:00Z" "m" "m-2" "status" "open" "closed" "actually done")])
        by-id (into {} (map (juxt :id identity)) (:entries (activity/read-log dir)))]
    (is (nil? (:reason (by-id "int-1"))))
    (is (= "actually done" (:reason (by-id "int-2"))))))

(deftest a-kind-monocle-does-not-model-is-kept
  ;; `bd audit record` appends other kinds here. A row saying "something
  ;; happened to this issue" beats a row that silently vanished.
  (let [dir (workspace! [(json/generate-string
                          {:id "int-x" :kind "audit" :created_at "2026-08-01T10:00:00Z"
                           :actor "mlimotte" :issue_id "m-9"})])
        e   (first (:entries (activity/read-log dir)))]
    (is (= {:id "int-x" :kind "audit" :issue-id "m-9" :field nil}
           (select-keys e [:id :kind :issue-id :field])))
    (is (zero? (:skipped (activity/read-log dir))))))

(deftest a-cap-limits-the-rows-and-never-the-count
  ;; The caller has to be able to say what it left out; a total that shrank
  ;; with the cap would make the feed claim it showed everything.
  (let [dir (workspace! (for [n (range 10)]
                          (entry (str "int-" n) (format "2026-08-%02dT10:00:00Z" (inc n))
                                 "m" "m-1" "status" "open" "closed")))
        res (activity/read-log dir :limit 3)]
    (is (= 3 (count (:entries res))))
    (is (= 10 (:total res)))
    (is (= ["int-9" "int-8" "int-7"] (map :id (:entries res))) "the most recent 3")
    (testing "no limit means every entry"
      (is (= 10 (count (:entries (activity/read-log dir))))))))

(deftest an-unparseable-timestamp-sinks-instead-of-jumping-the-queue
  (let [dir (workspace! [(entry "int-old" "2026-08-01T10:00:00Z" "m" "m-1" "status" "open" "closed")
                         (entry "int-bad" "not a timestamp" "m" "m-2" "status" "open" "closed")])
        res (activity/read-log dir)]
    (is (= ["int-old" "int-bad"] (map :id (:entries res)))
        "a nil timestamp is not newest by default")
    (is (nil? (:at (second (:entries res)))))
    (is (= 2 (:total res)) "and it is still an entry")))
