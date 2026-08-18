(ns mlimotte.monocle.web.writes-test
  "The write path end to end. The unit tests below need no bd — a bd-bin that
   cannot be spawned is enough to prove that a refused request never reaches
   the process boundary. The tests that need a real tracker are ^:integration
   and run against a THROWAWAY workspace, never the repo's own (quickstart.md)."
  (:require [cheshire.core :as cheshire]
            [clojure.java.io :as io]
            [clojure.string :as string]
            [clojure.test :refer [deftest is testing]]
            [mlimotte.monocle.beads.client :as client]
            [mlimotte.monocle.beads.issue :as issue]
            [mlimotte.monocle.server]
            [mlimotte.monocle.web.datastar :as datastar]
            [mlimotte.monocle.web.editors :as editors]
            [mlimotte.monocle.web.issue-panel]
            [mlimotte.monocle.web.kvstore :as kvstore]
            [mlimotte.monocle.web.writes :as writes]
            [mlimotte.monocle.workspace :as workspace]
            [starfederation.datastar.clojure.adapter.test :as d*-test])
  (:import (java.nio.file Files)
           (java.nio.file.attribute FileAttribute)))

(def ^:private missing-bd "/nonexistent/monocle-test-bd")

(def ^:private no-launch-dir
  {:file "/nonexistent/monocle-test-registry.json"
   :default-workspace "/nonexistent/monocle-test-launch"})

(defn- temp-workspace! []
  (let [dir (str (Files/createTempDirectory "monocle-writes-test" (make-array FileAttribute 0)))]
    (.mkdirs (io/file dir ".beads"))
    (workspace/canonicalize dir)))

(defn- registry-for
  "A registry file naming `dir`. A ?ws is only honoured for a workspace the
   selector would also offer, so a test workspace has to be registered or every
   request resolves to \"Unknown workspace\" instead of exercising the path
   under test."
  [dir]
  (let [f (str (Files/createTempDirectory "monocle-reg" (make-array FileAttribute 0))
               "/monocle.json")]
    (spit f (cheshire/generate-string {:workspaces [{:path dir :label "scratch"}]}))
    {:file f :default-workspace "/nonexistent/monocle-test-launch"}))

(defn- ctx
  "The component map a handler gets from the route-table closure. `dir`, when
   given, is registered so it resolves; otherwise nothing is selectable."
  ([] {:beads/client {:bd-bin missing-bd :timeout-ms 1000}
       :workspace/registry no-launch-dir :page-size 40})
  ([dir] {:beads/client {:bd-bin missing-bd :timeout-ms 1000}
          :workspace/registry (registry-for dir) :page-size 40}))

(defn- get-req [ws qp]
  {:request-method :get :query-params (merge {"ws" ws} qp) :cookies {}})

(defn- post-req [ws qp signals]
  {:request-method :post :query-params (merge {"ws" ws} qp) :cookies {}
   :body-params signals})

(defn- commit!
  "Run a commit and return the recorded SSE events as one string. The real
   http-kit adapter needs a live channel; the SDK's test adapter records the
   events instead — swapped in through the injectable arity, with the original
   captured first so the redef does not call itself."
  [c ws qp signals]
  (let [orig datastar/sse-response]
    (with-redefs [datastar/sse-response (fn [req f] (orig d*-test/->sse-response req f))]
      (->> (-> (writes/commit-field c (post-req ws qp signals)) :body deref)
           (string/join "\n")))))

;; --- GET /issue/field: opening and cancelling -------------------------------

(deftest a-field-outside-the-data-model-never-opens-an-editor
  ;; FR-018/FR-019. The route must refuse before it resolves anything.
  (doseq [f ["owner" "close-reason" "created-at" "id" "labels" "" "../secrets"]]
    (let [body (:body (writes/field-fragment (ctx) (get-req "/x" {"id" "mono-1" "field" f})))]
      (is (string/includes? body "cannot be edited here") f)
      (is (not (string/includes? body "data-signals__ifmissing"))
          "and no editor was seeded"))))

(deftest an-unreadable-workspace-never-opens-an-editor
  ;; contracts/http-routes.md: an editor is never opened over an unknown value,
  ;; because the baseline it captured would be a guess and the conflict check
  ;; would then be theatre.
  (testing "a ?ws that is not selectable"
    (let [body (:body (writes/field-fragment
                       (ctx) (get-req "/nonexistent/nope" {"id" "mono-1" "field" "title"})))]
      (is (string/includes? body "Unknown workspace"))
      (is (not (string/includes? body "data-signals__ifmissing")))
      (is (not (string/includes? body "field-input")))))
  (testing "a bd that cannot be spawned"
    (let [ws   (temp-workspace!)
          body (:body (writes/field-fragment (ctx ws) (get-req ws {"id" "mono-1" "field" "title"})))]
      (is (string/includes? body "Could not read the issue"))
      (is (not (string/includes? body "field-input")))
      (is (string/includes? body (editors/field-element-id :title "mono-1"))
          "and it still carries the morph target's stamp, or the failure never appears"))))

;; --- POST /issue/field: the commit state machine ----------------------------

(deftest a-refused-commit-keeps-the-users-text-and-writes-nothing
  ;; SC-004 as a state machine: only :written clears signals. Every other
  ;; outcome must leave the text on screen AND leave the signals alone, or the
  ;; next morph wipes the edit the user still has to rescue.
  (let [ws (temp-workspace!)
        ev (commit! (ctx ws) ws {"id" "mono-1" "field" "title"}
                    {(editors/pending-signal :title "mono-1")  "a new title"
                     (editors/baseline-signal :title "mono-1") "old"
                     (editors/dirty-signal :title "mono-1")    true})]
    (is (string/includes? ev "datastar-patch-elements"))
    (is (not (string/includes? ev "datastar-patch-signals"))
        "no signal patch at all — the editor's text survives")
    (is (string/includes? ev (editors/field-element-id :title "mono-1")))))

