(ns mlimotte.monocle.beads.issue
  "The ONLY parser of bd's JSON (Principle I.3): converts bd issue objects to
   Monocle issue maps per specs/001-bd-issue-list/data-model.md. A change in
   bd's output shape must break here and nowhere else.

   bd omits empty fields entirely, so every issue carries a different subset of
   keys — nothing downstream may assume a key is present, and this parser never
   invents one (absent stays absent; :labels is absent, not []).

   Two source shapes, neither a superset of the other (research.md M6):
   - `bd list --json`: roll-up counts; `dependencies` are EDGE records
     (issue_id/depends_on_id) with no id or title. They carry no title to
     render, so `:dependencies` drops them — but they ARE the workspace's
     whole dependency graph, and `parse-edges` keeps that (monocle-8rd).
   - `bd show --long --json`: an ARRAY of one issue; relations are full
     records, reduced to :id :title :status :relation at parse time so the
     inlined descriptions never reach a renderer (FR-031)."
  (:require [java-time.api :as jt]))

(defn- parse-instant
  "ISO timestamp string → Instant, nil when absent or unparseable."
  [s]
  (when s
    (try (jt/instant s)
         (catch Exception _
           (try (jt/instant (jt/offset-date-time s))
                (catch Exception _ nil))))))

(defn- parse-relations
  "Relation records → [{:id :title :status :relation}], keeping ONLY those four
   fields (FR-031). Records without an :id (bd list's edge records) are
   dropped. nil when nothing survives, so the key stays absent."
  [rels]
  (not-empty
   (into []
         (keep (fn [{:keys [id title status dependency_type]}]
                 (when id
                   (cond-> {:id id}
                     title           (assoc :title title)
                     status          (assoc :status status)
                     dependency_type (assoc :relation dependency_type)))))
         rels)))

(defn parse-blockers
  "Dependency records → the SET of ids this issue is blocked by, nil when it is
   blocked by nothing. Only `blocks` edges count: `parent-child` rides in the
   same array and does NOT block, which is measurable — bd reports an open
   child of an open epic as ready (verified 2026-08-17 against bd 1.0.3).

   **Both wire shapes, because they disagree on every key** (research M6):
   `bd list` gives EDGE records (`depends_on_id` + `type`) and `bd show --long`
   gives full records (`id` + `dependency_type`). The blocker's id is
   `depends_on_id` in one and `id` in the other."
  [deps]
  (not-empty
   (into #{}
         (keep (fn [{:keys [id depends_on_id type dependency_type]}]
                 (when (= "blocks" (or type dependency_type))
                   (or depends_on_id id))))
         deps)))

(defn parse-edges
  "Dependency records → the issue's OUTBOUND graph edges,
   `[{:from id :to id :kind kw}]`, nil when there are none.

   **Direction.** bd's record says `issue_id depends_on depends_on_id`, so the
   thing depended UPON is `:from` and the thing waiting is `:to`. That is the
   direction a reader of a drawn graph expects: a prerequisite sits above what
   it holds up, and one rank axis then serves both edge kinds.

   `:kind` is bd's own spelling, keywordised — `:blocks`, `:parent-child`, and
   whatever else bd grows. Nothing is filtered here: a parser reports what the
   tracker said, and the caller decides which kinds it draws (the graph page
   ignores `:parent-child`, because `:parent` already carries the hierarchy and
   the two are the same 96 pairs — measured 2026-08-27 against bd 1.0.3).

   Both wire shapes, like `parse-blockers`: `bd list` names the far end
   `depends_on_id` and the kind `type`; `bd show --long` names them `id` and
   `dependency_type`, and the record IS the far end."
  [owner-id deps]
  (not-empty
   (into []
         (keep (fn [{:keys [id depends_on_id type dependency_type]}]
                 (when-let [far (or depends_on_id id)]
                   {:from far :to owner-id :kind (keyword (or type dependency_type))})))
         deps)))

(defn parse-comments
  "`bd comments <id> --json` output → [{:id :author :text :created-at}], oldest
   FIRST. Shape VERIFIED 2026-08-13 against bd 1.0.3 by creating a comment in a
   scratch workspace (resolves research.md O1): objects carry id, issue_id,
   author, text, created_at. `bd show --long` inlines the SAME objects under
   `comments`, so this parses both.

   **The order is established here, not left to bd.** bd happens to emit them
   oldest-first today, but it contracts nothing, and a log read out of order is
   wrong in a way nobody notices until the conversation stops making sense. One
   sort here covers both source shapes.

   The tiebreak is load-bearing rather than defensive: bd reports `created_at`
   to the SECOND (measured 2026-08-17 — two comments added in one second come
   back with identical timestamps), so the timestamp alone does not order them.
   Comment ids are UUIDv7, whose leading bytes ARE the timestamp at millisecond
   precision, so they sort by time within the second."
  [arr]
  (->> arr
       (mapv (fn [{:keys [id author text created_at]}]
               (cond-> {}
                 id         (assoc :id id)
                 author     (assoc :author author)
                 text       (assoc :text text)
                 created_at (assoc :created-at (parse-instant created_at)))))
       (sort-by (juxt :created-at :id))
       vec))

(def ^:private field-specs
  "bd JSON key → [monocle key, convert]. A convert returning nil drops the key."
  {:id                  [:id identity]
   :title               [:title identity]
   :status              [:status identity]
   :issue_type          [:type identity]
   :priority            [:priority identity]
   :assignee            [:assignee identity]
   :owner               [:owner identity]
   :labels              [:labels #(not-empty (vec %))]
   :parent              [:parent identity]
   :created_at          [:created-at parse-instant]
   :updated_at          [:updated-at parse-instant]
   :started_at          [:started-at parse-instant]
   :closed_at           [:closed-at parse-instant]
   :close_reason        [:close-reason identity]
   :description         [:description identity]
   :design              [:design identity]
   :acceptance_criteria [:acceptance identity]
   :notes               [:notes identity]
   :estimated_minutes   [:estimated-minutes identity]
   :created_by          [:created-by identity]
   ;; a wisp — a short-lived issue subject to TTL compaction. bd's own `ready`
   ;; excludes them (`--include-ephemeral` opts back in), so the readiness
   ;; predicate needs to see the flag; the key is absent on an ordinary issue.
   :ephemeral           [:ephemeral identity]
   :comment_count       [:comment-count identity]
   :dependency_count    [:dependency-count identity]
   :dependent_count     [:dependent-count identity]
   :dependencies        [:dependencies parse-relations]
   :dependents          [:dependents parse-relations]
   ;; `bd show --long` inlines the whole comment array; an issue with none
   ;; omits the key entirely, so the panel needs no second bd call
   :comments            [:comments #(not-empty (parse-comments %))]})

(defn parse-issue
  "One bd JSON issue object (keyword keys) → an issue map. Only keys bd
   reported appear in the result.

   `:blocked-by` and `:dep-edges` are the DERIVED keys and so are not in
   `field-specs`, which is a table of what bd reports. All three read the same
   `dependencies` array and answer different questions — what to render
   (`:dependencies`), which ids hold this one up (`:blocked-by`), and which
   typed edges leave it (`:dep-edges`) — and they cannot share a spec because
   that table maps each bd key to exactly one of ours."
  [m]
  (let [deps    (:dependencies m)
        blocked (parse-blockers deps)
        edges   (parse-edges (:id m) deps)]
    (cond-> (reduce-kv (fn [acc bd-k [k f]]
                         (if-some [v (get m bd-k)]
                           (if-some [pv (f v)] (assoc acc k pv) acc)
                           acc))
                       {} field-specs)
      blocked (assoc :blocked-by blocked)
      edges   (assoc :dep-edges edges))))

(defn parse-list
  "`bd list --json` output (a flat array) → vector of issue maps."
  [arr]
  (mapv parse-issue arr))

(defn parse-show
  "`bd show <id> --long --json` output (an array of one) → one issue map,
   nil when empty. The map carries :comments when the issue has any — bd
   inlines the full array (verified 2026-08-15 against bd 1.0.3: 32 comments
   in, 32 out, identical to `bd comments`)."
  [arr]
  (some-> (first arr) parse-issue))

(defn parse-write
  "A write's own `--json` output → one issue map, nil when empty.

   This is the SHORT record and must not be mistaken for a full one. Verified
   2026-08-15 against bd 1.0.3: it carries only id, title, status, priority,
   issue_type, owner, created_at, created_by, updated_at — it omits labels,
   acceptance_criteria, close_reason, closed_at, started_at, parent, and every
   long-form field. Because `parse-issue` never invents a key, those come back
   ABSENT rather than nil, so a caller that needs one is forced to re-read
   (FR-003: every write is followed by `show-issue`). Use this for the affected
   id and for nothing else.

   Two wire shapes, both handled: `bd update` returns an ARRAY of one,
   `bd create` returns a bare OBJECT."
  [out]
  (some-> (if (sequential? out) (first out) out) parse-issue))

(defn date-cell
  "The status-aware date (FR-002b/c): the most recent lifecycle event a row can
   prove, as {:event :closed|:started|:created :at Instant}. Presence-driven —
   an issue missing the date its state calls for falls down the chain rather
   than rendering blank, and the cell names whichever event it settled on.
   :created-at is the guaranteed floor (869/869 measured)."
  [{:keys [closed-at started-at created-at]}]
  (cond
    closed-at  {:event :closed :at closed-at}
    started-at {:event :started :at started-at}
    :else      {:event :created :at created-at}))
