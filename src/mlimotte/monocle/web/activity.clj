(ns mlimotte.monocle.web.activity
  "GET /activity — the workspace activity feed: who changed what, newest first,
   read straight out of `.beads/interactions.jsonl` (`beads/activity`).

   A whole page rather than a fragment, and every control on it is an
   `<a href>`: nothing here is fetched, morphed, or signalled, so it stops at
   rung (a)/(b) of the ladder and owns no morph target and no signal. The
   nav, the #notice region and the new-issue form are rendered exactly as the
   standalone issue page renders them — the ＋ control in the bar has to have
   its form on whatever page it appears on.

   The workspace states (unknown / unchosen / unreachable) render the SAME
   blocks the grid does (ui-conventions §3): one condition, one wording.

   **The feed states its own blindness.** bd logs three fields here and no
   others (`activity/logged-fields`), so the header names both halves. A feed
   that let a reader believe it showed everything would be worse than no feed —
   it would make a title edit look like it never happened."
  (:require [clojure.string :as string]
            [hiccup.util :as hu]
            [java-time.api :as jt]
            [mlimotte.monocle.beads.activity :as activity]
            [mlimotte.monocle.beads.client :as client]
            [mlimotte.monocle.web.grid :as grid]
            [mlimotte.monocle.web.issue-panel :as panel]
            [mlimotte.monocle.web.nav :as nav]
            [mlimotte.monocle.web.views :as views]))

(def all-value
  "The spelling for \"no cap\" in `?n=`. A set-valued param needs a word for
   empty (ui-conventions §11) and a capped one needs a word for uncapped;
   `n=0` would be the alternative and reads as \"show nothing\"."
  "all")

(def ^:private limit-choices
  "The caps the header offers, beside `all`. Two, because the interesting
   question is \"recent\" versus \"everything\" and a row of five numbers is a
   control pretending to be a decision."
  [100 500])

(defn requested-limit
  "`?n=` → a cap, or nil for none. Out-of-range and unparseable values fall
   back to `default` instead of erroring: this address is a suggestion, and a
   typo in it should show the ordinary page rather than a diagnostic."
  [default n]
  (let [v (some-> n str string/trim)]
    (if (= all-value (some-> v string/lower-case))
      nil
      (or (some-> v not-empty parse-long (max 1)) default))))

(defn- feed-href
  [ws n]
  (str "/activity?" (when ws (str "ws=" (hu/url-encode (:path ws)) "&")) "n=" n))

(defn- limit-links
  "The cap control: current one is plain text, the others are links. Rung (b) —
   a full page load, because there is no fragment here to morph and a signal
   would exist only to avoid one."
  [ws limit]
  [:span.activity-limits
   "show "
   (interpose
    [:span.activity-sep " · "]
    (for [[v label] (concat (map (juxt identity str) limit-choices)
                            [[nil all-value]])]
      (if (= v limit)
        [:strong.activity-limit-on label]
        [:a.activity-limit {:href (feed-href ws (or v all-value))} label])))])

(defn- coverage
  "What this log does and does not record. Stated on the page, not only in a
   docstring: the gap is the feed's single most misleading property."
  []
  [:p.activity-coverage
   "bd records " [:strong (string/join ", " activity/logged-fields)]
   " changes in this log — not "
   (string/join ", " (butlast activity/unlogged))
   ", or " (last activity/unlogged) "."])

(defn- counts
  "How much of the log is on screen, and anything that would not parse. A cap
   that says nothing reads as \"this is all of it\"."
  [{:keys [entries total skipped]} ws limit]
  [:p.activity-counts
   (if (< (count entries) total)
     (list "Showing the " (count entries) " most recent of " total " changes. ")
     (list total (if (= 1 total) " change." " changes.") " "))
   (limit-links ws limit)
   (when (pos? (or skipped 0))
     [:span.activity-skipped
      " · " skipped " line" (when (> skipped 1) "s")
      " in the log could not be read"])])

