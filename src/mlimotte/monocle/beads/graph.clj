(ns mlimotte.monocle.beads.graph
  "The graph MODEL: a parsed issue set and the list's own filter pipeline in,
   `{:nodes :edges :omitted}` out. Pure — no bd, no HTML, no coordinates.
   `mlimotte.monocle.layout` turns the result into geometry.

   **The nodes are the list's rows.** This runs `tree/assemble`,
   `query/filter-tree`, `query/sort-tree` and `tree/flatten-tree` — the same
   functions in the same order as `views/issue-grid` — so the two pages agree
   about which issues are in scope, which are context, and what order they come
   in. That order is also the layout's seed, so the graph reads left-to-right
   the way the list reads top-to-bottom. Reimplementing any of it here would be
   two answers to one question.

   **Hierarchy comes from `:parent`, never from the `parent-child` edge
   records.** They are the same relation twice: measured 2026-08-27 against bd
   1.0.3, all 96 `parent-child` records in this workspace matched the 96
   `:parent` pairs exactly. `:parent` wins because `tree/assemble` already
   builds the list from it, and two sources could disagree about who is whose
   child. A record that DOES disagree is kept as an extra edge rather than
   dropped — bd said it, so it gets drawn.

   **The cap takes whole groups.** A group split across the boundary would draw
   edges to nothing; a bead's neighbours are the reason it is worth looking at.
   A single group larger than the cap is taken anyway, because rendering
   nothing is not an answer."
  (:require [mlimotte.monocle.beads.tree :as tree]
            [mlimotte.monocle.layout :as layout]))

(defn- hierarchy-edges
  "Parent→child edges from `:parent`, for the parents actually in scope."
  [issues known]
  (into [] (keep (fn [{:keys [id parent]}]
                   (when (known parent)
                     {:from parent :to id :kind :parent-child})))
        issues))

(defn- dependency-edges
  "Typed edges from the parsed `:dep-edges`, minus `:parent-child` — that kind
   restates `:parent`, which `hierarchy-edges` already drew. A `:parent-child`
   record naming someone OTHER than `:parent` is the disagreement case and is
   kept.

   An edge whose far end the filter removed is dropped HERE, not left for
   `layout/normalize-edges`: the groups the cap works in are derived from this
   edge set, and an edge pointing out of it would drag a nonexistent id into a
   group."
  [issues known]
  (let [parent-of (into {} (map (juxt :id :parent)) issues)]
    (into [] (comp (mapcat :dep-edges)
                   (filter (fn [{:keys [from to]}] (and (known from) (known to))))
                   (remove (fn [{:keys [from to kind]}]
                             (and (= :parent-child kind)
                                  (= from (parent-of to))))))
          issues)))

(defn- group-cap
  "Groups in seed order, taken while the running node count fits `max-nodes`.
   Returns `[kept-id-set omitted]`, where `omitted` is what the page says it
   left out (ui-conventions §16)."
  [node-ids edges max-nodes]
  (let [groups (layout/components node-ids edges)]
    (loop [[g & more] groups, kept #{}, n 0, skipped 0, skipped-n 0]
      (cond
        (nil? g)
        [kept (when (pos? skipped) {:groups skipped :issues skipped-n})]

        ;; the first group is taken whatever its size — a graph of nothing is
        ;; not a smaller answer, it is no answer
        (or (zero? n) (<= (+ n (count g)) max-nodes))
        (recur more (into kept g) (+ n (count g)) skipped skipped-n)

        :else
        (recur more kept n (inc skipped) (+ skipped-n (count g)))))))

(defn build
  "Filtered, sorted issue ROOTS (what `views/issue-grid` already computes) →
   `{:nodes :edges :omitted}`.

   `nodes` are whole issue maps in list-row order, each keeping the `:match?`
   the filter stamped, so the renderer can dim context kin exactly as the list
   dims context rows. `max-nodes` bounds the drawing; `:omitted` is nil when it
   did not bite."
  [roots max-nodes]
  (let [issues (vec (tree/flatten-tree roots))
        known  (into #{} (map :id) issues)
        edges  (into (hierarchy-edges issues known) (dependency-edges issues known))
        ids    (mapv :id issues)
        [kept omitted] (group-cap ids edges max-nodes)]
    {:nodes   (filterv (comp kept :id) issues)
     :edges   (filterv #(and (kept (:from %)) (kept (:to %))) edges)
     :omitted omitted}))
