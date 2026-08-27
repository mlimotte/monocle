(ns mlimotte.monocle.layout
  "Graph layout: ids and edges in, coordinates out. Pure, deterministic, and
   deliberately ignorant — it knows nothing of issues, bd, or HTML, which is
   what lets it be tested with neither a tracker nor an HTTP request.

   **Two invariants carry the whole design.**

   1. *Both edge kinds point downward in rank.* A parent ranks above its
      children and a blocker above what it blocks, so one ranking pass serves
      both and the vertical axis reads as one thing: what must exist or be done
      first is above. The caller establishes that by handing every edge with
      the prerequisite as `:from` (`issue/parse-edges` does).
   2. *Arithmetic is in REM-UNITS, never px.* Pico scales the root font size
      with the viewport (16px→21px here), so a px box is right at exactly one
      window width — the same trap `--mc-nav-h` exists to avoid
      (ui-conventions §9). The renderer emits these numbers with a `rem` suffix
      and the SVG's viewBox uses them raw, so one user unit IS one rem.

   `default-geometry` is the box model's DEFINITION, not an observation of one.
   The stylesheet reads it back off the rendered element; a second copy in
   tokens.css is exactly the drift §9 forbids."
  (:require [clojure.string :as string]))

(def default-geometry
  "The box model, in rem-units. See the namespace docstring: this is the ONE
   definition, and `app.css` reads it rather than declaring its own."
  {:node-w       15.0   ; ≈240px at a 16px root
   ;; measured, not guessed: at Pico's 21px root the box holds padding (21px),
   ;; three gaps (13), the id/priority head (22), the status line (22), two
   ;; clamped title lines (52) and a pill row (26) — 156px, so 7.5rem is the
   ;; floor and 8 leaves a hairline of slack
   :node-h        8.0
   :col-gap       1.5
   :rank-gap      3.0
   :group-gap     4.0   ; between groups, both axes
   :band-budget  96.0   ; a group wider than this gets a band to itself
   :pad           0.5})

;; ---------------------------------------------------------------------------
;; Graph shape
;; ---------------------------------------------------------------------------

(defn- edge-key [{:keys [from to kind]}] [from to kind])

