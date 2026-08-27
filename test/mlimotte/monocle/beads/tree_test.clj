(ns mlimotte.monocle.beads.tree-test
  "Assembling the parent/child tree from a flat issue list: roots, depth, and
   the cycle and missing-parent cases that must not lose a row."
  (:require [clojure.test :refer [deftest is testing]]
            [mlimotte.monocle.beads.issue :as issue]
            [mlimotte.monocle.beads.tree :as tree]
            [mlimotte.monocle.test-fixtures :as fx]))

;; The cycle cases first — their failure mode is a hang inside a request, not
;; a wrong answer (research.md D12).

(deftest two-node-cycle-terminates
  (let [roots (tree/assemble [{:id "x" :parent "y"} {:id "y" :parent "x"}])]
    (is (= #{"x" "y"} (set (map :id roots))) "both cycle members become roots")
    (is (every? #(empty? (:children %)) roots))))

(deftest self-parented-issue-terminates
  (let [roots (tree/assemble [{:id "s" :parent "s"}])]
    (is (= ["s"] (mapv :id roots)))))

(deftest chain-into-a-cycle-terminates
  (let [roots (tree/assemble [{:id "x" :parent "y"} {:id "y" :parent "x"}
                              {:id "c" :parent "x"}])]
    (is (= #{"x" "y"} (set (map :id roots))))
    (is (= ["c"] (map :id (:children (first (filter #(= "x" (:id %)) roots)))))
        "a non-cycle child stays under its (broken-cycle) parent")))

(deftest orphan-renders-at-top-level
  (testing "a parent deleted between requests must not hide the child (FR-003)"
    (let [roots (tree/assemble [{:id "a"} {:id "b" :parent "missing"}])]
      (is (= #{"a" "b"} (set (map :id roots)))))))

(deftest depth-and-children-derived
  (let [roots (tree/assemble [{:id "a"} {:id "a.1" :parent "a"}
                              {:id "a.1.1" :parent "a.1"}])
        a     (first roots)]
    (is (= 0 (:depth a)))
    (is (= 1 (:depth (first (:children a)))))
    (is (= 2 (:depth (first (:children (first (:children a)))))))))

(deftest real-snapshot-assembles-to-the-measured-distribution
  ;; Counts are MEASUREMENTS of test/fixtures/monocle-issues.json.gz, not
  ;; invariants — regenerate them with the snapshot (see test-fixtures).
  (let [roots (tree/assemble (issue/parse-list @fx/snapshot-issues))
        rows  (tree/flatten-tree roots)]
    (is (= 46 (count roots)))
    (is (= 148 (count rows)) "every issue is reachable — nothing dropped")
    (is (= {0 46, 1 24, 2 78} (frequencies (map :depth rows)))
        "three levels deep, the range research.md M9 measured")
    (is (every? (fn [root]
                  (every? #(= (:id root) (:parent %)) (:children root)))
                roots)
        "children hang under their actual parent")))

(deftest a-collapsed-node-omits-its-subtree-and-nothing-else
  ;; Collapsing HIDES ROWS FROM THE DOCUMENT, not with CSS: the rows the markup
  ;; holds are the rows on screen, so keyboard navigation and the rendered table
  ;; cannot disagree about what is there.
  (let [roots (tree/assemble [{:id "a"} {:id "a.1" :parent "a"}
                              {:id "a.1.1" :parent "a.1"}
                              {:id "b"} {:id "b.1" :parent "b"}])]
    (is (= ["a" "a.1" "a.1.1" "b" "b.1"] (map :id (tree/flatten-tree roots))))
    (is (= ["a" "b" "b.1"] (map :id (tree/flatten-tree roots #{"a"})))
        "the whole subtree goes, not just the immediate children")
    (is (= ["a" "a.1" "b" "b.1"] (map :id (tree/flatten-tree roots #{"a.1"})))
        "collapsing mid-tree keeps the ancestors")
    (is (= (tree/flatten-tree roots) (tree/flatten-tree roots #{"a.1.1" "nope"}))
        "a leaf and an unknown id change nothing"))
  (testing "a collapsed node keeps :children — that is what offers the toggle back"
    (let [rows (tree/flatten-tree (tree/assemble [{:id "a"} {:id "a.1" :parent "a"}])
                                  #{"a"})]
      (is (= 1 (count rows)))
      (is (seq (:children (first rows)))))))
