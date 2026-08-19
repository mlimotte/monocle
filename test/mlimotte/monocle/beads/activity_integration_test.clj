(ns mlimotte.monocle.beads.activity-integration-test
  "^:integration — the LIVE ORACLE for what bd writes into
   `.beads/interactions.jsonl`. Run with `clojure -M:test-integration`.

   `beads/activity` publishes two hardcoded vectors — `logged-fields` and
   `unlogged` — and the feed prints both on the page as a promise to the reader
   about what it can and cannot show. Those vectors are a MEASUREMENT of bd's
   behaviour, not a documented contract, so a fixture asserting them against
   themselves would prove nothing. This drives a real bd through every update
   verb and compares what it actually logged (ui-conventions §15: the tracker's
   output is the specification).

   If bd starts logging title edits, this fails and the feed's coverage note is
   corrected. If bd stops logging assignee, this fails and the note is corrected
   the other way. Either way the page stops lying the same day bd changes.

   Writes NEVER run against the repo's own tracker: every probe gets its own
   throwaway workspace, because the assertions are about the WHOLE log."
  (:require [clojure.java.io :as io]
            [clojure.test :refer [deftest is testing]]
            [mlimotte.monocle.beads.activity :as activity]
            [mlimotte.monocle.beads.client :as client]
            [mlimotte.monocle.beads.issue :as issue])
  (:import (java.nio.file Files)
           (java.nio.file.attribute FileAttribute)))

(def ^:private c {:bd-bin "bd" :timeout-ms 20000})

(defn- fresh-ws!
  "A throwaway Beads workspace. NOT the shared scratch one: these tests read the
   whole activity log, so they need a workspace nothing else has written to."
  []
  (let [dir (str (Files/createTempDirectory "monocle-activity-itest"
                                            (make-array FileAttribute 0)))
        res (client/run c dir ["init"] :json? false)]
    (assert (:ok? res) (str "bd init failed: " res))
    dir))

(deftest ^:integration the-coverage-note-matches-what-bd-actually-logs
  (let [dir (fresh-ws!)
        id  (let [res (client/create-issue! c dir {:title "probe" :priority "2"})]
              (assert (= :written (:outcome res)) (str "seed failed: " res))
              (:id (issue/parse-write (:out res))))]
    ;; one issue through every verb the write path offers, plus a label and a
    ;; comment — the two things `unlogged` claims are invisible here
    (doseq [[field v] [[:title "probe renamed"]
                       [:description "a description"]
                       [:type "bug"]
                       [:priority "0"]
                       [:assignee "alice"]
                       [:status "in_progress"]]]
      (client/update-issue! c dir id field v))
    (client/add-label! c dir id "perf")
    (client/add-comment! c dir id "a comment")
    (client/close-issue! c dir id "done probing")

    (let [res    (activity/read-log dir)
          fields (set (keep :field (:entries res)))]
      (is (:ok? res))
      (is (zero? (:skipped res)) "every line bd wrote parsed as an entry")
      (is (= (set activity/logged-fields) fields)
          "the feed's coverage note is a promise about bd's behaviour — this is
           the only thing keeping it true")
      (testing "and nothing the note calls invisible turned up after all"
        ;; `unlogged` carries prose ("an issue being created") as well as field
        ;; names, so only the field-shaped entries are checked here; the
        ;; equality above is what covers the rest.
        (doseq [f ["title" "description" "type"]]
          (is (not (contains? fields f)) f)))
      (testing "creation is not an event here — the first entry is a CHANGE"
        (is (every? #(= "field_change" (:kind %)) (:entries res)))))))

(deftest ^:integration a-close-reason-survives-and-a-missing-one-does-not
  ;; The two halves of the same bd behaviour: a real reason is recorded
  ;; verbatim, and a close with none stores the literal word "Closed", which
  ;; `beads/activity` drops so it never renders as something a person wrote.
  (let [dir     (fresh-ws!)
        seed!   (fn [t] (:id (issue/parse-write
                              (:out (client/create-issue! c dir {:title t})))))
        with    (seed! "with reason")
        without (seed! "without reason")]
    (client/close-issue! c dir with "a real reason")
    ;; client/close-issue! REFUSES a blank reason, so bd's placeholder path is
    ;; reached the only way it can be — by invoking bd without the flag
    (client/run c dir ["close" "--" without] :json? false)
    (let [by-issue (into {} (map (juxt :issue-id identity))
                         (filter #(= "status" (:field %))
                                 (:entries (activity/read-log dir))))]
      (is (= "a real reason" (:reason (by-issue with))))
      (is (nil? (:reason (by-issue without)))
          "bd stored `Closed`; the reader is not shown a reason nobody typed"))))

(deftest ^:integration a-workspace-nobody-has-changed-shows-an-empty-log
  ;; The empty state the feed explains rather than erroring on — and the shape
  ;; of it is bd's choice, not a guess: `bd init` creates the log EMPTY rather
  ;; than not at all, so `:absent?` is the RARE branch and a zero-byte file is
  ;; the ordinary one. Creating an issue does not change that.
  (let [dir (fresh-ws!)]
    (is (.exists (io/file dir activity/log-path))
        "bd init writes the file; if this ever stops being true the empty
         state's other branch takes over, which is why both exist")
    (is (= {:ok? true :entries [] :total 0 :skipped 0 :absent? nil}
           (update (activity/read-log dir) :absent? identity)))
    (client/create-issue! c dir {:title "just created"})
    (let [res (activity/read-log dir)]
      (is (:ok? res))
      (is (empty? (:entries res))
          "creating an issue is not a change bd records here"))))
