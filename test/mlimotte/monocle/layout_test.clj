(ns mlimotte.monocle.layout-test
  "The layout algorithm, with no bd and no HTTP — the point of keeping
   `layout` ignorant of issues. The properties are the interesting half: they
   are the invariants the renderer depends on and cannot check for itself."
  (:require [clojure.test :refer [deftest is testing]]
            [clojure.test.check.clojure-test :refer [defspec]]
            [clojure.test.check.generators :as gen]
            [clojure.test.check.properties :as prop]
            [mlimotte.monocle.layout :as layout]))

(defn- nodes [& ids] (mapv (fn [id] {:id id}) ids))
(defn- e [from to & [kind]] {:from from :to to :kind (or kind :blocks)})

;; ---------------------------------------------------------------------------
;; normalize-edges
;; ---------------------------------------------------------------------------

(deftest normalize-drops-what-cannot-be-drawn-and-counts-it
  (let [{:keys [edges dropped]}
        (layout/normalize-edges ["a" "b"]
                                [(e "a" "a")            ; self
                                 (e "a" "gone")         ; dangling
                                 (e "a" "b")
                                 (e "a" "b")            ; duplicate
                                 (e "a" "b" :parent-child)])]
    (is (= 2 (count edges)) "the blocks edge and the parent-child edge")
    (is (= {:self 1 :dangling 1 :duplicate 1} dropped))))

