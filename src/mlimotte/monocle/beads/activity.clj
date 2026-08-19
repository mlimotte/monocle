(ns mlimotte.monocle.beads.activity
  "The workspace activity log — `.beads/interactions.jsonl`, read as a FILE.

   **Why a file and not a bd command.** bd has no workspace-wide history verb
   (verified 2026-08-19 against bd 1.0.3). `bd history <id>` is the nearest
   thing and answers a different question badly for this one: it is per-issue,
   it returns a FULL SNAPSHOT of the issue at every database commit whether or
   not that commit touched it, and its `Committer` is the literal string
   \"beads\". This file is the only place bd records WHO changed WHAT, from
   WHAT, to WHAT. Principle I.1 already names `.beads/issues.jsonl` beside the
   CLI as a source of issue data; this is the same kind of read, and I.3 is why
   the parsing is here and not in a view.

   **What bd actually writes here — measured, not taken from the docs.**
   Against bd 1.0.3 on 2026-08-19, one issue driven through every `bd update`
   verb in a throwaway workspace: `status`, `priority` and `assignee` changes
   are logged; `title`, `description`, `type`, label add/remove, comments, and
   an issue being CREATED are not. A surface built on this file is therefore
   complete about three fields and blind everywhere else, and it MUST say so —
   an activity log read as \"everything that happened\" is worse than no log.
   (monocle-4r7's research recorded status and priority only; assignee was
   missed there. 9 assignee entries exist in ../thread's log.)

   Never throws. `read-log` returns
     {:ok? true  :entries [...] :total n :skipped k :absent? bool}
     {:ok? false :kind :unreadable :message s}
   so an I/O failure becomes a visible error state rather than a feed that
   silently shows nothing (Principle I.4). A file that does not EXIST is not a
   failure either, and an empty answer is an answer — though `:absent?` is the
   RARE branch: `bd init` creates the log at zero bytes (verified 2026-08-19),
   so an untouched workspace normally has an empty file rather than no file."
  (:require [cheshire.core :as json]
            [clojure.java.io :as io]
            [clojure.string :as string]
            [java-time.api :as jt]))

(def log-path
  "The log's path inside a workspace directory. bd owns the name; it lives here
   with the rest of what Monocle knows about bd's output."
  ".beads/interactions.jsonl")

(def logged-fields
  "The fields bd records here, in the order a coverage note should name them.
   Measured, not documented — see the namespace docstring. This is a FACT about
   bd, so it lives beside the parser rather than in the sentence that renders
   it."
  ["status" "priority" "assignee"])

(def unlogged
  "What a reader would reasonably expect in an activity log and will NOT find,
   for the same reason `logged-fields` exists: the gap has to be stated, and
   stating it from a list beside the measurement is how it stays true."
  ["title" "description" "type" "labels" "comments" "an issue being created"])

(def ^:private placeholder-reason
  "What `bd close` stores when it is given no reason: the literal word
   `Closed`, which looks like data while saying nothing (002 research M4, and
   `client/close-issue!` refuses to send one for the same reason). Suppressed
   on the way OUT rather than rendered as though someone typed it."
  "Closed")

(defn- instant
  "bd stamps `created_at` here as ISO-8601 UTC (`2026-08-19T14:36:38.240021Z`)
   — one shape across every entry in both workspaces measured. nil for anything
   else, which demotes the entry to file order instead of dropping it."
  [s]
  (when s
    (try (jt/instant (str s)) (catch Exception _ nil))))

(defn- parse-entry
  "One JSONL line → the row shape a feed renders, or nil when the line is not a
   JSON object at all.

   An unrecognised `kind` is KEPT, with whatever fields it does carry: bd
   appends other kinds here (`bd audit record`), and a row saying \"something
   happened to this issue\" is more honest than a row that vanished. `n` is the
   line's position, which becomes the tiebreak in `read-log`."
  [n line]
  (when-not (string/blank? line)
    (when-let [o (let [v (try (json/parse-string line true) (catch Exception _ nil))]
                   ;; `map?`, not merely non-nil: a bare JSON array parses fine
                   ;; and then blows up inside map destructuring, which would
                   ;; turn one odd line into an unreadable-log error page
                   (when (map? v) v))]
      (let [{:keys [id kind created_at actor issue_id extra]} o
            {:keys [field old_value new_value reason]} (when (map? extra) extra)]
        {:id       id
         :kind     kind
         :at       (instant created_at)
         :actor    actor
         :issue-id issue_id
         :field    field
         :old      old_value
         :new      new_value
         :reason   (when-not (= placeholder-reason reason) (not-empty (str reason)))
         :seq      n}))))

(defn- newest-first
  "Sort key: timestamp then file position, both descending.

   The file is append-only and already chronological, so position alone would
   very nearly do — but entries can arrive out of order when Dolt branches are
   merged, and `created_at` is the claim the entry itself makes. Position stays
   as the tiebreak because two changes inside the same millisecond are common
   (a close writes a status entry immediately after the update that preceded
   it). An entry whose timestamp did not parse sorts to the OLD end rather than
   jumping the queue on a nil."
  [{:keys [at seq]}]
  [(if at (.toEpochMilli ^java.time.Instant at) Long/MIN_VALUE) seq])

(defn read-log
  "The workspace activity log at `dir`, newest first. `:limit` caps the
   returned entries; `:total` always counts every entry parsed, so a caller can
   say what it left out rather than truncating silently.

   `:skipped` counts non-blank lines that were not JSON objects. A log is
   append-only and machine-written, so this should be 0 — it is reported
   because a non-zero one means Monocle is reading something it does not
   understand, which is worth seeing rather than swallowing."
  [dir & {:keys [limit]}]
  (let [f (io/file dir log-path)]
    (if-not (.exists f)
      {:ok? true :entries [] :total 0 :skipped 0 :absent? true}
      (try
        (with-open [r (io/reader f)]
          (let [lines   (vec (line-seq r))
                parsed  (into [] (keep-indexed parse-entry) lines)
                ordered (sort-by newest-first #(compare %2 %1) parsed)]
            {:ok?     true
             :total   (count parsed)
             :skipped (- (count (remove string/blank? lines)) (count parsed))
             :entries (vec (cond->> ordered limit (take limit)))}))
        (catch Exception e
          {:ok? false :kind :unreadable :message (ex-message e)})))))
