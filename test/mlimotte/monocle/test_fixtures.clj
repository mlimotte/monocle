(ns mlimotte.monocle.test-fixtures
  "Shared test fixtures: a full `bd list --all --json` snapshot of ../thread
   (872 issues, captured 2026-08-13, long-form fields truncated to 200 chars)
   and the id sets real `bd list` flags returned at the same moment — the
   ground truth the in-process filters are compared against (FR-024c)."
  (:require [cheshire.core :as json]
            [clojure.java.io :as io])
  (:import (java.util.zip GZIPInputStream)))

(def thread-issues
  "Parsed JSON (keyword keys) of the fixture snapshot — the raw shape
   beads.client would hand to the parser."
  (delay
    (with-open [in (-> (io/file "test/fixtures/thread-issues.json.gz")
                       io/input-stream
                       GZIPInputStream.)]
      ;; parse-string, not parse-stream: the latter is LAZY for a top-level
      ;; array and would outlive the with-open
      (json/parse-string (slurp in) true))))

(def bd-filter-sets
  "{query-name → sorted id vector} as returned by real bd flags against the
   same snapshot: label-US1-all, title-contains-panel-all,
   status-open-type-task, priority-1-all, default-set."
  (delay (json/parse-string (slurp "test/fixtures/bd-filter-sets.json"))))