(defn- change
  "One entry's sentence: which field moved, and between what. An entry with no
   `field` (a kind bd added that Monocle does not model) still shows its kind —
   `beads/activity` deliberately keeps those rather than dropping them."
  [{:keys [kind field old new]}]
  (if field
    (list [:span.activity-field field]
          [:span.activity-from (or (not-empty (str old)) "—")]
          [:span.activity-arrow "→"]
          [:span.activity-to (or (not-empty (str new)) "—")])
    [:span.activity-kind (or kind "change")]))

(defn- entry-row
  "One entry: a single chrome line — when, who, which issue, what moved — with
   the close reason under it when there is one. The same two-line shape the
   comment log uses (ui-conventions §14), for the same reason: the chrome stays
   one line so a run of entries scans, and the prose gets its own."
  [now ws {:keys [at actor issue-id reason] :as e}]
  [:li.activity-entry
   [:div.activity-line
    [:span.activity-when (cond-> {} at (assoc :title (str at)))
     (if at (grid/relative-time now at) "—")]
    [:span.activity-actor (or (not-empty (str actor)) "unattributed")]
    ;; the id is argv on the other end, so an id this process would refuse to
    ;; pass to bd is not offered as a link either (client/valid-id?)
    (if (client/valid-id? issue-id)
      [:a.activity-issue {:href (panel/issue-href ws issue-id)} issue-id]
      [:span.activity-issue (str issue-id)])
    (change e)]
   ;; clamped in CSS with the whole text on the title: a close reason is
   ;; routinely a paragraph, and a feed whose rows are paragraphs is a
   ;; document, not a log
   (when reason [:p.activity-reason {:title reason} reason])])

(defn- empty-feed
  "Nothing to show. One sentence for both shapes of empty, because the
   difference barely matters to a reader: `bd init` creates the log EMPTY
   (verified 2026-08-19, bd 1.0.3), so a workspace that has never been changed
   normally has a zero-byte file rather than no file — and an issue merely
   being created adds nothing to it either."
  [absent?]
  [:p.muted
   "No activity recorded. bd appends to " [:code activity/log-path]
   " when a status, priority or assignee changes"
   (when absent? " — and has not created the file here yet")
   "."])

(defn- unreadable-error
  "The log is there and cannot be read — a permissions or I/O failure. Its own
   block rather than `bd-error`'s, because nothing was shelled out: quoting a
   command line that never ran would send someone looking for the wrong fault."
  [ws res]
  [:div.bd-error
   [:p [:strong "Activity log unreadable"] " in " [:code (:path ws)]]
   [:p.muted [:code activity/log-path]]
   [:pre (or (not-empty (:message res)) (str "failure: " (:kind res)))]])

(defn feed
  "The whole feed for a resolved workspace. `resolved` is
   `views/resolve-request`'s map; `limit` is nil for no cap."
  [now {:keys [ws unknown-ws]} limit]
  [:section.activity
   [:h2 "Activity"]
   (cond
     unknown-ws (views/unknown-ws-error unknown-ws)
     (not ws)   [:p.muted "Choose a workspace using the selector above."]
     (not (:reachable? ws)) (views/unreachable-error ws)
     :else
     (let [res (activity/read-log (:path ws) :limit limit)]
       (cond
         (not (:ok? res)) (unreadable-error ws res)
         (empty? (:entries res)) (list (coverage) (empty-feed (:absent? res)))
         :else
         (list (counts res ws limit)
               (coverage)
               [:ol.activity-log
                (for [e (:entries res)] (entry-row now ws e))]))))])

(defn page
  "GET /activity — the workspace activity feed (monocle-4r7).

   Reads no issues, so there is no bd fork on this path at all: the log is a
   file, and the only shell-out the page can make is the memoized
   `bd --version` behind the nav chip."
  [ctx req]
  (let [{:keys [registry selectable ws] :as resolved} (views/resolve-request ctx req)
        limit (requested-limit (:activity-limit ctx) (get-in req [:query-params "n"]))]
    (views/render-html
     (select-keys resolved [:theme]) "Activity"
     (nav/top-nav selectable ws
                  {:error      (:error registry)
                   :bd-version (client/version-info (:beads/client ctx))
                   :page       :activity})
     (views/notice nil)
     (views/create-form ctx resolved)
     (feed (jt/instant) resolved limit))))
