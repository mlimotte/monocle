(ns mlimotte.monocle.web.activity-test
  "The /activity page: what it says about its own coverage, what it says when
   it capped, and that its workspace states are the grid's states rather than a
   second set of wordings. No bd is spawned on this path at all — the feed is a
   file read — so the ctx's bd-bin only has to be a name that cannot run."
  (:require [cheshire.core :as json]
            [clojure.java.io :as io]
            [clojure.string :as string]
            [clojure.test :refer [deftest is testing]]
            [hiccup2.core :as h]
            [java-time.api :as jt]
            [mlimotte.monocle.beads.activity :as activity]
            [mlimotte.monocle.system :as system]
            [mlimotte.monocle.web.activity :as web-activity]
            [mlimotte.monocle.workspace :as workspace])
  (:import (java.nio.file Files)
           (java.nio.file.attribute FileAttribute)))

(def ^:private no-launch-dir
  {:file "/nonexistent/monocle-test-registry.json"
   :default-workspace "/nonexistent/monocle-test-launch"})

(defn- ctx []
  {:beads/client       {:bd-bin "/nonexistent/monocle-test-bd" :timeout-ms 1000}
   :workspace/registry no-launch-dir
   :activity-limit     100})

(defn- render [hiccup] (str (h/html hiccup)))

(defn- line [id at issue field old new & [reason]]
  (json/generate-string
   {:id id :kind "field_change" :created_at at :actor "mlimotte" :issue_id issue
    :extra (cond-> {:field field :old_value old :new_value new}
             reason (assoc :reason reason))}))

(defn- workspace!
  "A reachable workspace whose activity log holds `lines`."
  [lines]
  (let [dir (str (Files/createTempDirectory "monocle-web-activity" (make-array FileAttribute 0)))]
    (.mkdirs (io/file dir ".beads"))
    (when lines (spit (io/file dir activity/log-path) (str (string/join "\n" lines) "\n")))
    {:path (workspace/canonicalize dir) :label "t" :reachable? true}))

(defn- feed-html [ws limit]
  (render (web-activity/feed (jt/instant) {:ws ws} limit)))

(deftest the-feed-states-what-bd-does-not-record
  ;; The gap is this surface's single most misleading property: bd logs three
  ;; fields here and nothing else, so a reader who takes the feed for "what
  ;; happened" concludes a title edit never happened.
  (let [html (feed-html (workspace! [(line "int-1" "2026-08-01T10:00:00Z" "m-1" "status" "open" "closed")]) 100)]
    (doseq [f activity/logged-fields] (is (string/includes? html f) f))
    (doseq [f activity/unlogged] (is (string/includes? html f) f)))
  (testing "and it says so even with nothing to show — an empty feed is the
            easiest one to misread as 'nothing happened'"
    (is (string/includes? (feed-html (workspace! nil) 100) "status"))))

