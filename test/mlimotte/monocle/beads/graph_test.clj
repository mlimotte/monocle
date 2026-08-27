(ns mlimotte.monocle.beads.graph-test
  "The graph model over the list's own pipeline. Pure — no bd, no HTTP."
  (:require [clojure.test :refer [deftest is testing]]
            [mlimotte.monocle.beads.graph :as graph]
            [mlimotte.monocle.beads.query :as query]
            [mlimotte.monocle.beads.tree :as tree]))

(defn- issue
  [id & {:as extra}]
  (merge {:id id :status "open" :title id} extra))

(defn- roots-of
  "The list's pipeline, exactly as views/issue-grid runs it."
  [issues pred]
  (-> issues tree/assemble (query/filter-tree pred)))

(deftest nodes-are-the-lists-rows-in-the-lists-order
  ;; the sentence that makes the two pages agree
  (let [issues [(issue "a") (issue "a.1" :parent "a") (issue "b")]
        roots  (roots-of issues (constantly true))
        {:keys [nodes]} (graph/build roots 100)]
    (is (= (mapv :id (tree/flatten-tree roots)) (mapv :id nodes)))))

(deftest hierarchy-comes-from-parent-and-is-drawn-once
  (let [issues [(issue "a") (issue "a.1" :parent "a"
                                   :dep-edges [{:from "a" :to "a.1" :kind :parent-child}])]
        {:keys [edges]} (graph/build (roots-of issues (constantly true)) 100)]
    (is (= [{:from "a" :to "a.1" :kind :parent-child}] edges)
        "the record restates :parent, so it adds no second line")))

(deftest a-parent-child-record-that-DISAGREES-with-parent-is-still-drawn
  ;; bd said it; a viewer that silently drops it is lying about the tracker
  (let [issues [(issue "a") (issue "b") (issue "c" :parent "a"
                                               :dep-edges [{:from "b" :to "c"
                                                            :kind :parent-child}])]
        {:keys [edges]} (graph/build (roots-of issues (constantly true)) 100)]
    (is (= #{{:from "a" :to "c" :kind :parent-child}
             {:from "b" :to "c" :kind :parent-child}}
           (set edges)))))

(deftest blocking-edges-survive-and-keep-their-direction
  (let [issues [(issue "a") (issue "b" :dep-edges [{:from "a" :to "b" :kind :blocks}])]
        {:keys [edges]} (graph/build (roots-of issues (constantly true)) 100)]
    (is (= [{:from "a" :to "b" :kind :blocks}] edges))))

(deftest context-kin-arrive-dimmed-with-their-edges
  ;; the list keeps an ancestor of a match as a :match? false row; so does this
  (let [issues [(issue "a" :status "closed") (issue "a.1" :parent "a")]
        roots  (roots-of issues #(= "open" (:status %)))
        {:keys [nodes edges]} (graph/build roots 100)]
    (is (= [["a" false] ["a.1" true]] (mapv (juxt :id :match?) nodes)))
    (is (= [{:from "a" :to "a.1" :kind :parent-child}] edges)
        "the edge to the context parent is still drawn")))

(deftest an-edge-to-a-filtered-away-issue-is-not-drawn
  (let [issues [(issue "a" :status "closed")
                (issue "b" :dep-edges [{:from "a" :to "b" :kind :blocks}])]
        ;; "a" is not an ancestor of "b", so the filter removes it outright
        roots  (roots-of issues #(= "open" (:status %)))
        {:keys [nodes edges]} (graph/build roots 100)]
    (is (= ["b"] (mapv :id nodes)))
    (is (empty? edges))))

(deftest the-cap-takes-whole-groups-and-says-what-it-left-out
  (let [issues (concat [(issue "a") (issue "a.1" :parent "a") (issue "a.2" :parent "a")]
                       [(issue "b") (issue "b.1" :parent "b")]
                       [(issue "c")])
        roots  (roots-of issues (constantly true))]
    (testing "a cap that does not bite reports nothing"
      (is (nil? (:omitted (graph/build roots 100)))))
    (testing "a group is never split — 3 fits, the next group of 2 does not"
      (let [{:keys [nodes omitted]} (graph/build roots 3)]
        (is (= #{"a" "a.1" "a.2"} (set (map :id nodes))))
        (is (= {:groups 2 :issues 3} omitted) "2 groups, 3 issues, named")))
    (testing "the first group is taken however big — nothing is not an answer"
      (let [{:keys [nodes omitted]} (graph/build roots 1)]
        (is (= 3 (count nodes)))
        (is (= {:groups 2 :issues 3} omitted))))))

(deftest an-empty-set-builds-an-empty-graph
  (let [{:keys [nodes edges omitted]} (graph/build [] 100)]
    (is (= [] nodes))
    (is (= [] edges))
    (is (nil? omitted))))
