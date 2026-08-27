(ns mlimotte.monocle.beads.client
  "The `bd` process boundary: invoke bd in a workspace directory via
   babashka.process, bounded by a hard timeout. The workspace is selected
   ENTIRELY by :dir — bd resolves it by walking up from cwd (research.md M1);
   `--db` is deliberately never used.

   `run` never throws. It returns
     {:ok? true  :out <parsed JSON>}
     {:ok? false :kind :timeout|:exit|:parse :exit-code n :stderr s :cmd v}
   so every caller renders an error state instead of relying on middleware
   (FR-005, FR-005c). `show-issue` adds :kind :not-found — bd's own wording for
   an unknown id is matched here, not by a render path.

   User-supplied ids are argv, and bd parses flags in any position: every id
   goes after a `--` separator and is shape-checked first, so `?issue=--db=…`
   cannot smuggle a flag past :dir. Contract:
   specs/001-bd-issue-list/contracts/bd-cli.md."
  (:require [babashka.process :as p]
            [cheshire.core :as json]
            [clojure.string :as string]
            [mlimotte.monocle.web.kvstore :as kvstore]
            [taoensso.telemere :as log]))

(defn run
  "Invoke `bd args…` in workspace directory `dir`. Parses stdout as JSON unless
   `:json? false`. Never throws; see namespace docstring for the return shape."
  [{:keys [bd-bin timeout-ms] :or {bd-bin "bd" timeout-ms 10000}} dir args
   & {:keys [json?] :or {json? true}}]
  (let [cmd   (into [bd-bin] (map str args))
        start (System/currentTimeMillis)
        proc  (try (p/process cmd {:dir dir :out :string :err :string})
                   (catch Exception e e))]
    (if (instance? Exception proc)
      ;; spawn failure — bd missing from PATH, or dir gone
      {:ok? false :kind :exit :exit-code nil :stderr (ex-message proc) :cmd cmd}
      (let [res (deref proc timeout-ms ::timeout)]
        (log/log! {:level :debug
                   :data  {:msg "bd" :cmd cmd :dir dir
                           :ms  (- (System/currentTimeMillis) start)
                           :timeout? (= ::timeout res)}})
        (if (= ::timeout res)
          (do (p/destroy-tree proc)
              {:ok? false :kind :timeout :timeout-ms timeout-ms :stderr "" :cmd cmd})
          (let [{:keys [exit out err]} res]
            (cond
              (not (zero? exit))
              ;; :stdout rides along on failure because bd puts a WRITE's
              ;; rejection there, not on stderr — see `failure-message`
              {:ok? false :kind :exit :exit-code exit :stderr err :stdout out :cmd cmd}

              (not json?)
              {:ok? true :out out}

              :else
              (try {:ok? true :out (json/parse-string out true)}
                   (catch Exception e
                     {:ok? false :kind :parse :exit-code exit
                      :stderr (str (ex-message e)) :cmd cmd})))))))))

;; The bd invocations Monocle depends on (contracts/bd-cli.md). Command lines
;; live here so a bd CLI change breaks in one place.

