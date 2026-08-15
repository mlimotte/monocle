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
              {:ok? false :kind :exit :exit-code exit :stderr err :cmd cmd}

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
  "One issue with relations — `bd show --long --json -- <id>`. `--long` is
   mandatory: without it bd omits acceptance_criteria, labels, parent,
   started_at, close_reason, closed_at. An unknown id comes back as
   `:kind :not-found` (FR-035), classified here rather than by the caller."
  [client dir id]
  (if-not (valid-id? id)
    (malformed-id id)
    (let [res (run client dir ["show" "--long" "--json" "--" (str id)])]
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
   diagnosable (research.md O2)."
  [client]
  (run client "." ["--version"] :json? false))