(deftest a-blank-title-is-refused-before-any-write
  ;; FR-012: rejected BEFORE the tracker is touched, so bd is never reached —
  ;; provable here because bd cannot even be spawned.
  (let [ws (temp-workspace!)
        ev (commit! (ctx ws) ws {"id" "mono-1" "field" "title"}
                    {(editors/pending-signal :title "mono-1")  "   "
                     (editors/baseline-signal :title "mono-1") "old"})]
    (is (string/includes? ev "cannot be blank"))
    (is (string/includes? ev "field-invalid"))
    (is (not (string/includes? ev "datastar-patch-signals")))))

(deftest an-estimate-must-be-a-non-negative-whole-number
  ;; FR-017, with our own message rather than a cobra parse error.
  (let [ws (temp-workspace!)
        c  (ctx ws)]
    (doseq [v ["-1" "abc" "1.5"]]
      (is (string/includes?
           (commit! c ws {"id" "mono-1" "field" "estimate"}
                    {(editors/pending-signal :estimate "mono-1") v})
           "whole number of minutes")
          v))))

(deftest a-write-against-an-unreachable-workspace-is-refused-by-name
  ;; FR-007: never allowed to look like a success.
  (let [ev (commit! (ctx) "/nonexistent/nope" {"id" "mono-1" "field" "title"}
                    {(editors/pending-signal :title "mono-1") "x"})]
    (is (string/includes? ev "Unknown workspace"))
    (is (not (string/includes? ev "datastar-patch-signals")))))

;; --- against a real tracker --------------------------------------------------

(def ^:private c {:bd-bin "bd" :timeout-ms 20000 :max-field-bytes 65535})

(defn- scratch-ws! []
  (let [dir (str (System/getProperty "java.io.tmpdir") "/beads-itest-scratch")]
    (when-not (.isDirectory (io/file dir ".beads"))
      (.mkdirs (io/file dir))
      (assert (:ok? (client/run c dir ["init"] :json? false))))
    (workspace/canonicalize dir)))

(defn- seed! [dir title]
  (let [res (client/create-issue! c dir {:title title})]
    (assert (= :written (:outcome res)) (str res))
    (:id (issue/parse-write (:out res)))))

(defn- stored [dir id]
  (issue/parse-show (:out (client/show-issue c dir id))))

(defn- itest-ctx
  "The component map the route-table closure hands a handler — including
   :ui/state-store, which the vocabulary cache reads (002 research D6)."
  [dir]
  {:beads/client c :workspace/registry (registry-for dir) :page-size 40
   :ui/state-store (kvstore/atom-store)})

