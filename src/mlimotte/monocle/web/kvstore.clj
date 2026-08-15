(ns mlimotte.monocle.web.kvstore
  "Ephemeral key/value store with per-entry TTL. ONE protocol, swappable
   backing: an in-process atom today; Redis/Memcache later implement the same
   protocol without touching callers. Values are opaque (any Clojure value).

   Two jobs, both memo-like, neither of them issue data:

   1. Server-owned transient UI state (per-tab selection, wizard step,
      expand/collapse) — application state is NOT a Datastar signal (see
      docs/ui-conventions.md §State ownership).
   2. The tracker's status/type VOCABULARY, keyed per workspace path
      (`beads.client/statuses`, `types`). That is tracker *configuration*,
      which Principle I.2 exempts in the same breath as the workspace
      registry — it changes when someone edits a config file, not when someone
      edits an issue. It lives here rather than in a component of its own
      because a memo table for two cheap reads does not need its own
      lifecycle (002 research D6).

   **Issue data never belongs here.** Anything derived from the issues
   themselves — the assignee and label suggestion lists — goes stale the moment
   anyone assigns or labels anything and is explicitly NOT cached (FR-016b).")

(defprotocol KVStore
  "A key/value store whose entries expire after a TTL. Implementations MUST make
   kv-update! atomic w.r.t. concurrent callers on the same key."
  (kv-get [store k]
    "Current value for k, or nil (also nil once the entry has expired).")
  (kv-put! [store k v]
    "Store v under k, (re)setting its TTL. Returns v.")
  (kv-update! [store k f]
    "Atomically set k to (f current-or-nil), (re)setting its TTL. Returns the
     new value. f MUST be pure (it may be retried).")
  (kv-del! [store k]
    "Remove k. Returns nil."))

(def default-ttl-ms
  "24 hours — long enough that a user's view state survives a coffee break,
   short enough that orphaned tabs (closed/reloaded) are reaped."
  (* 24 60 60 1000))

(defn- fresh? [now-ms exp] (and exp (< now-ms exp)))

(defn- sweep
  "Drop expired entries — bounds memory so keys from closed/reloaded tabs don't
   accumulate (entry count is tiny: a handful of live tabs)."
  [m now-ms]
  (persistent!
   (reduce-kv (fn [acc k {:keys [exp]}] (if (fresh? now-ms exp) acc (dissoc! acc k)))
              (transient m) m)))

(deftype AtomStore [state ttl-ms now-fn]
  KVStore
  (kv-get [_ k]
    (let [{:keys [v exp]} (get @state k)]
      (when (fresh? (now-fn) exp) v)))
  (kv-put! [_ k v]
    (let [now (now-fn)]
      (swap! state (fn [m] (assoc (sweep m now) k {:v v :exp (+ now ttl-ms)})))
      v))
  (kv-update! [_ k f]
    (let [now (now-fn)]
      (-> (swap! state
                 (fn [m]
                   (let [{:keys [v exp]} (get m k)]
                     (assoc (sweep m now) k {:v   (f (when (fresh? now exp) v))
                                             :exp (+ now ttl-ms)}))))
          (get k) :v)))
  (kv-del! [_ k] (swap! state dissoc k) nil))

(defn atom-store
  "In-process KVStore backed by an atom. opts:
     :ttl-ms  entry lifetime (default 24h)
     :now-fn  0-arg clock in epoch-ms (default System/currentTimeMillis; inject
              for deterministic TTL tests)."
  ([] (atom-store {}))
  ([{:keys [ttl-ms now-fn]}]
   (->AtomStore (atom {}) (or ttl-ms default-ttl-ms) (or now-fn #(System/currentTimeMillis)))))