(def ^:private id-re
  "A well-formed Beads id: alphanumeric, with . _ - allowed after the first
   character (e.g. `monocle-4mk.3.7`)."
  #"^[A-Za-z0-9][A-Za-z0-9._-]*$")

(defn valid-id?
  "True when `id` is a well-formed Beads id. Ids reach argv from the query
   string, and bd parses flags in ANY position, so an id starting with `-`
   would be a flag — `--db=…` would redirect bd at another database. Argv puts
   every id after `--`; this check is the second lock on the same door."
  [id]
  (boolean (re-matches id-re (str id))))

(defn- malformed-id
  "A malformed id names no issue, so it is a not-found — never a bd call."
  [id]
  {:ok? false :kind :not-found :exit-code nil
   :stderr (str "malformed issue id: " (pr-str id)) :cmd []})

(def ^:private not-found-re
  "bd's stderr for an unknown id: `bd show` exits 1 with
   `no issue found matching \"x\"`. The wording lives HERE with the rest of
   bd's output format, never in a render path (Principle I.3) — a reworded
   message then breaks in one namespace."
  #"no issues? found")

(defn list-issues
  "Full issue set for the workspace at `dir` — `bd list --all --json -n 0`.
   The tree requires the full set (FR-024a); filters/sort/page are in-process."
  [client dir]
  (run client dir ["list" "--all" "--json" "-n" "0"]))

(defn show-issue
  "One issue with relations — `bd show --long --include-comments --json -- <id>`.

   `--long` is mandatory: without it bd omits acceptance_criteria, labels,
   parent, started_at, close_reason, closed_at.

   `--include-comments` is mandatory as of **bd 1.2.2**, which made comment
   inlining OPT-IN. Under 1.0.3 `--long` inlined the array; 1.2.2 returns
   `comment_count` and omits `comments` entirely, so the panel rendered an
   issue's conversation as absent rather than as unread. The flag restores the
   identical shape — `parse-comments` is unchanged — and still costs one fork,
   which is why this beats calling `bd comments` separately. It is accepted by
   1.2.2 only, so this is the release that drops 1.0.3.

   An unknown id comes back as `:kind :not-found` (FR-035), classified here
   rather than by the caller."
  [client dir id]
  (if-not (valid-id? id)
    (malformed-id id)
    (let [res (run client dir ["show" "--long" "--include-comments" "--json"
                               "--" (str id)])]
      (cond-> res
        (and (= :exit (:kind res))
             (re-find not-found-re (str (:stderr res))))
        (assoc :kind :not-found)))))

(defn comments
  "Comments for an issue — `bd comments --json -- <id>`. The panel does NOT
   call this: `bd show --long` inlines the same array, so opening a panel costs
   one fork. It stays as the oracle that ^:integration test compares show's
   inline array against — if bd stops inlining, that test fails instead of the
   panel quietly showing no comments."
  [client dir id]
  (if-not (valid-id? id)
    (malformed-id id)
    (run client dir ["comments" "--json" "--" (str id)])))

(defn version
  "`bd --version` output (plain text) — logged at startup so version drift is
   diagnosable (research.md O2). `:dir` is the server's own cwd on purpose:
   `--version` reports the BINARY, and resolves no workspace."
  [client]
  (run client "." ["--version"] :json? false))

(defn version-memo
  "Hang a one-shot `bd --version` read on the client component; the composition
   root calls this once and `version-info` derefs it.

   A `delay`, not a TTL entry beside the per-workspace vocabulary: bd's version
   changes when the BINARY changes, and a binary swapped under a running
   process is not a change Monocle can act on anyway — the whole point of
   surfacing it is to name which bd produced what is on screen, which is a
   per-process constant. An expiring entry would only add a fork per day and a
   staleness question nobody asked."
  [client]
  (assoc client ::version (delay (version client))))

(def ^:private version-num-re
  "The version NUMBER inside bd's `--version` line — `bd version 1.0.3
   (Homebrew)`. The whole line is kept too; this only picks what a nav-sized
   chip can hold."
  #"\d+(?:\.\d+)+[^\s]*")

(defn version-info
  "What a surface shows about bd's version:
     {:version \"1.0.3\" :raw \"bd version 1.0.3 (Homebrew)\"} — the read worked
     {:error \"…\"}                                             — it did not
   An unparseable line falls back to `:version` = the whole line rather than
   nil: an unexpected format is still information, and dropping it would leave
   the chip empty for the one case a reader most wants to see.

   The message is built here rather than by `failure-message`: that function
   exists for bd putting a rejected WRITE on stdout, which `--version` cannot
   do, so its stdout branch would only ever misfire.

   Reads THROUGH when the component carries no memo (a bare client map in a
   test) — the memo is an optimisation, and a nav that threw because the
   composition root was bypassed would take the whole page with it."
  [client]
  (let [res (if-let [d (::version client)] @d (version client))]
    (if (:ok? res)
      (let [line (string/trim (or (first (string/split-lines (str (:out res)))) ""))]
        {:version (or (re-find version-num-re line) line) :raw line})
      {:error (or (not-empty (string/trim (str (:stderr res))))
                  (when (= :timeout (:kind res))
                    (str "timed out after " (:timeout-ms res) "ms"))
                  (name (or (:kind res) :unknown)))})))

;; ---------------------------------------------------------------------------
;; Vocabulary — the closed sets the choosers offer (002 FR-014)
;; ---------------------------------------------------------------------------

(defn- vocab-names
  "Names out of one of bd's vocabulary arrays. The two arrays do NOT agree on
   shape — verified 2026-08-15 against bd 1.0.3: `built_in_statuses`,
   `custom_statuses`, and `core_types` are arrays of OBJECTS carrying `name`,
   while `custom_types` is an array of bare STRINGS. Both are read here so a
   workspace with custom types is not silently offered the core ones only."
  [arr]
  (keep #(if (map? %) (:name %) (not-empty (str %))) arr))

(defn- vocabulary
  "One `bd <cmd> --json` vocabulary read → a vector of accepted values, or nil
   when the call failed. `ks` names the arrays to concatenate, built-ins first
   so the ordinary values sort ahead of a workspace's own additions.

   nil on failure is deliberate and must NOT be cached: a chooser with no
   values is a broken editor, and caching one failed read would keep it broken
   for the whole TTL."
  [client dir cmd ks]
  (let [res (run client dir [cmd "--json"])]
    (when (:ok? res)
      (not-empty (into [] (comp (map #(get (:out res) %)) (mapcat vocab-names)) ks)))))

(def ^:private vocab-specs
  {:statuses ["statuses" [:built_in_statuses :custom_statuses]]
   :types    ["types"    [:core_types :custom_types]]})

(defn vocabulary-cached
  "Accepted values for `kind` (:statuses or :types) in the workspace at `dir`,
   memoized in `store` under a per-workspace key (FR-014a).

   Cached because this is tracker CONFIGURATION, not issue data — it changes
   when someone edits `.beads/config.yaml`, not when someone edits an issue
   (Principle I.2, 002 research D6). Keyed by workspace path because custom
   statuses and types are per-workspace: one workspace's vocabulary must never
   be offered while editing another's.

   A failed read returns nil and is not cached, so the next attempt retries.

   A **missing store** reads through without caching rather than throwing: the
   cache is an optimisation, and a chooser that dies because a memo table was
   not wired takes the whole editor down with it."
  [client store kind dir]
  (let [k        [::vocabulary kind dir]
        [cmd ks] (vocab-specs kind)]
    (if-not store
      (vocabulary client dir cmd ks)
      (or (kvstore/kv-get store k)
          (when-let [v (vocabulary client dir cmd ks)]
            (kvstore/kv-put! store k v))))))

(defn statuses
  "Status values the tracker accepts in the workspace at `dir` (FR-014).
   Includes `closed` — the status EDITOR filters it out (FR-027), because a
   status-editor close records no reason at all; this is the raw vocabulary."
  [client store dir]
  (vocabulary-cached client store :statuses dir))

(defn types
  "Issue types the tracker accepts in the workspace at `dir` (FR-014)."
  [client store dir]
  (vocabulary-cached client store :types dir))

(def priorities
  "P0–P4. **This is a constant on purpose, and not an oversight** (FR-014b):
   bd reports its status and type vocabularies (`bd statuses`, `bd types`) and
   exposes NO equivalent for priority — verified 2026-08-15 against bd 1.0.3.
   `bd update --priority` documents itself as accepting 0–4. Do not \"fix\"
   this into a tracker read; there is nothing to read. If bd ever grows a
   priority vocabulary command, FR-014 absorbs priority and this goes away."
  ["0" "1" "2" "3" "4"])

;; ---------------------------------------------------------------------------
;; Writes (002). Argv is built HERE and nowhere else (Principle I.3).
;; ---------------------------------------------------------------------------

(def write-flags
  "Editable field → the ONE bd flag that writes it. A commit sends only this
   flag (FR-002), so a concurrent change to any other field survives.

   Every value is a SEPARATE argv element. bd (cobra) assigns the next argv
   element to the flag, so a value starting with `--` is consumed as the value
   and cannot smuggle a flag — verified 2026-08-15: `--title '--db=/tmp/evil.db'`
   stores that string verbatim and `--db` is not honoured (research M1).
   Nothing may ever interpolate user text into a single argv string, and
   `babashka.process` runs without a shell so there is no shell to quote for.

   **Argv order matters: flags first, `--` LAST, immediately before the id.**
   `--` ends flag parsing, so everything after it is positional — putting the
   id straight after it (`update -- <id> --title v`) makes `--title` a
   positional too and bd answers `No updates specified` while exiting 0-ish
   and writing nothing. Measured 2026-08-15; the 001 read verbs get this right
   by accident because the id is their only argument.

   Absent by design: `--status closed` is never sent here (it records no close
   reason at all — see `close-issue!`), and there is no `--owner` flag at all,
   which is why owner is read-only."
  {:title       "--title"
   :status      "--status"
   :type        "--type"
   :priority    "--priority"
   :assignee    "--assignee"
   :estimate    "--estimate"
   :description "--description"
   :design      "--design"
   :acceptance  "--acceptance"
   :notes       "--notes"})

(def long-form-fields
  "The fields carrying prose, which are the ones that can hit the tracker's
   column ceiling (research M2)."
  #{:description :design :acceptance :notes})

(def ^:private max-message-chars
  "Cap on a bd failure message. Not a display concern — bd echoes the whole
   rejected value into `Error 1105: string '…' too long`, so an uncapped
   message puts 65 KB of the user's own text back on the page."
  400)

(defn- failure-message
  "The human-readable reason a bd write failed.

   **bd puts a rejected WRITE on stdout, not stderr** — verified 2026-08-15
   against bd 1.0.3: `bd update <id> --title \"\" --json` exits 1, prints
   `{\"error\": \"title cannot be empty\"}` on stdout, and writes NOTHING to
   stderr. Only id resolution uses stderr prose (`no issue found matching …`).
   Reading stdout is therefore load-bearing: without it every rejected write
   would show the user an empty message.

   Truncated, because bd quotes the offending value back in full: an over-long
   long-form field produces `Error 1105: string 'xxx…' too long` carrying all
   65 KB of it, and that message is headed for a page."
  [{:keys [stderr stdout kind timeout-ms]}]
  (-> (or (not-empty (some-> stdout
                             (as-> s (try (:error (json/parse-string s true))
                                          (catch Exception _ nil)))
                             str
                             string/trim))
          (not-empty (some-> stderr string/trim))
          (when (= :timeout kind) (str "bd timed out after " timeout-ms "ms — process killed."))
          (str "bd failed: " (name (or kind :unknown))))
      (as-> m (if (> (count m) max-message-chars)
                (str (subs m 0 max-message-chars) "…")
                m))))

(defn- classify
  "A bd write result → {:outcome …} plus what the surface needs to say.

   Outcomes: `:written` (with the SHORT record's raw output — see
   `issue/parse-write`; FR-003 still requires a fresh `show-issue` before
   rendering), `:invalid` (bd rejected the value), `:not-found` (the id is
   gone), `:failed` (timeout, spawn failure, unparsable output, anything else).

   Classification lives here, with the rest of bd's output format, and never in
   a render path (Principle I.3)."
  [res]
  (cond
    (:ok? res)
    {:outcome :written :out (:out res) :cmd (:cmd res)}

    (and (= :exit (:kind res)) (re-find not-found-re (str (:stderr res))))
    {:outcome :not-found :message (failure-message res) :cmd (:cmd res)}

    ;; bd answered with its own validation verdict — the value is wrong, the
    ;; tracker is fine. Distinguished from :failed so the surface can keep the
    ;; editor open on the user's text rather than reporting an outage.
    (and (= :exit (:kind res)) (some? (:stdout res))
         (re-find #"\"error\"" (str (:stdout res))))
    {:outcome :invalid :message (failure-message res) :cmd (:cmd res)}

    :else
    {:outcome :failed :message (failure-message res) :kind (:kind res) :cmd (:cmd res)}))

(defn- too-long
  "Refuse an over-long value BEFORE forking bd, with our own message — the
   tracker's is a raw `Error 1105: string 'xxx…' too long` quoting the whole
   value back (research M2). nil when the value fits or no ceiling is
   configured; `system/load-config` always supplies one, and without it the
   only loss is the nicer message."
  [{:keys [max-field-bytes]} value]
  (when (and max-field-bytes value)
    (let [n (count (.getBytes (str value) "UTF-8"))]
      (when (> n max-field-bytes)
        {:outcome :invalid
         :message (str "Too long: " n " bytes. The tracker's limit is "
                       max-field-bytes " bytes for this field.")}))))

(defn update-issue!
  "Write ONE field of one issue — `bd update -- <id> <flag> <value> --json`.

   `field` is a key of `write-flags`; anything else is refused rather than
   guessed at, so no route can write a field the data model does not name.
   `value` is passed as a flag VALUE and so is safe verbatim (research M1).
   Long-form values are length-checked first (research M2).

   Returns a `classify` map. Its `:out` is the SHORT record, which cannot
   re-render a panel — FR-003's follow-up `show-issue` is mandatory."
  [client dir id field value]
  (if-let [flag (write-flags field)]
    (if-not (valid-id? id)
      (classify (malformed-id id))
      (or (when (long-form-fields field) (too-long client value))
          (classify (run client dir ["update" flag (str value) "--json" "--" (str id)]))))
    {:outcome :failed :message (str "not an editable field: " (pr-str field))}))

(defn close-issue!
  "Close one issue WITH a reason — `bd close -- <id> --reason <text>`.

   **This is the only close path.** `bd update --status closed` records no
   reason at all, and `bd close` with no reason stores the literal placeholder
   `Closed`, which looks like data while saying nothing (research M4). A blank
   reason is refused here rather than sent.

   `--force` is never passed: a close the tracker refuses (unsatisfied gates,
   pinned) is shown to the user, not overridden (FR-028)."
  [client dir id reason]
  (cond
    (not (valid-id? id))            (classify (malformed-id id))
    (string/blank? reason)  {:outcome :invalid
                             :message "A close reason is required."}
    :else (classify (run client dir ["close" "--reason" (str reason) "--" (str id)]
                         :json? false))))

(defn create-issue!
  "Create an issue in the workspace at `dir` — `bd create --title <text> … --json`.
   Only the fields the form actually carries are sent. `labels` is a collection;
   bd takes them comma-separated, and labels may contain spaces (research M5).

   bd's own defaults apply to anything omitted (`--type task`, `--priority 2`).
   The result is a bare OBJECT, not an array (see `issue/parse-write`)."
  [client dir {:keys [title type priority description assignee labels]}]
  (if (string/blank? title)
    {:outcome :invalid :message "A title is required."}
    (or (too-long client description)
        (classify
         (run client dir
              (cond-> ["create" "--title" (str title)]
                (not (string/blank? type))        (conj "--type" (str type))
                (not (string/blank? priority))    (conj "--priority" (str priority))
                (not (string/blank? description)) (conj "--description" (str description))
                (not (string/blank? assignee))    (conj "--assignee" (str assignee))
                (seq labels) (conj "--labels" (string/join "," labels))
                :always      (conj "--json")))))))

(defn add-comment!
  "Append ONE comment — `bd comments add --json -- <id> <text>`.

   **Comments are append-only**: bd offers `comments add` and nothing else — no
   edit, no delete (verified 2026-08-17 against bd 1.0.3, `bd comments --help`
   lists `add` as its only subcommand). So there is no remove path to build and
   no baseline to compare against; a comment is added or it is not.

   The text is POSITIONAL, not a flag value, which is why `--` is not optional
   here the way it is elsewhere: a comment legitimately starts with `--`, and
   without the terminator cobra would parse it as a flag. Verified 2026-08-17 —
   `add -- <id> \"--title=pwned: leading dashes\"` stores that string verbatim.

   A blank is refused before forking; bd would refuse it too
   (`comment text cannot be empty`), and its own message is the fallback rather
   than the first line of defence. So is an over-long one: comment text is
   prose in the same kind of TEXT column the long-form fields use, so it gets
   the same `too-long` courtesy rather than bd's `Error 1105` with all 65 KB of
   the comment quoted back into the page (research M2).

   Returns a `classify` map whose `:out` is the new comment, NOT an issue —
   the caller re-reads with `show-issue` to render, exactly as FR-003 requires
   for a field write."
  [client dir id text]
  (cond
    (not (valid-id? id))   (classify (malformed-id id))
    (string/blank? text)   {:outcome :invalid :message "A comment cannot be blank."}
    :else (or (too-long client text)
              (classify (run client dir ["comments" "add" "--json" "--"
                                         (str id) (str text)])))))

(defn- label-op!
  [client dir id flag label]
  (cond
    (not (valid-id? id))           (classify (malformed-id id))
    (string/blank? label)  {:outcome :invalid :message "A label cannot be blank."}
    :else (classify (run client dir ["update" flag (str label) "--json" "--" (str id)]))))

(defn add-label!
  "Add ONE label — `bd update -- <id> --add-label <text> --json`. Idempotent:
   adding a label the issue already carries is not an error and leaves it
   carrying the label exactly once (verified 2026-08-15; FR-043)."
  [client dir id label]
  (label-op! client dir id "--add-label" label))

(defn remove-label!
  "Remove ONE label — `bd update -- <id> --remove-label <text> --json`. Other
   labels are untouched (FR-039). Removing the last one leaves the `labels`
   key absent, not an empty array."
  [client dir id label]
  (label-op! client dir id "--remove-label" label))