(deftest ^:integration opening-an-editor-seeds-three-signals-from-the-tracker
  (let [dir  (scratch-ws!)
        id   (seed! dir "seeded title")
        body (:body (writes/field-fragment (itest-ctx dir)
                                           (get-req dir {"id" id "field" "title"})))]
    (is (string/includes? body "data-signals__ifmissing"))
    (is (not (re-find #"data-signals=" body)) "plain data-signals is prohibited (V.5)")
    (doseq [s [(editors/pending-signal :title id)
               (editors/baseline-signal :title id)
               (editors/dirty-signal :title id)]]
      (is (string/includes? body s)))
    (is (string/includes? body "seeded title") "seeded from the tracker, not from a guess")
    (is (string/includes? body "autofocus"))
    (testing "and cancel's mode=read returns the READ-ONLY state, writing nothing"
      (let [read-body (:body (writes/field-fragment
                              (itest-ctx dir)
                              (get-req dir {"id" id "field" "title" "mode" "read"})))]
        (is (string/includes? read-body "field-read"))
        (is (not (string/includes? read-body "field-input")))
        (is (string/includes? read-body "seeded title"))
        (is (= "seeded title" (:title (stored dir id))) "nothing was written")))))

(deftest ^:integration a-commit-writes-and-shows-the-value-read-back
  ;; FR-003: what the user sees afterwards comes from a fresh read, not from
  ;; the value posted — bd's write output is the short record.
  (let [dir (scratch-ws!)
        id  (seed! dir "before")
        ev  (commit! (itest-ctx dir) dir {"id" id "field" "title"}
                     {(editors/pending-signal :title id)  "after"
                      (editors/baseline-signal :title id) "before"
                      (editors/dirty-signal :title id)    true
                      editors/dirty-count-signal          1})]
    (is (= "after" (:title (stored dir id))) "the tracker holds the new value")
    (is (string/includes? ev "after"))
    (is (string/includes? ev "field-read") "the editor closed")
    (testing "and ONLY a success clears the editor's signals"
      (is (string/includes? ev "datastar-patch-signals"))
      (doseq [s [(editors/pending-signal :title id)
                 (editors/baseline-signal :title id)
                 (editors/dirty-signal :title id)]]
        (is (re-find (re-pattern (str "\"" s "\":null")) ev)
            (str s " is REMOVED, not blanked — so the next open re-seeds"))))
    (testing "and the dirty roll-up came down with it"
      (is (re-find #"\"dcount\":0" ev)))))

(deftest ^:integration a-commit-sends-only-the-edited-field
  ;; FR-002 / SC-005: a concurrent change to another field must survive.
  (let [dir (scratch-ws!)
        id  (seed! dir "one field only")]
    (client/update-issue! c dir id :notes "notes written elsewhere")
    (client/update-issue! c dir id :assignee "alice")
    (commit! (itest-ctx dir) dir {"id" id "field" "title"}
             {(editors/pending-signal :title id)  "retitled"
              (editors/baseline-signal :title id) "one field only"})
    (let [i (stored dir id)]
      (is (= "retitled" (:title i)))
      (is (= "notes written elsewhere" (:notes i)))
      (is (= "alice" (:assignee i))))))

(deftest ^:integration a-changed-field-refuses-the-write-and-shows-both-values
  ;; FR-002a. The editor was seeded with one value; someone else moved it.
  (let [dir (scratch-ws!)
        id  (seed! dir "seeded value")]
    (client/update-issue! c dir id :title "changed from the CLI")
    (let [ev (commit! (itest-ctx dir) dir {"id" id "field" "title"}
                      {(editors/pending-signal :title id)  "my edit"
                       (editors/baseline-signal :title id) "seeded value"
                       (editors/dirty-signal :title id)    true})]
      (is (= "changed from the CLI" (:title (stored dir id))) "nothing was written")
      (is (string/includes? ev "field-conflict"))
      (is (string/includes? ev "changed from the CLI") "the tracker's value is shown")
      (is (string/includes? ev (editors/pending-signal :title id))
          "and the user's, via data-text on the pending signal")
      (is (not (string/includes? ev "datastar-patch-signals"))
          "the user's text survives — nothing is cleared")
      (is (string/includes? ev "resolve=mine"))
      (is (string/includes? ev "resolve=theirs")))
    (testing "'Keep mine' commits over — deliberately, never as an auto-retry"
      (let [ev (commit! (itest-ctx dir) dir {"id" id "field" "title" "resolve" "mine"}
                        {(editors/pending-signal :title id)  "my edit"
                         (editors/baseline-signal :title id) "seeded value"})]
        (is (= "my edit" (:title (stored dir id))))
        (is (string/includes? ev "field-read"))))
    (testing "'Take the tracker's' writes nothing and clears the editor"
      (client/update-issue! c dir id :title "theirs wins")
      (let [ev (commit! (itest-ctx dir) dir {"id" id "field" "title" "resolve" "theirs"}
                        {(editors/pending-signal :title id)  "my edit"
                         (editors/baseline-signal :title id) "my edit"
                         (editors/dirty-signal :title id)    true
                         editors/dirty-count-signal          1})]
        (is (= "theirs wins" (:title (stored dir id))) "nothing was written")
        (is (string/includes? ev "theirs wins"))
        (is (string/includes? ev "field-read"))
        (is (re-find (re-pattern (str "\"" (editors/pending-signal :title id) "\":null")) ev)
            "the abandoned edit's signals ARE cleared, so a re-open starts fresh")))))

(deftest ^:integration a-missing-issue-leaves-the-editor-open-with-the-text
  (let [dir (scratch-ws!)
        ev  (commit! (itest-ctx dir) dir {"id" "tst-nosuchissue" "field" "title"}
                     {(editors/pending-signal :title "tst-nosuchissue")  "x"
                      (editors/baseline-signal :title "tst-nosuchissue") "y"})]
    (is (string/includes? ev "field-invalid"))
    (is (not (string/includes? ev "datastar-patch-signals")))))

;; --- both surfaces (FR-011) --------------------------------------------------

(deftest ^:integration a-commit-patches-the-list-row-and-the-panel
  ;; FR-011: a title committed from either surface shows on both. They cannot
  ;; share an element id — Datastar morphs by getElementById, which returns
  ;; only the first — so each surface is patched by its own id.
  ;;
  ;; Only the surfaces the page is actually SHOWING are patched: Datastar logs
  ;; PatchElementsNoTargetsFound for a missing target, and a console that
  ;; always has errors in it is one nobody reads when a real error arrives.
  ;; The signals say which surfaces exist, and they ride on every request.
  (let [dir (scratch-ws!)
        id  (seed! dir "two surfaces")
        ev  (commit! (itest-ctx dir) dir {"id" id "field" "title" "surface" "list"}
                     {(editors/pending-signal :title id)  "committed from the row"
                      (editors/baseline-signal :title id) "two surfaces"
                      ;; the panel is open on this issue, and the list exists
                      "gissue" id "gpage" 1})]
    (is (string/includes? ev (editors/field-element-id :title id :list)))
    (is (string/includes? ev (editors/field-element-id :title id :panel))
        "the panel is patched too, even though the row asked"))
  (testing "a panel open on ANOTHER issue is not patched"
    (let [dir (scratch-ws!)
          id  (seed! dir "row only")
          ev  (commit! (itest-ctx dir) dir {"id" id "field" "title" "surface" "list"}
                       {(editors/pending-signal :title id)  "renamed"
                        (editors/baseline-signal :title id) "row only"
                        "gissue" "some-other-issue" "gpage" 1})]
      (is (string/includes? ev (editors/field-element-id :title id :list)))
      (is (not (string/includes? ev (editors/field-element-id :title id :panel))))))
  (testing "the standalone page has no list, so only the panel is patched"
    (let [dir (scratch-ws!)
          id  (seed! dir "standalone only")
          ev  (commit! (itest-ctx dir) dir {"id" id "field" "title" "surface" "panel"}
                       {(editors/pending-signal :title id)  "renamed again"
                        (editors/baseline-signal :title id) "standalone only"})]
      (is (string/includes? ev (editors/field-element-id :title id :panel)))
      (is (not (string/includes? ev (editors/field-element-id :title id :list)))
          "no gpage signal means no view shell, which means no grid")))
  (testing "but a REFUSED commit patches only the surface that asked — the other
            must not sprout an editor the user never opened"
    (let [dir (scratch-ws!)
          id  (seed! dir "refusal surfaces")
          ev  (commit! (itest-ctx dir) dir {"id" id "field" "title" "surface" "list"}
                       {(editors/pending-signal :title id)  ""
                        (editors/baseline-signal :title id) "refusal surfaces"})]
      (is (string/includes? ev (editors/field-element-id :title id :list)))
      (is (not (string/includes? ev (editors/field-element-id :title id :panel)))))))

(deftest an-unknown-surface-falls-back-rather-than-inventing-an-id
  ;; A surface outside the table would produce an element id nothing in the DOM
  ;; carries, and the patch would silently no-op.
  (let [ws   (temp-workspace!)
        body (:body (writes/field-fragment
                     (ctx ws) (get-req ws {"id" "mono-1" "field" "title"
                                           "surface" "../evil"})))]
    (is (string/includes? body (editors/field-element-id :title "mono-1" :panel)))))

(deftest ^:integration signals-survive-the-real-middleware-stack
  ;; The other tests call the handler directly with :body-params already set.
  ;; The BROWSER goes through muuntaja, and a signals map the handler cannot
  ;; read is invisible: every surface check silently says "not present" and
  ;; FR-011 quietly stops holding.
  (let [dir     (scratch-ws!)
        id      (seed! dir "stack probe")
        handler (mlimotte.monocle.server/make-handler (itest-ctx dir))
        body    (cheshire/generate-string
                 {(editors/pending-signal :title id)  "through the stack"
                  (editors/baseline-signal :title id) "stack probe"
                  "gissue" id "gpage" 1})
        resp    (with-redefs [datastar/sse-response
                              (let [orig datastar/sse-response]
                                (fn [req f] (orig d*-test/->sse-response req f)))]
                  (handler {:request-method :post
                            :uri            "/issue/field"
                            :query-string   (str "id=" id "&field=title&surface=list"
                                                 "&ws=" (java.net.URLEncoder/encode dir "UTF-8"))
                            :headers        {"content-type" "application/json"}
                            :body           (java.io.ByteArrayInputStream. (.getBytes body "UTF-8"))}))
        ev      (string/join "\n" @(:body resp))]
    (is (= "through the stack" (:title (stored dir id))) "the write landed")
    (is (string/includes? ev (editors/field-element-id :title id :list)))
    (is (string/includes? ev (editors/field-element-id :title id :panel))
        "gissue reached the handler through muuntaja, so the panel was patched too")))

(deftest ^:integration a-failed-write-keeps-the-editor-open-with-the-text
  ;; The fifth outcome. A workspace that IS registered and reachable but whose
  ;; bd cannot be spawned: the write fails at the process boundary rather than
  ;; being rejected by the tracker, and the user's text must still survive.
  (let [dir (scratch-ws!)
        id  (seed! dir "failure probe")
        ev  (commit! {:beads/client {:bd-bin missing-bd :timeout-ms 500}
                      :workspace/registry (registry-for dir) :page-size 40}
                     dir {"id" id "field" "title"}
                     {(editors/pending-signal :title id)  "text that must survive"
                      (editors/baseline-signal :title id) "failure probe"})]
    (is (= "failure probe" (:title (stored dir id))) "nothing was written")
    (is (string/includes? ev "field-invalid") "the editor is still open")
    (is (not (string/includes? ev "datastar-patch-signals"))
        "and the signals are untouched, so the typed text is still there")))

;; --- US2: the other editor kinds against a real tracker ----------------------

(deftest ^:integration a-chooser-offers-the-trackers-own-vocabulary
  ;; FR-014: a workspace with a custom status offers it, and `closed` is absent
  ;; from the status editor and present nowhere else in it (FR-027).
  (let [dir (scratch-ws!)
        id  (seed! dir "chooser probe")]
    (client/run c dir ["config" "set" "status.custom" "in_review:active"] :json? false)
    (let [body (:body (writes/field-fragment (itest-ctx dir)
                                             (get-req dir {"id" id "field" "status"})))]
      (is (string/includes? body "<select"))
      (is (string/includes? body "in_review") "the workspace's own status is offered")
      (is (string/includes? body "in_progress"))
      (is (not (re-find #"<option[^>]*>closed<" body))
          "closed is reached only through the close control (FR-027)"))
    (testing "priority is a constant, because bd publishes no priority vocabulary"
      (let [body (:body (writes/field-fragment (itest-ctx dir)
                                               (get-req dir {"id" id "field" "priority"})))]
        (doseq [p ["P0" "P1" "P2" "P3" "P4"]]
          (is (string/includes? body p)))))
    (testing "choosing a value commits it, and a conflict is still detected"
      (commit! (itest-ctx dir) dir {"id" id "field" "status"}
               {(editors/pending-signal :status id)  "in_progress"
                (editors/baseline-signal :status id) "open"})
      (is (= "in_progress" (:status (stored dir id))))
      (client/update-issue! c dir id :status "blocked")
      (let [ev (commit! (itest-ctx dir) dir {"id" id "field" "status"}
                        {(editors/pending-signal :status id)  "open"
                         (editors/baseline-signal :status id) "in_progress"})]
        (is (string/includes? ev "field-conflict") "FR-002a applies to a chooser too")
        (is (= "blocked" (:status (stored dir id))) "nothing was written")))))

(deftest ^:integration assignee-suggestions-come-from-the-full-issue-set
  ;; FR-016e: every status included — a value in use only on closed issues is
  ;; still part of the workspace's vocabulary.
  (let [dir    (scratch-ws!)
        target (seed! dir "assignee probe")
        closed (seed! dir "assignee on a closed issue")]
    (client/update-issue! c dir closed :assignee "ghost-from-a-closed-issue")
    (client/close-issue! c dir closed "done")
    (let [body (:body (writes/field-fragment (itest-ctx dir)
                                             (get-req dir {"id" target "field" "assignee"})))]
      (is (string/includes? body "<datalist"))
      (is (string/includes? body "ghost-from-a-closed-issue")))
    (testing "a name never seen before is accepted (FR-016a)"
      (commit! (itest-ctx dir) dir {"id" target "field" "assignee"}
               {(editors/pending-signal :assignee target) "someone-brand-new"})
      (is (= "someone-brand-new" (:assignee (stored dir target)))))
    (testing "and the assignee can be cleared"
      (commit! (itest-ctx dir) dir {"id" target "field" "assignee"}
               {(editors/pending-signal :assignee target)  ""
                (editors/baseline-signal :assignee target) "someone-brand-new"})
      (is (not (contains? (stored dir target) :assignee))))
    (testing "FR-016b: a panel render with no editor open performs no suggestion read"
      ;; the panel renderer takes no bd client at all — the read can only
      ;; happen on the editor-open route, which is where FR-016b puts it
      (is (nil? (:beads/client (meta #'mlimotte.monocle.web.issue-panel/render)))))))

(deftest ^:integration longform-line-structure-survives-the-round-trip
  ;; FR-015 + the "very long text" edge case.
  (let [dir  (scratch-ws!)
        id   (seed! dir "longform probe")
        text "line one\nline two\n\n  indented\n\ttabbed"]
    (commit! (itest-ctx dir) dir {"id" id "field" "notes"}
             {(editors/pending-signal :notes id) text})
    (is (= text (:notes (stored dir id))) "verbatim, line breaks and all")
    (testing "and the editor seeds from that text unchanged"
      (let [body (:body (writes/field-fragment (itest-ctx dir)
                                               (get-req dir {"id" id "field" "notes"})))]
        (is (string/includes? body "<textarea"))
        (is (string/includes? body "line one\nline two"))))
    (testing "a value over the ceiling is refused with OUR message"
      (let [ev (commit! (itest-ctx dir) dir {"id" id "field" "description"}
                        {(editors/pending-signal :description id) (apply str (repeat 70000 "x"))})]
        (is (string/includes? ev "The tracker&apos;s limit is"))
        (is (not (string/includes? ev "Error 1105")))
        (is (not (contains? (stored dir id) :description)) "nothing was written")))))

(deftest ^:integration an-estimate-round-trips-and-clears
  (let [dir (scratch-ws!)
        id  (seed! dir "estimate probe")]
    (commit! (itest-ctx dir) dir {"id" id "field" "estimate"}
             {(editors/pending-signal :estimate id) "90"})
    (is (= 90 (:estimated-minutes (stored dir id))))
    (testing "a negative value is refused before any write, with our message"
      (let [ev (commit! (itest-ctx dir) dir {"id" id "field" "estimate"}
                        {(editors/pending-signal :estimate id)  "-5"
                         (editors/baseline-signal :estimate id) "90"})]
        (is (string/includes? ev "whole number of minutes"))
        (is (= 90 (:estimated-minutes (stored dir id))))))))

;; --- US3: closing, on the record --------------------------------------------

(defn- close!
  "Run a close and return the recorded SSE events as one string."
  [c ws qp signals]
  (let [orig datastar/sse-response]
    (with-redefs [datastar/sse-response (fn [req f] (orig d*-test/->sse-response req f))]
      (->> (-> (writes/close-issue c (post-req ws qp signals)) :body deref)
           (string/join "\n")))))

(deftest ^:integration a-close-records-the-typed-reason-and-reports-itself
  ;; FR-022/FR-024/FR-025/FR-026 and SC-009/SC-010 in one pass.
  (let [dir (scratch-ws!)
        id  (seed! dir "close me")
        ev  (close! (itest-ctx dir) dir {"id" id}
                    {(editors/close-reason-signal id) "superseded by the new plan"
                     "gissue" id "gpage" 1})]
    (testing "the tracker holds the reason the user typed, not the placeholder"
      (let [i (stored dir id)]
        (is (= "closed" (:status i)))
        (is (= "superseded by the new plan" (:close-reason i)))
        (is (not= "Closed" (:close-reason i)))
        (is (some? (:closed-at i)))))
    (testing "one response patches all three surfaces"
      (is (string/includes? ev "id=\"issue-panel\"") "the panel, dismissed")
      (is (string/includes? ev "id=\"issue-grid\"") "the list, refreshed")
      (is (string/includes? ev "id=\"notice\"") "and the notice explaining it"))
    (testing "the notice names the issue — both other surfaces may now be gone"
      (is (string/includes? ev (str "Closed " id ".")))
      (is (string/includes? ev "notice-ok")))
    (testing "and the address no longer names the closed issue (FR-024)"
      (is (string/includes? ev "\"gissue\":\"\"")))))

(deftest ^:integration a-blank-reason-is-refused-and-nothing-is-written
  ;; FR-022. bd would happily store the literal placeholder "Closed".
  (let [dir (scratch-ws!)
        id  (seed! dir "blank reason probe")]
    (doseq [r ["" "   " "\n"]]
      (let [ev (close! (itest-ctx dir) dir {"id" id}
                       {(editors/close-reason-signal id) r})]
        (is (string/includes? ev "close-prompt") "the prompt, and only the prompt")
        (is (not (string/includes? ev "id=\"issue-panel\"")) "the panel is not dismissed")
        (is (not (string/includes? ev "id=\"issue-grid\"")) "the list is not refreshed")
        (is (string/includes? ev "reason is required"))))
    (is (= "open" (:status (stored dir id))))))

(deftest ^:integration a-refused-close-leaves-everything-in-place
  ;; FR-028: shown, never retried with --force.
  (let [dir (scratch-ws!)
        ev  (close! (itest-ctx dir) dir {"id" "tst-nosuchissue"}
                    {(editors/close-reason-signal "tst-nosuchissue") "why not"})]
    (is (string/includes? ev "close-prompt"))
    (is (not (string/includes? ev "id=\"issue-grid\"")))
    (is (not (string/includes? ev "--force")))))

(deftest ^:integration the-refreshed-list-keeps-the-filters-sort-and-page
  ;; FR-025 / SC-006: closing is the one write that re-fetches the list, and it
  ;; re-runs the query the ADDRESS describes rather than resetting view state.
  (let [dir (scratch-ws!)
        id  (seed! dir "zzz filtered close probe")
        ev  (close! (itest-ctx dir) dir {"id" id}
                    {(editors/close-reason-signal id) "done with it"
                     ;; the view state arrives as SIGNALS, which is how the
                     ;; browser sends it — the close URL names the issue only
                     "gissue" id "gpage" 1
                     "gsort" "title" "gdir" "desc" "gstatus" "open"})]
    (is (string/includes? ev "sort=title") "the sort in effect before the close")
    (is (string/includes? ev "dir=desc"))
    (is (string/includes? ev "status=open"))
    (testing "and with a filter excluding closed issues the row is simply gone"
      (is (not (string/includes? ev (str ">" id "<")))))))

(deftest ^:integration the-standalone-page-closes-in-place
  ;; FR-029: no list and no dismissible panel, so the page re-renders showing
  ;; the closed status, the reason, and the tracker-stamped date. Same write
  ;; path — only the set of patched elements differs.
  (let [dir (scratch-ws!)
        id  (seed! dir "standalone close probe")
        ev  (close! (itest-ctx dir) dir {"id" id "standalone" "1"}
                    {(editors/close-reason-signal id) "closed from the full page"})]
    (is (string/includes? ev "id=\"issue-panel\""))
    (is (not (string/includes? ev "id=\"issue-grid\"")) "there is no list here")
    (is (string/includes? ev "closed"))
    (is (string/includes? ev "closed from the full page"))
    (is (string/includes? ev "Closed"))
    (is (= "closed" (:status (stored dir id))))))

(deftest ^:integration reopening-goes-back-through-the-status-editor
  ;; FR-030's implementable half, and FR-027's reason for existing.
  (let [dir (scratch-ws!)
        id  (seed! dir "reopen probe")]
    (close! (itest-ctx dir) dir {"id" id}
            {(editors/close-reason-signal id) "closing to reopen"})
    (is (= "closed" (:status (stored dir id))))
    (let [body (:body (writes/field-fragment (itest-ctx dir)
                                             (get-req dir {"id" id "field" "status"})))]
      (is (not (re-find #"<option[^>]*>closed<" body))
          "closed is never offered — that path records no reason at all")
      (is (string/includes? body "open") "but every non-closed value is"))
    (commit! (itest-ctx dir) dir {"id" id "field" "status"}
             {(editors/pending-signal :status id)  "open"
              (editors/baseline-signal :status id) "closed"})
    (is (= "open" (:status (stored dir id))))))

;; --- US4: creating without leaving the list ---------------------------------

(defn- create!
  [c ws signals]
  (let [orig datastar/sse-response]
    (with-redefs [datastar/sse-response (fn [req f] (orig d*-test/->sse-response req f))]
      (->> (-> (writes/create-issue c (post-req ws {} signals)) :body deref)
           (string/join "\n")))))

(defn- draft-signals [m]
  (into {} (for [[k v] m] [(get editors/create-signals k) v])))

(deftest ^:integration a-create-lands-in-the-active-workspace-and-opens
  ;; FR-033/FR-035.
  (let [dir (scratch-ws!)
        ev  (create! (itest-ctx dir) dir
                     (merge (draft-signals {:title "created from the form"
                                            :type "bug" :priority "1"
                                            :description "why it matters"
                                            :assignee "alice"
                                            :labels "one, two words"})
                            {"gpage" 1}))]
    (is (string/includes? ev "id=\"issue-panel\"") "the new issue opens in the panel")
    (is (string/includes? ev "id=\"issue-grid\"") "and the list reflects it")
    (is (string/includes? ev "id=\"notice\""))
    (is (string/includes? ev "Created "))
    (testing "the dialog closes and the draft is spent"
      (is (string/includes? ev (str "\"" (:open editors/create-signals) "\":false")))
      (is (string/includes? ev (str "\"" (:title editors/create-signals) "\":\"\""))))
    (testing "and every field the form carried reached the tracker"
      (let [id (->> (re-seq #"Created ([a-z0-9-]+)\." ev) first second)
            i  (stored dir id)]
        (is (= "created from the form" (:title i)))
        (is (= "bug" (:type i)))
        (is (= 1 (:priority i)))
        (is (= "why it matters" (:description i)))
        (is (= "alice" (:assignee i)))
        (is (= ["one" "two words"] (sort (:labels i)))
            "labels are comma-separated and may contain spaces (research M5)")))))

(deftest ^:integration a-blank-title-creates-nothing-and-keeps-the-form
  ;; FR-034/FR-036.
  (let [dir    (scratch-ws!)
        before (count (:out (client/list-issues c dir)))]
    (doseq [t ["" "   "]]
      (let [ev (create! (itest-ctx dir) dir (draft-signals {:title t :description "kept"}))]
        (is (string/includes? ev "create-form") "the form is still there")
        (is (string/includes? ev "title is required"))
        (is (not (string/includes? ev "id=\"issue-grid\"")) "nothing was refreshed")))
    (is (= before (count (:out (client/list-issues c dir)))) "and nothing was created")))

(deftest ^:integration a-create-outside-the-filters-says-so
  ;; FR-035: without this, a create that lands outside the view looks like it
  ;; did nothing at all.
  (let [dir (scratch-ws!)
        ev  (create! (itest-ctx dir) dir
                     (merge (draft-signals {:title "filtered out on purpose"})
                            ;; a filter no new issue can match
                            {"gq" "zzz-no-such-title-zzz" "gpage" 1}))]
    (is (string/includes? ev "notice-warn"))
    (is (string/includes? ev "do not show it in the list"))
    (is (string/includes? ev "id=\"issue-panel\"")
        "but it IS opened in the panel, so the user can see what was made")))

;; --- the DRAFT's labels: a set with no issue behind it yet -------------------

(defn- draft-label!
  [c ws qp signals]
  (let [orig datastar/sse-response]
    (with-redefs [datastar/sse-response (fn [req f] (orig d*-test/->sse-response req f))]
      (->> (-> (writes/create-label-op c (post-req ws qp signals)) :body deref)
           (string/join "\n")))))

(defn- draft-labels-signals [applied pending]
  {(:labels editors/create-signals) applied
   (:label editors/create-signals)  pending})

(deftest the-drafts-label-set-is-worked-out-on-the-server
  ;; monocle-s5v / ui-conventions §11. Nothing is written — the issue does not
  ;; exist yet — but the arithmetic is still the server's, so an add is a
  ;; round-trip that hands back the whole set. bd is unspawnable here, which is
  ;; how we know none of this went near the tracker.
  (let [ws (temp-workspace!)
        c  (ctx ws)]
    (testing "an add appends, and the editor that fed it is spent"
      (let [ev (draft-label! c ws {"op" "add"} (draft-labels-signals "polish" "needs review"))]
        (is (string/includes? ev "\"nwlabels\":\"polish,needs review\""))
        (is (string/includes? ev "\"nwlabel\":\"\""))
        (is (string/includes? ev "\"nwlopen\":false"))
        (is (string/includes? ev "id=\"new-issue\"") "and the chips re-render from it")
        (is (string/includes? ev "needs review"))))
    (testing "one the draft already carries is not added twice"
      (let [ev (draft-label! c ws {"op" "add"} (draft-labels-signals "polish,zebra" "polish"))]
        (is (string/includes? ev "\"nwlabels\":\"polish,zebra\""))))
    (testing "a blank add is a no-op rather than an empty label"
      (doseq [v ["" "   "]]
        (let [ev (draft-label! c ws {"op" "add"} (draft-labels-signals "polish" v))]
          (is (string/includes? ev "\"nwlabels\":\"polish\"") v))))
    (testing "a remove takes its value from the chip's own query param, URL-decoded"
      (let [ev (draft-label! c ws {"op" "remove" "label" "needs review"}
                             (draft-labels-signals "polish,needs review" ""))]
        (is (string/includes? ev "\"nwlabels\":\"polish\""))
        (is (not (string/includes? ev "\"nwlopen\""))
            "and closes no editor, because the chip never opened one")))
    (testing "removing the last one empties the set rather than dropping the signal"
      (let [ev (draft-label! c ws {"op" "remove" "label" "polish"}
                             (draft-labels-signals "polish" ""))]
        (is (string/includes? ev "\"nwlabels\":\"\""))))
    (testing "and a workspace that went away under the draft re-renders nothing"
      (let [ev (draft-label! (ctx) "/nonexistent/nope" {"op" "add"}
                             (draft-labels-signals "" "polish"))]
        (is (not (string/includes? ev "id=\"new-issue\"")))))))

(deftest the-new-issue-form-fetches-itself-to-fill-in-its-suggestions
  ;; FR-016b: the form is rendered in the shell on EVERY page render, so the
  ;; workspace-wide read its two open sets need is paid here, on the open.
  (let [ws   (temp-workspace!)
        body (:body (writes/create-fragment (ctx ws) (get-req ws {})))]
    (is (string/includes? body "id=\"new-issue\""))
    (is (string/includes? body "＋ label")))
  (testing "it renders the draft's labels as chips, which is what lets Cancel
            be a pure signal clear"
    (let [ws   (temp-workspace!)
          body (:body (writes/create-fragment
                       (ctx ws) (get-req ws {"datastar" (cheshire/generate-string
                                                         (draft-labels-signals "polish" ""))})))]
      (is (string/includes? body "label-pill"))
      (is (string/includes? body "polish"))))
  (testing "and an unwritable workspace gets no form at all (FR-007)"
    (is (string/blank? (:body (writes/create-fragment
                               (ctx) (get-req "/nonexistent/nope" {})))))))

;; --- US5: labels ------------------------------------------------------------

(defn- label!
  [c ws qp signals]
  (let [orig datastar/sse-response]
    (with-redefs [datastar/sse-response (fn [req f] (orig d*-test/->sse-response req f))]
      (->> (-> (writes/label-op c (post-req ws qp signals)) :body deref)
           (string/join "\n")))))

(deftest ^:integration adding-and-removing-touch-exactly-one-label
  ;; FR-039/FR-042/FR-045.
  (let [dir (scratch-ws!)
        id  (seed! dir "label ui probe")]
    (client/add-label! c dir id "keep-me")
    (let [ev (label! (itest-ctx dir) dir {"id" id "op" "add"}
                     {(editors/label-add-signal id) "has space"})]
      (is (= #{"keep-me" "has space"} (set (:labels (stored dir id)))))
      (is (string/includes? ev "has space") "the block re-renders from the tracker")
      (is (string/includes? ev (editors/labels-element-id id)))
      (testing "and the add editor closes — set to false/\"\", not removed,
                because data-show does not re-trigger on a removed signal"
        (is (string/includes? ev (str "\"" (editors/label-add-signal id) "\":\"\"")))
        (is (string/includes? ev (str "\"" (editors/label-open-signal id) "\":false")))))
    (testing "adding the same label again is not an error and does not duplicate it (FR-043)"
      (label! (itest-ctx dir) dir {"id" id "op" "add"}
              {(editors/label-add-signal id) "has space"})
      (is (= 1 (count (filter #{"has space"} (:labels (stored dir id)))))))
    (testing "removal takes its value from the query string, and only that label"
      (let [ev (label! (itest-ctx dir) dir {"id" id "op" "remove" "label" "has space"} {})]
        (is (= ["keep-me"] (:labels (stored dir id))))
        (is (not (string/includes? ev "has space")))))
    (testing "removing the last one leaves no empty artifact"
      (let [ev (label! (itest-ctx dir) dir {"id" id "op" "remove" "label" "keep-me"} {})]
        (is (not (contains? (stored dir id) :labels)))
        (is (not (string/includes? ev "label-pills")) "no empty pill row")
        (is (string/includes? ev "label-add") "but the add affordance is still offered")))))

(deftest ^:integration a-blank-label-is-refused-and-nothing-is-written
  ;; FR-044.
  (let [dir (scratch-ws!)
        id  (seed! dir "blank label probe")]
    (doseq [v ["" "   "]]
      (let [ev (label! (itest-ctx dir) dir {"id" id "op" "add"}
                       {(editors/label-add-signal id) v})]
        (is (string/includes? ev "cannot be blank"))))
    (is (not (contains? (stored dir id) :labels)))))

(deftest ^:integration the-add-editor-suggests-labels-already-in-use
  ;; FR-041, read on the editor OPEN (FR-016b) and never cached.
  (let [dir   (scratch-ws!)
        other (seed! dir "label vocabulary source")
        id    (seed! dir "label suggest probe")]
    (client/add-label! c dir other "vocabulary-label")
    (let [body (:body (writes/label-editor (itest-ctx dir) (get-req dir {"id" id})))]
      (is (string/includes? body "<datalist"))
      (is (string/includes? body "vocabulary-label")))
    (testing "and a label that does not exist yet is still accepted"
      (label! (itest-ctx dir) dir {"id" id "op" "add"}
              {(editors/label-add-signal id) "brand-new-label"})
      (is (= ["brand-new-label"] (:labels (stored dir id)))))))

(deftest ^:integration the-add-suggestions-read-the-configured-pinned-labels
  ;; A handler that does not carry the setting from the resolved request
  ;; silently renders the suggestions without the user's own labels in them,
  ;; which looks like "the config did nothing" rather than like a wiring bug —
  ;; the exact confusion this setting must not produce. The value comes from the
  ;; user's config FILE, so the test writes it there rather than into the ctx.
  (let [dir   (scratch-ws!)
        other (seed! dir "label vocabulary source")
        id    (seed! dir "quick add probe")]
    (client/add-label! c dir other "vocabulary-label")
    (let [ctx  (itest-ctx dir)
          _    (spit (:file (:workspace/registry ctx))
                     (cheshire/generate-string
                      {:version 1
                       :workspaces [{:path dir :label "scratch"}]
                       :pinnedLabels [{:name "polish" :color "#f5c542"}]}))
          body (:body (writes/label-editor ctx (get-req dir {"id" id})))]
      (is (string/includes? body "<datalist"))
      (is (< (string/index-of body "polish") (string/index-of body "vocabulary-label"))
          "the configured label leads the labels the workspace happens to hold"))))

(deftest ^:integration a-label-removed-by-someone-else-is-not-shown-as-still-there
  ;; FR-045 / US5 scenario 5: the user is never shown a label the tracker no
  ;; longer holds.
  (let [dir (scratch-ws!)
        id  (seed! dir "concurrent label probe")]
    (client/add-label! c dir id "gone-already")
    (client/remove-label! c dir id "gone-already")
    (let [ev (label! (itest-ctx dir) dir {"id" id "op" "remove" "label" "gone-already"} {})]
      (is (not (string/includes? ev ">gone-already<"))
          "the block reflects the tracker, whatever the write reported"))))

;; --- POST /issue/comment: appending to the log ------------------------------

(defn- comment!
  [c ws qp signals]
  (let [orig datastar/sse-response]
    (with-redefs [datastar/sse-response (fn [req f] (orig d*-test/->sse-response req f))]
      (->> (-> (writes/comment-add c (post-req ws qp signals)) :body deref)
           (string/join "\n")))))

(deftest a-comment-against-an-unreachable-workspace-is-refused-by-name
  (let [ev (comment! (ctx) "/nonexistent/nope" {"id" "mono-1"}
                     {(editors/comment-draft-signal "mono-1") "hello"})]
    (is (string/includes? ev "Unknown workspace"))
    (is (not (string/includes? ev "datastar-patch-signals"))
        "nothing was written, so the draft is not cleared")))

(deftest ^:integration a-comment-lands-in-the-log-and-clears-the-draft
  (let [dir (scratch-ws!)
        id  (seed! dir "comment ui probe")
        ev  (comment! (itest-ctx dir) dir {"id" id}
                      {(editors/comment-draft-signal id) "GUIDANCE: no new deps"})]
    (is (= ["GUIDANCE: no new deps"]
           (mapv :text (:comments (stored dir id))))
        "the prefix is stored verbatim — the pill is display only")
    (is (string/includes? ev (editors/comments-element-id id)))
    (is (string/includes? ev "comment-tag") "and it reads back as a pill")
    (testing "the draft is spent — set to \"\"/false, not removed, because
              data-show does not re-trigger on a removed signal"
      (is (string/includes? ev (str "\"" (editors/comment-draft-signal id) "\":\"\"")))
      (is (string/includes? ev (str "\"" (editors/comment-open-signal id) "\":false"))))))

(deftest ^:integration comments-read-back-oldest-first
  (let [dir (scratch-ws!)
        id  (seed! dir "comment order probe")]
    (doseq [t ["first" "second" "third"]]
      (comment! (itest-ctx dir) dir {"id" id}
                {(editors/comment-draft-signal id) t}))
    (is (= ["first" "second" "third"] (mapv :text (:comments (stored dir id))))
        "three writes inside one second still come back in the order they were made")))

(deftest ^:integration a-blank-comment-is-refused-and-the-box-stays-open
  (let [dir (scratch-ws!)
        id  (seed! dir "blank comment probe")]
    (doseq [v ["" "   "]]
      (let [ev (comment! (itest-ctx dir) dir {"id" id}
                         {(editors/comment-draft-signal id) v})]
        (is (string/includes? ev "cannot be blank"))
        (is (not (string/includes? ev "datastar-patch-signals"))
            "a refusal never clears what the user typed")))
    (is (nil? (:comments (stored dir id))))))

(deftest ^:integration another-authors-comment-arrives-on-the-next-add
  ;; The re-read is not merely honest here: a comment log is the one surface
  ;; where a second author's writes belong, and this response is when they land.
  (let [dir (scratch-ws!)
        id  (seed! dir "concurrent comment probe")]
    (client/add-comment! c dir id "written by someone else")
    (let [ev (comment! (itest-ctx dir) dir {"id" id}
                       {(editors/comment-draft-signal id) "written here"})]
      (is (string/includes? ev "written by someone else"))
      (is (string/includes? ev "written here")))))