(deftest the-same-pair-may-be-joined-by-both-kinds
  ;; a parent may also block its child; dropping one hides a real relation
  (let [{:keys [edges]} (layout/normalize-edges
                         ["a" "b"] [(e "a" "b" :blocks) (e "a" "b" :parent-child)])]
    (is (= #{:blocks :parent-child} (set (map :kind edges))))))

;; ---------------------------------------------------------------------------
;; components
;; ---------------------------------------------------------------------------

(deftest components-partition-the-node-set
  (let [cs (layout/components ["a" "b" "c" "d"] [(e "a" "b")])]
    (is (= [#{"a" "b"} #{"c"} #{"d"}] cs) "an isolated id is a group of one")
    (is (= #{"a" "b" "c" "d"} (apply clojure.set/union cs)))))

(deftest both-edge-kinds-connect-a-group
  (is (= [#{"a" "b"}] (layout/components ["a" "b"] [(e "a" "b" :parent-child)])))
  (testing "and the link is undirected — the group is what is UNRELATED"
    (is (= [#{"a" "b"}] (layout/components ["a" "b"] [(e "b" "a")])))))

;; ---------------------------------------------------------------------------
;; feedback-edges + ranks
;; ---------------------------------------------------------------------------

(deftest a-dag-has-no-back-edges
  (is (= #{} (layout/feedback-edges ["a" "b" "c"] [(e "a" "b") (e "b" "c") (e "a" "c")]))))

(deftest a-three-cycle-yields-exactly-one-back-edge
  (is (= 1 (count (layout/feedback-edges ["a" "b" "c"]
                                         [(e "a" "b") (e "b" "c") (e "c" "a")])))))

(deftest a-chain-ranks-zero-to-n
  (let [ids ["a" "b" "c" "d"]
        es  [(e "a" "b") (e "b" "c") (e "c" "d")]]
    (is (= {"a" 0 "b" 1 "c" 2 "d" 3}
           (layout/ranks ids es (layout/feedback-edges ids es))))))

(deftest a-diamond-sinks-at-the-MAX-depth-not-the-min
  ;; longest-path is the whole claim the vertical axis makes: every
  ;; prerequisite sits strictly above everything waiting on it
  (let [ids ["a" "b" "c" "d"]
        es  [(e "a" "b") (e "a" "c") (e "c" "d") (e "b" "d")]
        rk  (layout/ranks ids es (layout/feedback-edges ids es))]
    (is (= 2 (rk "d")))
    (is (= 0 (rk "a")))))

(deftest a-long-chain-does-not-blow-the-stack
  ;; the DFS is iterative on purpose — a deep chain is a real shape
  (let [ids (mapv str (range 2000))
        es  (mapv (fn [i] (e (str i) (str (inc i)))) (range 1999))]
    (is (= 1999 ((layout/ranks ids es (layout/feedback-edges ids es)) "1999")))))

;; ---------------------------------------------------------------------------
;; order-ranks
;; ---------------------------------------------------------------------------

(deftest with-no-edges-the-ordering-is-the-seed
  ;; the stability guarantee, stated as a test: the graph must not reshuffle
  (let [ids  ["c" "a" "b"]
        seed (into {} (map-indexed (fn [i id] [id i])) ids)
        rk   (zipmap ids (repeat 0))]
    (is (= {0 ["c" "a" "b"]} (layout/order-ranks rk seed [])))))

(deftest sweeps-never-increase-crossings
  (let [ids  ["a1" "a2" "a3" "b1" "b2" "b3"]
        seed (into {} (map-indexed (fn [i id] [id i])) ids)
        es   [(e "a1" "b3") (e "a2" "b2") (e "a3" "b1")]
        rk   (layout/ranks ids es #{})
        seeded (into (sorted-map)
                     (map (fn [[r xs]] [r (vec (sort-by seed xs))]))
                     (group-by rk (keys rk)))
        out  (layout/order-ranks rk seed es)]
    (is (<= (layout/crossings out rk es) (layout/crossings seeded rk es)))))

;; ---------------------------------------------------------------------------
;; edge geometry
;; ---------------------------------------------------------------------------

(deftest a-forward-edge-leaves-the-bottom-face-and-enters-the-top-face
  ;; asserted on :points, never by parsing the `d` string
  (let [g    layout/default-geometry
        boxes {"a" {:x 0.0 :y 0.0} "b" {:x 0.0 :y 10.0}}
        {:keys [points]} (layout/edge-geometry boxes g {"a" 0 "b" 1} (e "a" "b") 0)
        [[_ y1] [_ y2]] points]
    (is (= (:node-h g) y1) "starts at the source's bottom edge")
    (is (= 10.0 y2) "ends at the target's top edge")))

(deftest a-back-edge-is-drawn-in-its-TRUE-direction
  ;; reversal is for ranking only — dropping or flipping it would hide the one
  ;; thing someone opens a graph to find
  (let [g     layout/default-geometry
        boxes {"a" {:x 0.0 :y 10.0} "b" {:x 20.0 :y 0.0}}
        out   (layout/edge-geometry boxes g {"a" 1 "b" 0} (e "a" "b") 0)]
    (is (:back? out))
    (is (= "a" (:from out)))
    (is (= "b" (:to out)))))

;; ---------------------------------------------------------------------------
;; layout
;; ---------------------------------------------------------------------------

(deftest an-empty-graph-lays-out-to-nothing-and-throws-nothing
  (let [g (layout/layout {:nodes [] :edges []})]
    (is (= [] (:nodes g)))
    (is (zero? (:width g)))
    (is (zero? (:height g)))))

(deftest a-single-node-gets-a-canvas-of-one-box
  (let [{:keys [width height geometry]} (layout/layout {:nodes (nodes "a") :edges []})]
    (is (= (+ (:node-w geometry) (:pad geometry) (:pad geometry)) width))
    (is (= (+ (:node-h geometry) (:pad geometry) (:pad geometry)) height))))

(deftest nodes-come-back-in-INPUT-order
  ;; so the renderer can map over them beside the issue maps without a join
  (is (= ["c" "a" "b"] (mapv :id (:nodes (layout/layout {:nodes (nodes "c" "a" "b")
                                                         :edges []}))))))

(deftest style-vars-writes-the-properties-the-stylesheet-reads
  (let [s (layout/style-vars (layout/layout {:nodes (nodes "a") :edges []}))]
    (doseq [p ["--mc-graph-w" "--mc-graph-h" "--mc-graph-node-w" "--mc-graph-node-h"]]
      (is (clojure.string/includes? s p)))
    (is (clojure.string/includes? s "rem") "rem-units, never px (ui-conventions §9)")))

;; ---------------------------------------------------------------------------
;; Properties — the invariants the renderer relies on
;; ---------------------------------------------------------------------------

(def ^:private gen-graph
  "A small graph over ids 0..n-1, edges unconstrained — so cycles, self-edges
   and duplicates all occur, which is the point."
  (gen/let [n  (gen/choose 1 12)
            es (gen/vector (gen/tuple (gen/choose 0 11) (gen/choose 0 11)
                                      (gen/elements [:blocks :parent-child]))
                           0 24)]
    {:nodes (mapv (fn [i] {:id (str i)}) (range n))
     :edges (mapv (fn [[a b k]] {:from (str a) :to (str b) :kind k}) es)}))

(defspec layout-is-deterministic 60
  (prop/for-all [g gen-graph]
                (= (layout/layout g) (layout/layout g))))

(defspec node-order-not-edge-order-is-the-seed 60
  ;; NODE order is the seed and must matter. Edge order must not: bd is free
  ;; to reorder its JSON, and a layout that moved when it did would not be a
  ;; function of the graph. The drawn edges come back in input order — that is
  ;; the renderer's business — so it is the SET that has to agree.
  (prop/for-all [g gen-graph]
                (let [a (layout/layout g)
                      b (layout/layout (update g :edges (comp vec reverse)))]
                  (and (= (:nodes a) (:nodes b))
                       (= (:width a) (:width b))
                       (= (:height a) (:height b))
                       (= (set (:edges a)) (set (:edges b)))))))

(defspec every-forward-edge-ranks-strictly-downward 60
  (prop/for-all [g gen-graph]
                (let [{:keys [nodes edges]} (layout/layout g)
                      rk (into {} (map (juxt :id :rank)) nodes)]
                  (every? (fn [e]
                            (or (:back? e) (:same-rank? e) (> (rk (:to e)) (rk (:from e)))))
                          edges))))

(defspec no-two-node-boxes-overlap 60
  (prop/for-all [g gen-graph]
                (let [{:keys [nodes geometry]} (layout/layout g)
                      {:keys [node-w node-h]} geometry]
                  (every? (fn [[a b]]
                            (or (>= (Math/abs (- (:x a) (:x b))) node-w)
                                (>= (Math/abs (- (:y a) (:y b))) node-h)))
                          (for [[i a] (map-indexed vector nodes), b (drop (inc i) nodes)] [a b])))))

(defspec every-node-is-placed-exactly-once 60
  (prop/for-all [g gen-graph]
                (let [out (:nodes (layout/layout g))]
                  (and (= (count (:nodes g)) (count out))
                       (every? (every-pred :x :y) (map #(update % :x inc) out))))))
