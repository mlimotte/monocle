(ns mlimotte.monocle.web.test-support
  "Fixtures shared by the handler-level web tests: a bd that cannot be spawned
   (so a test proves WHICH client config reached the process boundary without
   any tracker existing), a throwaway Beads workspace, and the component maps
   the route-table closure hands a handler.

   One copy, because a second `missing-bd` is a second thing to keep in step —
   and the graph page's tests assert the same workspace states the list page's
   do, which is the point (ui-conventions §3: one condition, one diagnosis)."
  (:require [cheshire.core :as json]
            [clojure.java.io :as io]
            [hiccup2.core :as h]
            [mlimotte.monocle.workspace :as workspace])
  (:import (java.nio.file Files)
           (java.nio.file.attribute FileAttribute)))


(def missing-bd
  "A bd that cannot be spawned. The FR-005 error state quotes the command line,
   so the rendered HTML names the binary that was actually reached for."
  "/nonexistent/monocle-test-bd")

(def no-launch-dir
  "A :default-workspace that is not a Beads workspace, so nothing resolves by
   accident to the directory the tests happen to run in."
  {:file "/nonexistent/monocle-test-registry.json"
   :default-workspace "/nonexistent/monocle-test-launch"})

(defn temp-workspace!
  "A fresh temp directory containing .beads/ — a valid Beads workspace."
  []
  (let [dir (str (Files/createTempDirectory "monocle-views-test" (make-array FileAttribute 0)))]
    (.mkdirs (io/file dir ".beads"))
    (workspace/canonicalize dir)))

(defn ctx
  "The component map a handler gets from the route-table closure — the same key
   shape integrant builds for :http/server."
  []
  {:beads/client       {:bd-bin missing-bd :timeout-ms 1000}
   :workspace/registry no-launch-dir
   :page-size          40})

(defn ctx-with-registry
  "`ctx`, but with a real one-entry registry file naming `dir`, so a ?ws= param
   resolves and the nav renders its workspace-pinned links."
  [dir]
  (let [f (str (Files/createTempDirectory "monocle-cfg" (make-array FileAttribute 0))
               "/monocle.json")]
    (spit f (json/generate-string {:version 1 :workspaces [{:path dir :label "t"}]}))
    {:beads/client       {:bd-bin missing-bd :timeout-ms 1000}
     :workspace/registry {:file f :default-workspace "/nonexistent/x"}
     :page-size          40}))

(defn render [hiccup] (str (h/html hiccup)))

;; ---------------------------------------------------------------------------
;; The seed-order invariant (monocle-102)
;; ---------------------------------------------------------------------------

(defn- match-positions
  "[{:start int :value str}] for every match of `re`'s first group in `s`."
  [re s]
  (let [m (re-matcher re s)]
    (loop [acc []]
      (if (.find m)
        (recur (conj acc {:start (.start m) :value (.group m 1)}))
        acc))))

(def ^:private seed-attr-re #"data-signals(?:__[a-z]+)?=\"([^\"]*)\"")

(def ^:private eager-attr-re
  ;; every Datastar attribute evaluated while the document is processed.
  ;; data-on:* / data-on-* are the exception: they run when the event fires,
  ;; by which time every seed on the page has been applied.
  #"data-(?!on[:-]|signals)[a-z]+(?::[a-zA-Z0-9:_-]+)?(?:__[a-z.]+)?=\"([^\"]*)\"")

(defn seed-order-violations
  "Every signal the page SEEDS that an eagerly evaluated attribute reads
   EARLIER in the document — the defect behind monocle-102.

   Datastar creates a signal on first read, empty. A `data-signals__ifmissing`
   below its reader therefore finds the key already present and seeds nothing,
   silently, for the life of the page. The rule is checkable on rendered HTML
   and needs no list of signals to stay in step with: wherever a signal is
   seeded at all, the seed must come first. Note hiccup sorts attributes
   alphabetically, so `data-attr:` on the same element sorts ABOVE
   `data-signals` — co-location is not enough."
  [html]
  (let [seeded (reduce (fn [acc {:keys [start value]}]
                         (reduce (fn [acc [_ sig]]
                                   (update acc sig (fnil min Long/MAX_VALUE) start))
                                 acc
                                 (re-seq #"&quot;([a-zA-Z_]\w*)&quot;:" value)))
                       {}
                       (match-positions seed-attr-re html))]
    (distinct
     (for [{:keys [start value]} (match-positions eager-attr-re html)
           [_ sig] (re-seq #"\$([a-zA-Z_]\w*)" value)
           :let [at (get seeded sig)]
           :when (and at (< start at))]
       {:signal sig :read-at start :seeded-at at}))))