(deftest a-cap-says-what-it-left-out
  ;; ui-conventions: a bounded view that says nothing reads as "this is all of
  ;; it". The count is of every parsed entry, not of the rows on screen.
  (let [ws   (workspace! (for [n (range 12)]
                           (line (str "int-" n) (format "2026-08-%02dT10:00:00Z" (inc n))
                                 "m-1" "status" "open" "closed")))
        html (feed-html ws 3)]
    (is (string/includes? html "Showing the 3 most recent of 12 changes"))
    (is (= 3 (count (re-seq #"activity-entry" html))))
    (testing "uncapped, it just states the total"
      (let [all (feed-html ws nil)]
        (is (string/includes? all "12 changes."))
        (is (not (string/includes? all "most recent")))
        (is (= 12 (count (re-seq #"activity-entry" all))))))))

(deftest the-cap-control-carries-the-workspace
  ;; A bare href falls back to the session cookie, which the selector alone
  ;; writes — so a reader who arrived on a ?ws= deep link would be moved to a
  ;; different workspace by a link that only claims to change the row count.
  (let [ws   (workspace! [(line "int-1" "2026-08-01T10:00:00Z" "m-1" "status" "open" "closed")])
        html (feed-html ws 100)]
    (is (string/includes? html "n=all"))
    (is (re-find #"href=\"/activity\?ws=[^\"]+&amp;n=500\"" html))
    (testing "the active cap is not a link to itself"
      (is (string/includes? html "activity-limit-on")))))

(deftest an-id-argv-would-refuse-is-not-offered-as-a-link
  ;; The id ends up in a /issue/<id> address that bd is asked to resolve, and
  ;; client/valid-id? is the guard on that path — the feed does not open a
  ;; second door to it.
  (let [ws   (workspace! [(line "int-1" "2026-08-01T10:00:00Z" "--db=/tmp/evil.db" "status" "open" "closed")
                          (line "int-2" "2026-08-02T10:00:00Z" "m-1" "status" "open" "closed")])
        html (feed-html ws 100)]
    (is (not (string/includes? html "/issue/--db")))
    (is (string/includes? html "--db=/tmp/evil.db") "it is still SHOWN, just not linked")
    (is (re-find #"href=\"/issue/m-1\?" html) "and a well-formed id still links")))

(deftest a-close-with-no-reason-shows-no-reason
  ;; bd stores the literal placeholder "Closed"; rendering it puts words on the
  ;; row that nobody wrote.
  (let [ws (workspace! [(line "int-1" "2026-08-01T10:00:00Z" "m-1" "status" "open" "closed" "Closed")])]
    (is (not (string/includes? (feed-html ws 100) "activity-reason"))))
  (let [ws (workspace! [(line "int-1" "2026-08-01T10:00:00Z" "m-1" "status" "open" "closed" "really done")])
        html (feed-html ws 100)]
    (is (string/includes? html "activity-reason"))
    (is (string/includes? html "really done"))
    (is (string/includes? html "title=\"really done\"")
        "clamped in CSS, so the whole text stays reachable")))

(deftest the-workspace-states-are-the-grids-states
  ;; ui-conventions §3: one condition must not get two diagnoses on one machine.
  (testing "unreachable"
    (let [html (render (web-activity/feed (jt/instant)
                                          {:ws {:path "/gone" :reachable? false}} 100))]
      (is (string/includes? html "Workspace unreachable"))))
  (testing "an address naming a workspace that is not registered"
    (let [html (render (web-activity/feed (jt/instant) {:unknown-ws "/nope"} 100))]
      (is (string/includes? html "Unknown workspace"))))
  (testing "none chosen"
    (is (string/includes? (render (web-activity/feed (jt/instant) {} 100)) "Choose a workspace"))))

(deftest a-missing-log-explains-itself-rather-than-erroring
  (let [html (feed-html (workspace! nil) 100)]
    (is (string/includes? html "No activity recorded"))
    (is (string/includes? html activity/log-path))
    (is (not (string/includes? html "bd-error")))))

(deftest the-cap-param-takes-a-word-for-uncapped
  (is (nil? (web-activity/requested-limit 100 "all")))
  (is (nil? (web-activity/requested-limit 100 "ALL")))
  (is (= 250 (web-activity/requested-limit 100 "250")))
  (is (= 1 (web-activity/requested-limit 100 "0")) "a cap below one is one, never zero rows")
  (testing "a typo shows the ordinary page rather than a diagnostic"
    (is (= 100 (web-activity/requested-limit 100 "lots")))
    (is (= 100 (web-activity/requested-limit 100 "")))
    (is (= 100 (web-activity/requested-limit 100 nil)))))

(deftest the-page-declares-its-cap-in-the-composition-root
  ;; Principle II: the number is config, handed to the handler by the route
  ;; closure — not a literal in the view.
  (is (contains? (:http/server system/load-config) :activity-limit))
  (let [html (:body (web-activity/page (ctx) {:query-params {} :cookies {}}))]
    (is (string/includes? html "top-nav") "the bar is on this page too")
    (is (string/includes? html "id=\"notice\"") "…and so is the region writes report into")
    (is (string/includes? html "Activity"))))
