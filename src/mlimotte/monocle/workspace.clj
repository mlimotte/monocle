(ns mlimotte.monocle.workspace
  "The user's config file, `local/monocle.json`, and the workspace identity
   rules. The file holds the workspace registry AND user settings Monocle only
   ever reads (`pinnedLabels`, `theme`, `hiddenFields`); this namespace is the
   one place that parses or
   writes it. A workspace is identified by its CANONICAL path — ~ expanded,
   absolute, symlinks resolved, no trailing separator (FR-015a); the stored
   label is presentation only (FR-015b).

   Reading never creates or repairs the file: a missing file yields the launch
   directory as the sole workspace, and a malformed file is reported, left
   byte-identical on disk, and never written over. `add-workspace!` is the
   write path — the only mutation Monocle performs outside Beads (FR-025) —
   and it rewrites ONLY the `workspaces` key: the rest of the document is the
   user's, and losing a setting to an unrelated action is not an acceptable
   cost of adding a workspace."
  (:require [cheshire.core :as json]
            [clojure.java.io :as io]
            [clojure.string :as string])
  (:import (java.nio.file CopyOption Files LinkOption Paths StandardCopyOption)
           (java.nio.file.attribute FileAttribute)))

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

(defn- registry-entry
  "One stored entry as a workspace map. The file is user-owned and hand-edited,
   so its paths are canonicalized exactly like a submitted one (FR-015a) — a
   `~/x` or relative entry must be reachable, match a ?ws param, and collide in
   the duplicate check. A path that cannot be resolved is kept as written and
   reported unreachable; a blank one is dropped (it would resolve to the server's
   own directory)."
  [{:keys [path label]}]
  (when-not (string/blank? (str path))
    (let [p (or (try (canonicalize path) (catch Exception _ nil))
                (expand-home (str path)))]
      {:path       p
       :label      (or label (default-label p))
       :reachable? (beads-workspace? p)})))

(defn read-config
  "Read the user's config file. `registry` is the component config
   {:file path :default-workspace dir}. Returns

     {:workspaces    [{:path :label :reachable?} …]  ; file order
      :pinned-labels <raw `pinnedLabels` value>      ; validated by the caller
      :theme         <raw `theme` value>             ; validated by the caller
      :hidden-fields <raw `hiddenFields` value>      ; validated by the caller
      :document      <the whole parsed map>          ; for the write path
      :error         s?}

   Missing file → the launch directory as the sole workspace (file NOT
   created). Malformed file → the same fallback plus :error; the file is never
   touched. Read on EVERY request, like the workspace list it carries, so an
   edit to the file shows up without a restart.

   Settings are returned RAW: what a pinned label may be — and which colors
   are safe to render — belongs with the code that renders one (`web/labels`,
   `web/theme`, `web/issue-panel`), not with the code that parses JSON."
  [{:keys [file default-workspace]}]
  (let [f      (io/file file)
        parsed (when (.exists f)
                 (try (json/parse-string (slurp f) true)
                      (catch Exception e {::malformed (ex-message e)})))
        malformed (::malformed parsed)
        document  (when (and (map? parsed) (not malformed)) parsed)
        stored    (into [] (keep registry-entry) (:workspaces document))]
    (cond-> {:workspaces (if (seq stored)
                           stored
                           (into [] (keep registry-entry)
                                 (launch-dir-workspaces default-workspace)))
             ;; both spellings: JSON convention says camelCase, and a config
             ;; that silently does nothing because of a hyphen is the exact
             ;; failure this setting must not have
             :pinned-labels (or (:pinnedLabels document) (:pinned-labels document))
             :theme         (:theme document)
             :hidden-fields (or (:hiddenFields document) (:hidden-fields document))
             :document      document}
      malformed (assoc :error (str file " could not be read: " malformed)))))

