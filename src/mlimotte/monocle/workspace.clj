(ns mlimotte.monocle.workspace
  "Workspace registry: canonicalize submitted paths, validate them, and read
   the user-owned registry file (local/monocle.json). A workspace is identified
   by its CANONICAL path — ~ expanded, absolute, symlinks resolved, no trailing
   separator (FR-015a); the stored label is presentation only (FR-015b).

   Reading never creates or repairs the file: a missing file yields the launch
   directory as the sole workspace, and a malformed file is reported, left
   byte-identical on disk, and never written over. `add-workspace!` is the
   write path — the only mutation Monocle performs outside Beads (FR-025)."
  (:require [cheshire.core :as json]
            [clojure.java.io :as io]
            [clojure.string :as string])
  (:import (java.nio.file LinkOption Paths)))

(defn expand-home
  "Replace a leading `~` with the user's home directory — Java does not."
  [s]
  (let [s (str s)]
    (cond
      (= s "~")                       (System/getProperty "user.home")
      (string/starts-with? s "~/")    (str (System/getProperty "user.home") (subs s 1))
      :else                           s)))

(defn canonicalize
  "Canonical form of `input` (FR-015a). Throws java.io.IOException when the
   path does not exist — callers validate existence first for a clear message."
  [input]
  (-> (Paths/get (expand-home input) (make-array String 0))
      (.toRealPath (make-array LinkOption 0))
      str))

(defn beads-workspace?
  "True when `dir` exists and contains a `.beads/` directory. Checked directly,
   never via `bd context` — bd resolves by walking UP, which would let a
   subdirectory of a workspace register as a workspace of its own."
  [dir]
  (.isDirectory (io/file dir ".beads")))

(defn default-label
  "A workspace's display label when none is given: the final path segment."
  [canonical-path]
  (last (string/split canonical-path #"/")))

(defn validate-submission
  "Ordered validation of a submitted workspace path (FR-016), first failure
   wins. `workspaces` is the currently registered list ({:path :label} maps).
   Returns {:ok? true :path canonical :label default} on success, or
   {:ok? false :check kw :message s} naming the failed check — for :duplicate,
   also :existing, the already-registered entry (FR-017 selects it instead of
   erroring)."
  [workspaces input]
  (let [expanded (expand-home (string/trim (str input)))]
    (cond
      (string/blank? expanded)
      {:ok? false :check :blank :message "Path is empty."}

      (not (.exists (io/file expanded)))
      {:ok? false :check :exists :message (str expanded " does not exist.")}

      (not (.isDirectory (io/file expanded)))
      {:ok? false :check :directory :message (str expanded " is a file, not a directory.")}

      :else
      (let [canonical (try (canonicalize expanded) (catch java.io.IOException e e))]
        (cond
          (instance? Exception canonical)
          {:ok? false :check :canonicalize
           :message (str expanded " could not be resolved: " (ex-message canonical))}

          (not (beads-workspace? canonical))
          {:ok? false :check :beads
           :message (str canonical " is not a Beads workspace (no .beads/ directory).")}

          :else
          (if-let [existing (first (filter #(= canonical (:path %)) workspaces))]
            {:ok? false :check :duplicate :existing existing
             :message (str "Already registered as \"" (:label existing) "\".")}
            {:ok? true :path canonical :label (default-label canonical)}))))))

(defn- launch-dir-workspaces
  "The fallback registry: the launch directory as the sole workspace when it is
   one, else nothing."
  [default-workspace]
  (if-let [canonical (try (canonicalize default-workspace) (catch Exception _ nil))]
    (if (beads-workspace? canonical)
      [{:path canonical :label (default-label canonical)}]
      [])
    []))

(defn read-registry
  "Read the workspace list. `registry` is the component config
   {:file path :default-workspace dir}. Returns {:workspaces [...] :error s?}
   with each workspace as {:path :label :reachable?} in file order. Missing
   file → the launch directory as the sole workspace (file NOT created).
   Malformed file → the same fallback plus :error; the file is never touched."
  [{:keys [file default-workspace]}]
  (let [f      (io/file file)
        parsed (when (.exists f)
                 (try (json/parse-string (slurp f) true)
                      (catch Exception e {::malformed (ex-message e)})))
        malformed (::malformed parsed)
        entries   (when (and parsed (not malformed))
                    (:workspaces parsed))
        workspaces (if (seq entries)
                     (mapv (fn [{:keys [path label]}]
                             {:path  path
                              :label (or label (default-label path))})
                           entries)
                     (launch-dir-workspaces default-workspace))]
    (cond-> {:workspaces (mapv #(assoc % :reachable? (beads-workspace? (:path %)))
                               workspaces)}
      malformed (assoc :error (str file " could not be read: " malformed)))))

(defn find-workspace
  "The registered workspace whose canonical :path equals `path`, or nil."
  [{:keys [workspaces]} path]
  (first (filter #(= path (:path %)) workspaces)))

(defn- write-registry!
  "Write `workspaces` ({:path :label} maps, order preserved — it is the
   selector order) to the registry file."
  [file workspaces]
  (io/make-parents file)
  (spit file (json/generate-string {:version 1 :workspaces workspaces}
                                   {:pretty true})))

(defn add-workspace!
  "Validate `input` and persist it to the registry (FR-015) — the ONLY
   mutation Monocle performs outside Beads. Returns the validation failure map
   on rejection (file untouched), or {:ok? true :path :label :added?} —
   :added? false means the canonical path was already registered and the
   EXISTING entry is returned to be selected instead (FR-017). A malformed
   registry file is never overwritten."
  [{:keys [file] :as registry-cfg} input]
  (let [{:keys [workspaces error]} (read-registry registry-cfg)]
    (if error
      {:ok? false :check :config
       :message (str "Not saved — fix or remove the config file first. " error)}
      (let [v (validate-submission workspaces input)]
        (cond
          (:ok? v)
          (do (write-registry! file (conj (mapv #(select-keys % [:path :label]) workspaces)
                                          (select-keys v [:path :label])))
              (assoc v :added? true))

          (= :duplicate (:check v))
          (-> (:existing v)
              (select-keys [:path :label])
              (assoc :ok? true :added? false :message (:message v)))

          :else v)))))

(defn launch-workspace
  "The workspace of the launch directory (FR-011), or nil when that directory
   is not a Beads workspace. `registry` is the component config."
  [{:keys [default-workspace]}]
  (some-> (first (launch-dir-workspaces default-workspace))
          (assoc :reachable? true)))
