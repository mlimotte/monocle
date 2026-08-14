(ns mlimotte.monocle.beads.query
  "Filter, sort, and page the assembled issue tree. Sorting and paging apply
   to TOP-LEVEL issues only (FR-002e, research.md D13): children are ordered
   by the same key among their siblings and never move out from under their
   parent, and a page is N roots plus ALL their descendants — no subtree is
   ever split across a page boundary, so row count per page varies. Filtering
   keeps ancestors as context rows (FR-002f) and matches bd's flag semantics
   exactly (FR-024c)."
  (:require [clojure.string :as string]
            [mlimotte.monocle.beads.issue :as issue]))

(def sort-keys
  "Recognized sort keys. \"date\" is the status-aware column (FR-021a) — no bd
   sort key expresses it, which is one reason sorting is in-process."
  #{"priority" "status" "type" "id" "title" "assignee" "created" "updated"
    "closed" "date"})

(defn- sort-value
  "The comparable value `sort-key` orders `issue` by. Strings are lowercased
   so text sorts are case-insensitive."
  [sort-key issue]
  (let [v (case sort-key
            "priority" (:priority issue)
            "status"   (:status issue)
            "type"     (:type issue)
            "id"       (:id issue)
            "title"    (:title issue)
            "assignee" (:assignee issue)
            "created"  (:created-at issue)
            "updated"  (:updated-at issue)
            "closed"   (:closed-at issue)
            "date"     (:at (issue/date-cell issue))
            nil)]
    (if (string? v) (string/lower-case v) v)))

(defn- directed-compare
  "Comparator honoring `dir` (\"asc\"/\"desc\") with nils LAST either way, so
   issues missing the sort field never lead the list."
  [dir]
  (fn [a b]
    (cond
      (= a b)  0
      (nil? a) 1
      (nil? b) -1
      :else    (cond-> (compare a b) (= dir "desc") -))))

(defn sort-tree
  "Reorder roots by `sort-key`/`dir`; each :children vector is sorted by the
   same key among itself, recursively. Unrecognized or absent sort-key → input
   order (bd's own default order)."
  [roots sort-key dir]
  (if (contains? sort-keys sort-key)
    (let [cmp   (directed-compare dir)
          step  (fn step [nodes]
                  (->> nodes
                       (mapv #(update % :children step))
                       (sort-by #(sort-value sort-key %) cmp)
                       vec))]
      (step roots))
    roots))

(defn filter-tree
  "Keep nodes satisfying `pred`, plus their ancestors as CONTEXT rows
   (FR-002f): every kept node carries :match? — false means it is shown only
   because a descendant matched. A subtree with no match anywhere is dropped.
   A matching issue is never displayed without its lineage."
  [roots pred]
  (letfn [(step [node]
            (let [kids (into [] (keep step) (:children node))
                  m?   (boolean (pred node))]
              (when (or m? (seq kids))
                (assoc node :children kids :match? m?))))]
    (into [] (keep step) roots)))

(defn count-matches
  "Number of MATCHING issues in the filtered tree — context rows do not count
   (FR-002f)."
  [roots]
  (reduce (fn [n {:keys [match? children]}]
            (+ n (if match? 1 0) (count-matches children)))
          0 roots))

(defn status-pred
  "Predicate for the status filter. Absent/blank matches bd's default set —
   everything except closed; \"all\" matches everything; otherwise a
   comma-separated list of statuses, matching bd --status (contracts/bd-cli.md)."
  [status]
  (cond
    (string/blank? status) #(not= "closed" (:status %))
    (= "all" status)       (constantly true)
    :else                  (comp boolean (set (string/split status #",")) :status)))

(defn filter-pred
  "Combined predicate for the view params. Evaluated in-process over the tree
   (FR-024a), but bd's flag semantics are AUTHORITATIVE for what each filter
   means (FR-024c): `--label` is AND (all given labels), `--title-contains`
   is case-INsensitive, priority is 0–4 with 0 highest, `--status` accepts a
   comma-separated list, and closed is excluded by default.

   :q additionally matches the issue ID (substring, case-insensitive) —
   Monocle's own extension beyond `--title-contains` (FR-003 sanctions the
   divergence); every bd --title-contains match is still a :q match."
  [{:keys [q status type priority assignee label]}]
  (let [preds (cond-> [(status-pred status)]
                type     (conj #(= type (:type %)))
                priority (conj (let [p (parse-long (str priority))]
                                 #(= p (:priority %))))
                assignee (conj #(= assignee (:assignee %)))
                label    (conj (let [wanted (string/split label #",")]
                                 (fn [i] (every? (set (:labels i)) wanted))))
                q        (conj (let [ql   (string/lower-case q)
                                     hit? #(string/includes? (string/lower-case (str %)) ql)]
                                 (fn [i] (or (hit? (:title i)) (hit? (:id i)))))))]
    (apply every-pred preds)))

(defn page-count
  "Number of pages for `n-roots` at `page-size` roots per page; at least 1."
  [n-roots page-size]
  (max 1 (long (Math/ceil (/ n-roots (double page-size))))))

(defn paginate
  "1-based `page` slice of `roots` — page-size counts ROOTS, and every root
   brings all its descendants (FR-024b)."
  [roots page page-size]
  (let [p (max 1 (or page 1))]
    (into [] (comp (drop (* (dec p) page-size)) (take page-size)) roots)))
