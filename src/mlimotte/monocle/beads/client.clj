(ns mlimotte.monocle.beads.client
  "The `bd` process boundary: invoke bd in a workspace directory via
   babashka.process, bounded by a hard timeout. The workspace is selected
   ENTIRELY by :dir — bd resolves it by walking up from cwd (research.md M1);
   `--db` is deliberately never used.

   `run` never throws. It returns
     {:ok? true  :out <parsed JSON>}
     {:ok? false :kind :timeout|:exit|:parse :exit-code n :stderr s :cmd v}
   so every caller renders an error state instead of relying on middleware
   (FR-005, FR-005c). Contract: specs/001-bd-issue-list/contracts/bd-cli.md."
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

(defn list-issues
  "Full issue set for the workspace at `dir` — `bd list --all --json -n 0`.
   The tree requires the full set (FR-024a); filters/sort/page are in-process."
  [client dir]
  (run client dir ["list" "--all" "--json" "-n" "0"]))

(defn show-issue
  "One issue with relations — `bd show <id> --long --json`. `--long` is
   mandatory: without it bd omits acceptance_criteria, labels, parent,
   started_at, close_reason, closed_at."
  [client dir id]
  (run client dir ["show" (str id) "--long" "--json"]))

(defn comments
  "Comments for an issue — `bd comments <id> --json`. Observed shape is `[]`;
   the populated shape is unverified (research.md O1)."
  [client dir id]
  (run client dir ["comments" (str id) "--json"]))

(defn version
  "`bd --version` output (plain text) — logged at startup so version drift is
   diagnosable (research.md O2)."
  [client]
  (run client "." ["--version"] :json? false))
