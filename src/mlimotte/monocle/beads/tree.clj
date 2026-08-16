(ns mlimotte.monocle.beads.tree
  "Assemble the issue tree from bd's flat list. bd's JSON is ALWAYS flat —
   --tree affects only human output (research.md M9) — so Monocle derives
   :children and :depth from :parent.

   Assembly is defensive (research.md D12): a root is an issue with no
   :parent, OR one whose :parent id is absent from the set (an orphan renders
   at top level rather than vanishing — FR-003 no-silent-exclusion), OR one
   reachable from itself through :parent (a cycle is broken, its members
   rendered as roots, rather than hanging the request). bd guarantees Monocle
   neither acyclicity nor referential integrity.")

(defn- in-cycle?
  "True when `id` is reachable from itself through :parent within `by-id`."
  [by-id id]
  (loop [cur (get-in by-id [id :parent])
         seen #{id}]
    (cond
      (nil? cur)                  false
      (not (contains? by-id cur)) false
      (= cur id)                  true
      (contains? seen cur)        false ; a cycle above id, not through it
      :else (recur (get-in by-id [cur :parent]) (conj seen cur)))))

(defn assemble
  "Flat issue seq → vector of roots, each carrying :depth (0-based) and
   :children (vector, recursively assembled). Input order is preserved for
   roots and among siblings; sorting is query's job. Terminates on orphans,
   self-parents, and cycles."
  [issues]
  (let [by-id (into {} (map (juxt :id identity)) issues)
        root? (fn [{:keys [id parent]}]
                (or (nil? parent)
                    (not (contains? by-id parent))
                    (in-cycle? by-id id)))
        kids  (group-by :parent (remove root? issues))
        build (fn build [issue depth]
                (assoc issue
                       :depth depth
                       :children (mapv #(build % (inc depth))
                                       (get kids (:id issue) []))))]
    (into [] (comp (filter root?) (map #(build % 0))) issues)))

(defn flatten-tree
  "Roots → the flat row seq in render order (pre-order walk), each row keeping
   its :depth. This is the order the grid displays.

   `collapsed` is a set of ids whose descendants are OMITTED — the rows are
   absent from the DOM, not hidden by CSS, so row counts, keyboard navigation,
   and the rendered document all agree on what is on screen. A collapsed node
   keeps its own :children, which is what tells the renderer it has a subtree
   to offer back."
  ([roots] (flatten-tree roots #{}))
  ([roots collapsed]
   (mapcat (fn [{:keys [id children] :as issue}]
             (cons issue (when-not (contains? collapsed id)
                           (flatten-tree children collapsed))))
           roots)))