(defn normalize-edges
  "Edges reduced to those that can actually be drawn against `node-ids`, with
   a count of what went and why.

   Dropped: a self edge (nothing to draw, and it would rank a node above
   itself); an edge with an endpoint outside `node-ids` (filtered away, or
   outside the cap); an exact duplicate of `[from to kind]`. Two edges between
   the same pair with DIFFERENT kinds are both kept — a parent may also block
   its child, and dropping one would hide a real relation.

   The `:dangling` count is not bookkeeping: it is what the page reports when
   a filter or a cap has hidden the other end (ui-conventions §16)."
  [node-ids edges]
  (let [known (set node-ids)]
    (-> (reduce (fn [acc e]
                  (cond
                    (= (:from e) (:to e))
                    (update-in acc [:dropped :self] inc)

                    (not (and (known (:from e)) (known (:to e))))
                    (update-in acc [:dropped :dangling] inc)

                    (contains? (:seen acc) (edge-key e))
                    (update-in acc [:dropped :duplicate] inc)

                    :else (-> acc
                              (update :edges conj e)
                              (update :seen conj (edge-key e)))))
                {:edges [] :seen #{} :dropped {:self 0 :dangling 0 :duplicate 0}}
                edges)
        (dissoc :seen))))

(defn- undirected-adjacency
  [edges]
  (reduce (fn [m {:keys [from to]}]
            (-> m
                (update from (fnil conj #{}) to)
                (update to (fnil conj #{}) from)))
          {} edges))

(defn components
  "Weakly-connected components over the UNION of both edge kinds — which is
   what \"a group of unrelated beads\" means. Components come back ordered by
   the seed position of their first member, and an isolated id is a group of
   one, so the vertical order is stable across renders."
  [node-ids edges]
  (let [adj (undirected-adjacency edges)]
    (loop [ids node-ids, seen #{}, out []]
      (if-let [n (first ids)]
        (if (seen n)
          (recur (rest ids) seen out)
          (let [grp (loop [stack [n], vis #{}]
                      (if-let [c (peek stack)]
                        (if (vis c)
                          (recur (pop stack) vis)
                          (recur (into (pop stack) (remove vis) (adj c)) (conj vis c)))
                        vis))]
            (recur (rest ids) (into seen grp) (conj out grp))))
        out))))

(defn- succ-sorted
  "Successors as `[to kind]`, in a CONTENT order rather than the input's.
   Without this a reordering of bd's JSON picks a different back edge out of
   the same cycle, and the layout stops being a function of the graph."
  [edges]
  (-> (reduce (fn [m {:keys [from to kind]}]
                (update m from (fnil conj []) [to kind]))
              {} edges)
      (update-vals #(vec (sort-by (fn [[to kind]] [to (str kind)]) %)))))

(defn- dfs-back
  "One iterative DFS, collecting every edge that reaches a node still on the
   stack. Iterative rather than recursive: a 137-node chain is a real shape and
   the JVM's stack is not the place to find that out."
  [succ root color back]
  (loop [stack [[root (vec (succ root))]]
         color (assoc color root :grey)
         back  back]
    (if-let [[u todo] (peek stack)]
      (if-let [[v kind] (first todo)]
        (let [rest-frame (conj (pop stack) [u (vec (rest todo))])]
          (case (color v)
            :grey  (recur rest-frame color (conj back [u v kind]))
            :black (recur rest-frame color back)
            (recur (conj rest-frame [v (vec (succ v))]) (assoc color v :grey) back)))
        (recur (pop stack) (assoc color u :black) back))
      [color back])))

(defn feedback-edges
  "The edge keys that must be reversed to leave a DAG, found by DFS in seed
   order.

   bd guarantees nothing about acyclicity — `tree/in-cycle?` exists because
   parent cycles happen, and `blocks` cycles are unconstrained — so this is
   load-bearing, not defensive dressing. (Measured 2026-08-27: zero back edges
   in this workspace's 208.)

   Reversal is for RANKING ONLY. The edge is still drawn in its true direction
   with its arrowhead the true way round, tagged `:back?` so the renderer can
   mark it: dropping an edge because it closes a cycle hides the one thing
   someone opens a graph to find."
  [node-ids edges]
  (let [succ (succ-sorted edges)]
    (loop [ids node-ids, color {}, back #{}]
      (if-let [n (first ids)]
        (if (color n)
          (recur (rest ids) color back)
          (let [[color' back'] (dfs-back succ n color back)]
            (recur (rest ids) color' back')))
        back))))

(defn ranks
  "Longest-path rank over the DAG that remains once `back` is reversed:
   rank 0 for a node nothing points at, else one past the deepest predecessor.

   Longest-path rather than a tighter ranking because it keeps every
   prerequisite STRICTLY above everything waiting on it, which is the whole
   claim the vertical axis makes. The cost is edges spanning several ranks; at
   this scale that reads fine and needs no dummy nodes."
  [node-ids edges back]
  (let [es    (map (fn [e]
                     (if (back (edge-key e))
                       {:from (:to e) :to (:from e) :kind (:kind e)}
                       e))
                   edges)
        succ  (update-vals (succ-sorted es) #(mapv first %))
        indeg (reduce (fn [m {:keys [to]}] (update m to (fnil inc 0)))
                      (zipmap node-ids (repeat 0)) es)]
    (loop [queue (into [] (filter #(zero? (indeg %))) node-ids)
           indeg indeg
           rank  (zipmap node-ids (repeat 0))]
      (if-let [u (peek queue)]
        (let [[q' i' r'] (reduce (fn [[q i r] v]
                                   (let [i (update i v dec)
                                         r (update r v max (inc (r u)))]
                                     [(cond-> q (zero? (i v)) (conj v)) i r]))
                                 [(pop queue) indeg rank]
                                 (succ u))]
          (recur q' i' r'))
        rank))))

;; ---------------------------------------------------------------------------
;; Ordering within a rank
;; ---------------------------------------------------------------------------

(defn- positions
  [order]
  (into {} (for [[_ ids] order, [i id] (map-indexed vector ids)] [id i])))

(defn crossings
  "Edge crossings between adjacent ranks, for one ordering. Pairwise: at a
   few-hundred-node cap the merge-sort inversion count is a second
   implementation of the same number for no gain."
  [order rank edges]
  (let [pos (positions order)
        adj (filter #(= 1 (- (rank (:to %)) (rank (:from %)))) edges)]
    (reduce + 0
            (for [[_ es] (group-by #(rank (:from %)) adj)
                  [i e1] (map-indexed vector es)
                  e2     (drop (inc i) es)
                  :let [u1 (pos (:from e1)) v1 (pos (:to e1))
                        u2 (pos (:from e2)) v2 (pos (:to e2))]
                  :when (or (and (< u1 u2) (> v1 v2))
                            (and (> u1 u2) (< v1 v2)))]
              1))))

(defn order-ranks
  "Within-rank ordering: seeded from the list's row order, improved by
   barycenter sweeps.

   **The seed is the point.** `seed-index` is each id's position in the list
   page's rows under the same filter and sort, so the graph is deterministic,
   does not reshuffle when an unrelated issue changes, and reads left-to-right
   the way the other page reads top-to-bottom.

   Alternating down/up sweeps; a node with no neighbour in the adjacent rank
   keeps its own index rather than collapsing to 0. `sort-by` is stable, so
   equal barycenters keep seed order. The ordering with the fewest crossings
   across every sweep INCLUDING the seed is returned, so the sweeps can never
   make it worse. (Measured on this workspace: 17→9 and 9→5.)"
  [rank seed-index edges & [{:keys [iterations] :or {iterations 6}}]]
  (let [seed   (into (sorted-map)
                     (map (fn [[r ids]] [r (vec (sort-by seed-index ids))]))
                     (group-by rank (keys rank)))
        pred   (reduce (fn [m {:keys [from to]}] (update m to (fnil conj []) from)) {} edges)
        succ   (reduce (fn [m {:keys [from to]}] (update m from (fnil conj []) to)) {} edges)
        seed-x (crossings seed rank edges)
        sweep  (fn [order down?]
                 (reduce (fn [o r]
                           (let [pos  (positions o)
                                 nbrs (if down? pred succ)
                                 bary (fn [id]
                                        (let [xs (keep pos (nbrs id))]
                                          (if (seq xs)
                                            (/ (reduce + xs) (double (count xs)))
                                            (double (pos id)))))]
                             (assoc o r (vec (sort-by bary (o r))))))
                         order
                         (cond-> (keys order) (not down?) reverse)))]
    (loop [i 0, order seed, best seed, best-x seed-x]
      (if (>= i iterations)
        best
        (let [o (sweep order (even? i))
              x (crossings o rank edges)]
          (recur (inc i) o (if (< x best-x) o best) (min x best-x)))))))

;; ---------------------------------------------------------------------------
;; Coordinates
;; ---------------------------------------------------------------------------

(defn place
  "Group-local coordinates, origin (0,0). x is the order index times the column
   pitch, with each rank CENTRED in the group's widest rank — that centring is
   what puts a parent over its children and gives a hierarchy the tree shape
   the requirement asks for. y is the rank times the row pitch."
  [order {:keys [node-w node-h col-gap rank-gap]}]
  (let [pitch    (+ node-w col-gap)
        row      (+ node-h rank-gap)
        rank-w   (fn [ids] (- (* pitch (count ids)) col-gap))
        widest   (reduce max 0 (map rank-w (vals order)))]
    {:pos (into {}
                (for [[r ids] order
                      :let [x0 (/ (- widest (rank-w ids)) 2.0)]
                      [i id] (map-indexed vector ids)]
                  [id {:x (+ x0 (* i pitch)) :y (* r row)}]))
     :w   widest
     :h   (- (* row (count order)) rank-gap)}))

(defn pack-bands
  "Groups laid out independently, then flowed into bands: a group that does not
   fit the remaining width starts a new band, and one wider than the budget
   gets a band to itself.

   Strict vertical stacking was the literal request, but this workspace has 41
   groups of which 39 are single beads — that is 39 full-width rows of one box.
   Flowing keeps the reading order row-major, so \"below the one before it\"
   still holds, while the singletons collapse into a few tidy rows."
  [groups {:keys [group-gap band-budget pad]}]
  (let [placed (reduce
                (fn [{:keys [x y band-h bands out]} {:keys [pos w h ids] :as g}]
                  (let [wrap? (and (pos? x) (> (+ x w) band-budget))
                        x     (if wrap? 0.0 x)
                        y     (if wrap? (+ y band-h group-gap) y)
                        band-h (if wrap? h (max band-h h))]
                    {:x      (+ x w group-gap)
                     :y      y
                     :band-h band-h
                     :bands  bands
                     :out    (conj out (assoc g :ox (+ pad x) :oy (+ pad y)))}))
                {:x 0.0 :y 0.0 :band-h 0.0 :bands 0 :out []}
                groups)
        gs     (:out placed)]
    {:groups gs
     :pos    (into {} (for [{:keys [pos ox oy]} gs
                            [id {:keys [x y]}] pos]
                        [id {:x (+ ox x) :y (+ oy y)}]))
     ;; the far edge already carries the leading pad through :ox/:oy, so the
     ;; canvas needs one more for the trailing side and no more than that
     :width  (if (seq gs) (+ pad (reduce max (map #(+ (:ox %) (:w %)) gs))) 0.0)
     :height (if (seq gs) (+ pad (reduce max (map #(+ (:oy %) (:h %)) gs))) 0.0)}))

;; ---------------------------------------------------------------------------
;; Edges as paths
;; ---------------------------------------------------------------------------

(defn- r2
  "Round to 2dp. An unrounded double prints 17 significant figures into
   server-generated path markup, and the morph compares strings."
  [n]
  (/ (Math/round (* 100.0 (double n))) 100.0))

(defn- pt [[x y]] (str (r2 x) " " (r2 y)))

(defn edge-geometry
  "One edge's anchors and SVG path, computed from the two BOXES — never from a
   node's centre, or the line would start inside the card.

   Forward edges leave bottom-centre and enter top-centre with VERTICAL control
   points, so the arrowhead lands square on the target's top edge instead of
   glancing off it. A same-rank edge (two endpoints of a reversed pair that
   tied) runs between the facing side faces. A back edge does too, bowed out by
   a column so it does not run under the ranks it spans.

   `lane` shifts the anchors sideways for a pair joined by BOTH kinds, so the
   dashed dependency is visible beside the solid parent line."
  [boxes {:keys [node-w node-h col-gap rank-gap]} rank {:keys [from to] :as edge} lane]
  (let [a    (boxes from)
        b    (boxes to)
        dx   (* lane 0.15 node-w)
        back? (< (rank to) (rank from))
        same? (= (rank to) (rank from))]
    (cond
      (or same? back?)
      (let [right? (<= (:x a) (:x b))
            p1 [(+ (:x a) (if right? node-w 0)) (+ (:y a) (/ node-h 2))]
            p2 [(+ (:x b) (if right? 0 node-w)) (+ (:y b) (/ node-h 2))]
            bow (* (if right? 1 -1) (if back? (+ col-gap col-gap) (/ col-gap 2)))]
        (assoc edge
               :back? back? :same-rank? same?
               :points [p1 p2]
               :d (str "M" (pt p1)
                       " C" (pt [(+ (first p1) bow) (second p1)])
                       " " (pt [(+ (first p2) bow) (second p2)])
                       " " (pt p2))))

      :else
      (let [p1 [(+ (:x a) (/ node-w 2) dx) (+ (:y a) node-h)]
            p2 [(+ (:x b) (/ node-w 2) dx) (:y b)]
            k  (max (/ rank-gap 2) (* 0.35 (- (second p2) (second p1))))]
        (assoc edge
               :back? false :same-rank? false
               :points [p1 p2]
               :d (str "M" (pt p1)
                       " C" (pt [(first p1) (+ (second p1) k)])
                       " " (pt [(first p2) (- (second p2) k)])
                       " " (pt p2)))))))

(defn- lanes
  "Which edges share a node pair, and which side each takes. Two kinds between
   one pair get -1 and +1; a lone edge gets 0."
  [edges]
  (into {}
        (for [[_ es] (group-by (fn [{:keys [from to]}] #{from to}) edges)
              ;; by kind FIRST, so a parent line and a dependency line always
              ;; take the same sides; then by endpoints, because a pair can
              ;; hold two edges of one kind (a 2-cycle) and input order is not
              ;; a property of the graph
              :let [sorted (sort-by (fn [e] [(str (:kind e)) (:from e) (:to e)]) es)
                    n      (count sorted)]
              [i e] (map-indexed vector sorted)]
          [(edge-key e) (if (= 1 n)
                          0
                          (- (* 2.0 (/ i (dec n))) 1.0))])))

;; ---------------------------------------------------------------------------
;; Entry point
;; ---------------------------------------------------------------------------

(defn layout
  "`{:nodes [{:id …}] :edges [{:from :to :kind}]}` → positions, edge paths,
   canvas size, and what had to be dropped.

   Node ORDER is the seed (see `order-ranks`) and therefore significant; edge
   order is not. Pure and deterministic: the same input always renders the same
   bytes, which is what makes the morph target comparable."
  [{:keys [nodes edges]} & [{:keys [geometry iterations]}]]
  (let [geom     (merge default-geometry geometry)
        node-ids (mapv :id nodes)
        {es :edges dropped :dropped} (normalize-edges node-ids edges)
        seed     (into {} (map-indexed (fn [i id] [id i])) node-ids)
        groups   (components node-ids es)
        laid     (mapv (fn [grp]
                         (let [ids  (filterv grp node-ids)
                               ges  (filterv #(and (grp (:from %)) (grp (:to %))) es)
                               back (feedback-edges ids ges)
                               rk   (ranks ids ges back)
                               ord  (order-ranks rk seed ges {:iterations (or iterations 6)})]
                           (merge (place ord geom)
                                  {:ids ids :rank rk :order ord :back back})))
                       groups)
        {:keys [pos width height] gs :groups} (pack-bands laid geom)
        rank-of  (into {} (mapcat :rank) laid)
        order-of (into {} (for [{:keys [order]} laid
                                [_ ids] order
                                [i id] (map-indexed vector ids)]
                            [id i]))
        group-of (into {} (for [[i {:keys [ids]}] (map-indexed vector gs), id ids] [id i]))
        lane-of  (lanes es)]
    {:nodes (mapv (fn [{:keys [id] :as n}]
                    (merge n (pos id) {:rank (rank-of id)
                                       :order (order-of id)
                                       :group (group-of id)}))
                  nodes)
     :edges (mapv #(edge-geometry pos geom rank-of % (lane-of (edge-key %))) es)
     :groups (mapv #(select-keys % [:ox :oy :w :h]) gs)
     :geometry geom
     :width  (r2 width)
     :height (r2 height)
     :dropped dropped}))

(defn style-vars
  "The canvas element's inline custom properties: the geometry the STYLESHEET
   reads back. §7's dynamic-value exception, written the way `labels/pill-attrs`
   writes a colour — as the properties the component already reads, never as raw
   `width`/`height` — so the default appearance stays a class rule."
  [{:keys [width height geometry]}]
  (let [{:keys [node-w node-h]} geometry]
    (string/join ";" [(str "--mc-graph-w:" width "rem")
                      (str "--mc-graph-h:" height "rem")
                      (str "--mc-graph-node-w:" node-w "rem")
                      (str "--mc-graph-node-h:" node-h "rem")])))
