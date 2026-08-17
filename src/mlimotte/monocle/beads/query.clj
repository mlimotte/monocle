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

(defn matches
  "Every MATCHING issue in the filtered tree, depth-first — context rows are
   excluded (FR-002f). One traversal serves the count, the active-filter line,
   and the single-match rule below; a second one would eventually disagree
   with this one about whether a context row counts."
  [roots]
  (reduce (fn [acc {:keys [match? children] :as node}]
            (-> (cond-> acc match? (conj node))
                (into (matches children))))
          [] roots))

(defn count-matches
  "Number of MATCHING issues in the filtered tree — context rows do not count
   (FR-002f)."
  [roots]
  (count (matches roots)))

(defn sole-match
  "The one matching issue when the current view leaves EXACTLY one, else nil.
   Narrowing to a single issue is an answer, not a list, so the caller opens
   it (views/auto-open-single); zero and several are both \"not yet\"."
  [roots]
  (let [ms (matches roots)]
    (when (= 1 (count ms)) (first ms))))

(defn status-pred
  "Predicate for the status filter. Absent/blank matches bd's default set —
   everything except closed; \"all\" matches everything; otherwise a
   comma-separated list of statuses, matching bd --status (contracts/bd-cli.md)."
  [status]
  (cond
    (string/blank? status) #(not= "closed" (:status %))
    (= "all" status)       (constantly true)
    :else                  (comp boolean (set (string/split status #",")) :status)))

(defn ready-pred
  "`bd ready`'s predicate, computed in-process over the FULL issue set.

   An issue is ready when it is **open**, is **not ephemeral**, and has **no
   `blocks` edge to an issue that is not closed**. Everything in that sentence
   was measured against bd 1.0.3 on 2026-08-17, because bd documents `ready`
   only as \"open issues with no active blockers\" and warns in the same breath
   that `bd list --ready` is NOT equivalent:

   - `parent-child` edges do not block — an open child of an open epic is
     ready, and so is the epic.
   - a blocker stops blocking only when it is CLOSED. An `in_progress` blocker
     still blocks.
   - `deferred` needs no rule of its own: `--defer` sets the STATUS, and bd
     flips it back to open once the date passes (a past `defer_until` on an
     open issue is ready). The status field is authoritative.
   - a blocker id that resolves to nothing does not block. Nothing can be
     proven about it, and refusing to show work over a dangling edge hides it
     with no way for the user to see why.

   Checked against `bd ready` itself on four workspaces (1117 issues, 33 ready
   between them): identical sets. The FILTERING is what is mimicked, not the
   CLI's presentation — `bd ready` also defaults to `-n 10` and a priority
   sort, where the grid keeps the user's own sort and its own paging.

   Takes the whole set because readiness is not a property of one issue: it is
   a join against every blocker's status, which is exactly why this cannot be a
   `filter-pred` clause and why the tracker's own answer needs the full read
   the grid already makes (FR-024a)."
  [issues]
  (let [unresolved (into #{} (comp (remove #(= "closed" (:status %))) (map :id)) issues)]
    (fn [issue]
      (and (= "open" (:status issue))
           (not (:ephemeral issue))
           (not-any? unresolved (:blocked-by issue))))))

(defn filter-pred
  "Combined predicate for the view params. Evaluated in-process over the tree
   (FR-024a), but bd's flag semantics are AUTHORITATIVE for what each filter
   means (FR-024c): `--label` is AND (all given labels), `--title-contains`
   is case-INsensitive, priority is 0–4 with 0 highest, `--status` accepts a
   comma-separated list, and closed is excluded by default.

   :q additionally matches the issue ID (substring, case-insensitive) —
   Monocle's own extension beyond `--title-contains` (FR-003 sanctions the
   divergence); every bd --title-contains match is still a :q match.

   **`:ready` REPLACES the status filter rather than joining it**, and that is
   bd's own shape: `bd ready` is open-only and takes no `--status`, while it
   does take `--assignee`, `--label`, `--priority` and `--type` — which is
   exactly the set that still composes here. Adding the two would let a status
   selection silently subtract from a set that is already open-only, so the
   surface disables the status row instead (views/status-checks).

   The 1-arity is the no-ready form; `:ready` needs the full issue set."
  ([params] (filter-pred params nil))
  ([{:keys [q ready status type priority assignee label]} all-issues]
   (let [preds (cond-> [(if ready (ready-pred all-issues) (status-pred status))]
                 type     (conj #(= type (:type %)))
                 priority (conj (let [p (parse-long (str priority))]
                                  #(= p (:priority %))))
                 assignee (conj #(= assignee (:assignee %)))
                 label    (conj (let [wanted (string/split label #",")]
                                  (fn [i] (every? (set (:labels i)) wanted))))
                 q        (conj (let [ql   (string/lower-case q)
                                      hit? #(string/includes? (string/lower-case (str %)) ql)]
                                  (fn [i] (or (hit? (:title i)) (hit? (:id i)))))))]
     (apply every-pred preds))))

(defn id-jump
  "The issue whose id `q` names outright, or nil. Matching is EXACT (after a
   trim) and case-insensitive: a substring match is what :q already does, and
   making `bd` mean \"every id containing bd\" would turn every short search
   into a jump.

   An id in the search box is a JUMP, not a filter — see `id-jump-pred`."
  [q issues]
  (when-not (string/blank? (str q))
    (let [wanted (string/lower-case (string/trim (str q)))]
      (some #(when (= wanted (string/lower-case (str (:id %)))) %) issues))))

(defn id-jump-pred
  "The whole filter predicate when the search box names an id: that issue and
   nothing else.

   Every OTHER filter is deliberately disregarded. Naming an issue outright is
   an unambiguous request for THAT issue, and the filters are a way of finding
   one you cannot name — so a closed issue stays reachable by id while the
   status filter hides closed, which is exactly when someone types an id."
  [id]
  #(= id (:id %)))

(defn paginate
  "1-based `page` slice of `roots` — page-size counts ROOTS, and every root
   brings all its descendants (FR-024b)."
  [roots page page-size]
  (let [p (max 1 (or page 1))]
    (into [] (comp (drop (* (dec p) page-size)) (take page-size)) roots)))