(defn find-workspace
  "The workspace in `workspaces` whose canonical :path equals `path`, or nil."
  [workspaces path]
  (first (filter #(= path (:path %)) workspaces)))

(defn- write-registry!
  "Replace the `workspaces` key of `document` with `workspaces` ({:path :label}
   maps, order preserved — it is the selector order) and write the whole thing
   back.

   **Everything else in the document survives.** The file is the user's config,
   not Monocle's private store: it also holds settings this code only ever
   reads (`pinnedLabels`). Rebuilding it from `{:version 1 :workspaces …}` — as
   this did until 2026-08-16 — silently erased every one of them the first time
   anyone added a workspace, and the loss looked like the setting never worked.
   `document` is the map `read-config` parsed under the same lock; nil (no file
   yet) starts a fresh minimal one.

   The bytes land in a sibling temp file that is then moved into place: a crash
   mid-write must never leave a truncated file, which `read-config` reports as
   malformed and `add-workspace!` then refuses to write over — a permanently
   stuck config."
  [file document workspaces]
  (io/make-parents file)
  (let [target (.toPath (io/file file))
        dir    (or (.getParent target) (.toPath (io/file ".")))
        tmp    (Files/createTempFile dir ".monocle" ".json" (make-array FileAttribute 0))]
    (spit (.toFile tmp) (json/generate-string
                         (-> (or document {})
                             (assoc :version (:version document 1))
                             (assoc :workspaces workspaces))
                         {:pretty true}))
    (Files/move tmp target
                (into-array CopyOption [StandardCopyOption/REPLACE_EXISTING
                                        StandardCopyOption/ATOMIC_MOVE]))))

(defonce ^:private registry-lock
  ;; The read-modify-write below is not atomic on its own: two concurrent adds
  ;; would both read N entries and both write N+1, losing one. defonce so a
  ;; namespace reload cannot swap the monitor mid-write.
  (Object.))

(defn add-workspace!
  "Validate `input` and persist it to the registry (FR-015) — the ONLY
   mutation Monocle performs outside Beads. Returns the validation failure map
   on rejection (file untouched), or {:ok? true :path :label :added?} —
   :added? false means the canonical path was already registered and the
   EXISTING entry is returned to be selected instead (FR-017). A malformed
   config file is never overwritten, and the settings beside `workspaces` are
   carried through untouched."
  [{:keys [file] :as registry-cfg} input]
  (locking registry-lock
    (let [{:keys [workspaces document error]} (read-config registry-cfg)]
      (if error
        {:ok? false :check :config
         :message (str "Not saved — fix or remove the config file first. " error)}
        (let [v (validate-submission workspaces input)]
          (cond
            (:ok? v)
            ;; the document read INSIDE the lock is the one written back, so a
            ;; concurrent add cannot drop the other one's settings either
            (do (write-registry! file document
                                 (conj (mapv #(select-keys % [:path :label]) workspaces)
                                       (select-keys v [:path :label])))
                (assoc v :added? true))

            (= :duplicate (:check v))
            (-> (:existing v)
                (select-keys [:path :label])
                (assoc :ok? true :added? false :message (:message v)))

            :else v))))))

(defn launch-workspace
  "The workspace of the launch directory (FR-011), or nil when that directory
   is not a Beads workspace. `registry` is the component config."
  [{:keys [default-workspace]}]
  (some-> (first (launch-dir-workspaces default-workspace))
          (assoc :reachable? true)))

(defn selectable
  "Every workspace that may be NAMED — by the ?ws param, the session cookie, or
   a select POST: the registry's, plus the launch workspace when it is not
   registered (FR-011). The selector renders this same list, so everything
   offered can also be chosen; a workspace shown but rejected on resolution
   leaves the nav, the URL, and the grid disagreeing about which workspace is
   in view (docs/decisions.md 2026-08-13)."
  [registry-cfg {:keys [workspaces]}]
  (if-let [launch (launch-workspace registry-cfg)]
    (cond-> workspaces
      (not (find-workspace workspaces (:path launch))) (conj launch))
    workspaces))
