(ns mlimotte.monocle.web.grid
  "Generic, column-spec-driven read-only Datastar grid — the render half of
   thread's office grid engine, minus everything editing- or Datomic-bound
   (research.md M8). The source's inline styles became app.css class hooks
   (D7).

   A column is a map:
     {:key      keyword    ; column id
      :header   string
      :sort-key string     ; optional; presence makes the header a sort link
      :render   (fn [row] hiccup)
      :td-class string}    ; optional <td> class (width etc.)

   View-state signals (`view-signals`, seeded on <body> by the page shell):
   gq gstatus gsort gdir gpage, plus one per extra filter. Controls mutate the
   LIVE signals then @get the grid fragment, so every action is
   position-independent across morphs (a baked ?page=2 would freeze after the
   first morph — ui-conventions.md §3). Every param value is URL-encoded: these
   strings land in hrefs AND inside single-quoted JS string literals in
   data-on:* attributes, where a raw quote is reflected XSS (Principle VI)."
  (:require [clojure.string :as string]
            [java-time.api :as jt]
            [mlimotte.monocle.beads.issue :as issue]
            [mlimotte.monocle.web.labels :as labels])
  (:import (java.net URLEncoder)))

;; ---------------------------------------------------------------------------
;; Issue-list cell renderers (US1) — the parts thread's flat grid did not have
;; ---------------------------------------------------------------------------

(defn relative-time
  "Instant → \"3d ago\" / \"in 3d\" — coarse, single-unit, never negative."
  [now at]
  (let [past?   (not (jt/before? now at))
        sec     (abs (jt/time-between now at :seconds))
        [n u]   (cond
                  (< sec 60)       [nil "just now"]
                  (< sec 3600)     [(quot sec 60) "m"]
                  (< sec 86400)    [(quot sec 3600) "h"]
                  (< sec 604800)   [(quot sec 86400) "d"]
                  (< sec 31536000) [(quot sec 604800) "w"]
                  :else            [(quot sec 31536000) "y"])]
    (cond
      (nil? n) u
      past?    (str n u " ago")
      :else    (str "in " n u))))

(defn date-cell
  "The status-aware date cell (FR-002b/c): the event name stacked above the
   relative time (\"created\" / \"2d ago\"), with the absolute timestamp on the
   element's title so it stays inspectable."
  [now issue-row]
  (let [{:keys [event at]} (issue/date-cell issue-row)]
    (if at
      [:span.date-cell {:title (str at)}
       [:span.date-event (name event)]
       [:span.date-rel (relative-time now at)]]
      "—")))

(defn label-pills
  "Labels as discrete badges (FR-002a); nil (no markup at all) when none.
   `pinned` is the configured significant-label list — those sort first and
   carry their own pill (web/labels)."
  [pinned row-labels]
  (when (seq row-labels)
    (let [idx (labels/by-name pinned)]
      [:span.label-pills
       (for [l (labels/ordered pinned row-labels)] (labels/pill idx l))])))

(defn depth-class
  "Row class marking tree depth (FR-002d) — indentation is CSS driven by the
   indent-step token, never an inline style."
  [row]
  (str "grid-row depth-" (:depth row 0)))

;; ---------------------------------------------------------------------------
;; Query strings and fetch expressions
;; ---------------------------------------------------------------------------

(defn query-string
  "\"?q=…&status=…&sort=…&dir=…&page=N\" for the non-blank params (stable
   order), or nil. Every value is URL-encoded (Principle VI). `filters` is a
   vector of {:param kw} maps appended after the standard params so extra grid
   filters round-trip too."
  [{:keys [q status sort dir page] :as params} & [filters]]
  (let [enc #(URLEncoder/encode ^String (str %) "UTF-8")
        qs  (cond-> []
              (not (string/blank? q))      (conj (str "q=" (enc q)))
              (not (string/blank? status)) (conj (str "status=" (enc status)))
              (not (string/blank? sort))   (conj (str "sort=" (enc sort)))
              (not (string/blank? dir))    (conj (str "dir=" (enc dir)))
              page                         (conj (str "page=" page)))
        qs  (reduce (fn [qs {:keys [param]}]
                      (let [v (get params param)]
                        (cond-> qs
                          (not (string/blank? (str v)))
                          (conj (str (name param) "=" (enc v))))))
                    qs filters)]
    (when (seq qs) (str "?" (string/join "&" qs)))))

(defn grid-url
  "Fragment endpoint for a page `base-url` (\"/\" → \"/grid\")."
  [base-url]
  (str (string/replace base-url #"/+$" "") "/grid"))

(defn signal-query-js
  "JS expression building the grid query string from the live view-state
   signals — the position-independent target for every nav control. `filters`
   appends each extra filter's `&<param>=<$signal>`."
  [& [filters]]
  (str "'?q='+encodeURIComponent($gq||'')+'&status='+encodeURIComponent($gstatus||'')"
       "+'&sort='+encodeURIComponent($gsort||'')+'&dir='+encodeURIComponent($gdir||'')"
       "+'&page='+($gpage||1)"
       (apply str (for [{:keys [param signal]} filters]
                    (str "+'&" (name param) "='+encodeURIComponent($" signal "||'')")))))

(defn fetch-js
  "evt.preventDefault(), apply `mutation` to the view-state signals, then @get
   the grid fragment built from the (mutated) signals.

   Every grid fetch re-reads the tracker, so it also moves the freshness stamp
   the nav ages ($asof, seeded by views/page-shell). The stamp is taken when
   the fetch is ISSUED, not when it lands — coarse by design, and the phrase it
   feeds is coarser still."
  [base-url mutation & [filters]]
  (str "evt.preventDefault(); " mutation
       " $asof=Date.now();"
       " @get('" (grid-url base-url) "'+" (signal-query-js filters) ")"))

;; ---------------------------------------------------------------------------
;; Shell + navigation chrome
;; ---------------------------------------------------------------------------

(defn view-signals
  "The view-state seed map: every signal `signal-query-js` and `view-shell`'s
   popstate handler read, taken from the server's `params`. `extra` adds seeds
   that are NOT filters and never reach the address — today just `gview`, which
   tells a write which surface to redraw.

   It is its own function, and NOT an attribute on `view-shell`, because a
   Datastar signal that is READ before it is seeded is created empty, and
   `data-signals__ifmissing` then declines to seed it (docs/decisions.md
   2026-08-27). The nav reads all of these with `data-attr:href` and the nav is
   rendered first, so the seed has to sit above it: the page shell puts it on
   <body>, which is above every reader there can be."
  [params & [filters extra]]
  (into (merge {"gq"      (or (:q params) "")
                "gstatus" (or (:status params) "")
                "gsort"   (or (:sort params) "")
                "gdir"    (or (:dir params) "")
                "gpage"   (or (:page params) 1)}
               extra)
        (for [{:keys [param signal]} filters]
          [signal (or (get params param) "")])))

(defn view-shell
  "Stable wrapper owning the view-state RESET: back/forward re-reads every
   signal from the URL and refetches. Lives OUTSIDE the grid so morphs never
   touch it (ui-conventions.md §3). The signals themselves are SEEDED by the
   page shell, above the nav that reads them — see `view-signals`.

   `filters` is a vector of {:param kw :signal str} for extra grid filters —
   each gets its own popstate reset. `popstate-extra` (opts) appends further JS
   to the popstate handler (e.g. refetching a second morph target);
   `popstate-guard` PREFIXES it, so a caller can refuse the whole restore (an
   unsaved-edit warning) before any signal is touched."
  [{:keys [grid-url filters popstate-extra popstate-guard]} & body]
  (into [:div {"data-indicator:fetching" ""
               "data-on:popstate__window"
               (str popstate-guard
                    "let p=new URLSearchParams(location.search);"
                    "$gq=p.get('q')||'';$gstatus=p.get('status')||'';"
                    "$gsort=p.get('sort')||'';$gdir=p.get('dir')||'';"
                    "$gpage=parseInt(p.get('page')||'1');"
                    (apply str (for [{:keys [param signal]} filters]
                                 (str "$" signal "=p.get('" (name param) "')||'';")))
                    "$asof=Date.now();"
                    "@get('" grid-url "'+(location.search||'?page=1'));"
                    popstate-extra)}]
        body))

(defn sort-link
  "The <a> of a sort header, toggling asc/desc for `sort-key` with a caret —
   composable, so one <th> can host several (a combined column sorts by either
   of its fields). The click reads the live $gsort/$gdir (correct across
   morphs); the href is a full-page fallback."
  [base-url params sort-key label & [filters]]
  (let [active?  (= (:sort params) sort-key)
        next-dir (if (and active? (= (:dir params) "asc")) "desc" "asc")
        caret    (cond (not active?) "" (= (:dir params) "desc") " ▾" :else " ▴")]
    [:a.grid-sort-link
     {:href (str base-url (query-string (assoc params :sort sort-key :dir next-dir :page 1)
                                        filters))
      "data-indicator:fetching" ""
      "data-on:click"
      (fetch-js base-url
                (str "$gdir=($gsort==='" sort-key "'&&$gdir==='asc')?'desc':'asc';"
                     "$gsort='" sort-key "';$gpage=1;")
                filters)}
     label [:span.grid-sort-caret caret]]))

(defn sort-header
  "A <th> holding one sort-link. `th-attrs` (optional) lands on the <th> —
   width class, tooltip legend, etc."
  [base-url params sort-key label & [filters th-attrs]]
  [:th (or th-attrs {})
   (sort-link base-url params sort-key label filters)])

(defn- filter-option
  "One `<option>`, marked selected when it is the param's current value."
  [params param [v txt]]
  [:option (cond-> {:value v}
             (= (str v) (str (get params param))) (assoc :selected true))
   txt])

(defn- filter-options
  "An option list entry is either a `[value text]` pair or a group,
   `{:group \"Pinned\" :options [[value text] …]}`, which renders an
   `<optgroup>`. Groups exist so a chooser can put a few significant values
   above the long tail and SAY that is what it did (web/labels)."
  [params param options]
  (for [o options]
    (if (map? o)
      (into [:optgroup {:label (:group o)}]
            (map #(filter-option params param %) (:options o)))
      (filter-option params param o))))

(defn filter-form
  "q-filter box (bound to $gq) fetching the grid fragment from the view-state
   signals; plain GET to `base-url` is the fallback. `selects` is a vector of
   {:param :signal :label :options} — each renders a <select> whose change
   re-fetches; see `filter-options` for what an option may be. `filters` is the
   full extra-filter list threaded into every fetch so untouched filters
   survive (it may be a superset of `selects`). `extra` is pre-rendered hiccup
   appended as a final full-width row, for a filter a <select> cannot express
   (a SET — see views/status-checks)."
  [base-url {:keys [q] :as params} & [{:keys [placeholder filters selects extra]}]]
  [:form.grid-filter-form
   {:method "get" :action base-url
    "data-indicator:fetching" ""
    "data-on:submit" (fetch-js base-url "$gpage=1;" filters)}
   ;; row 1: search + a small explicit-submit button beside it
   [:div.filter-search-row
    [:input.grid-filter-q
     {:type "search" :name "q" :id "grid-q" :data-bind "gq"
      :placeholder (or placeholder "Search…") :value (or q "")}]
    [:button.grid-filter-btn {:type "submit"} "Filter"]]
   ;; row 2: the dropdown refinements, below the search box. No caption — the
   ;; dimension name lives in each select's empty-value option ("Status: …"),
   ;; so the row stays one line tall. `:title` (optional) explains semantics
   ;; on hover.
   (when (seq selects)
     [:div.filter-selects
      (for [{:keys [param signal title options]} selects]
        (into [:select.grid-filter-select
               {:name (name param) :data-bind signal :title title
                ;; set the signal explicitly (don't depend on data-bind's
                ;; listener ordering) then refetch from page 1.
                "data-on:change" (str "$" signal "=evt.target.value; "
                                      (fetch-js base-url "$gpage=1;" filters))}]
              (filter-options params param options)))])
   extra])

(defn pagination
  "Count + prev/next fetching the grid fragment via a live-$gpage delta.
   `total` and `page-size` count TOP-LEVEL issues (FR-024b), so the row count
   per page varies; `unit` names the row noun."
  [base-url {:keys [page] :as params} total {:keys [unit page-size filters]}]
  (let [page  (max 1 (or page 1))
        pages (max 1 (long (Math/ceil (/ total (double page-size)))))
        unit  (or unit "issue")
        nav-a (fn [target-page mutation label]
                [:a {:href (str base-url (query-string (assoc params :page target-page) filters))
                     "data-indicator:fetching" ""
                     "data-on:click" (fetch-js base-url mutation filters)}
                 label])]
    [:p.grid-pagination
     (format "%d %s%s — page %d of %d " total unit (if (= 1 total) "" "s") page pages)
     (when (> page 1)     (nav-a (dec page) "$gpage=Math.max(1,($gpage||1)-1);" "‹ prev"))
     " "
     (when (< page pages) (nav-a (inc page) "$gpage=($gpage||1)+1;" "next ›"))]))

;; ---------------------------------------------------------------------------
;; Table assembly
;; ---------------------------------------------------------------------------

(defn grid-shell
  "The #<grid-id> morph target wrapper — the ONE place that id/class/data-query
   stamp is built. States with no table (no workspace, an error) wrap their own
   body in it so morphs still land: a fragment whose id does not match the live
   element silently no-ops (ui-conventions.md §3)."
  [grid-id query & body]
  (into [:div {:id grid-id :class "monocle-grid" :data-query (or query "?page=1")}]
        body))

(defn- col-header
  ;; sort-header-fn receives the whole column so it can use :th-attrs
  [{:keys [header sort-key th-attrs] :as col} params sort-header-fn]
  (if sort-key
    (sort-header-fn col params)
    [:th (or th-attrs {}) header]))

(defn- read-cell [col row]
  [:td (when-let [cls (:td-class col)] {:class cls})
   ((:render col) row)])

(defn render-grid
  "The #<grid-id> morph target: optional toolbar + pagination, then the table.
   The same function renders the full page and the fragment (shared-renderer
   invariant, Principle V).

   opts: :grid-id :columns :rows :params :query
         :sort-header (fn [col params] → [:th …])  ; col carries :sort-key :header :th-attrs
         :toolbar :pagination  (pre-rendered hiccup, optional)
         :effects  (hiccup with NO visual output, optional) — a one-shot action
                   the SERVER decided from this render's data, carried inside
                   the morph target so its presence tracks that decision. It
                   leads the body so a `data-init` on it runs before the rows
                   it talks about are laid out.
         :row-attrs (fn [row] → attr map)  ; per-row attrs (depth class, selection)
         :empty-state  (hiccup, replaces the default empty-table row)"
  [{:keys [grid-id columns rows params query sort-header toolbar pagination
           effects row-attrs empty-state]}]
  (let [sh (or sort-header (fn [col _] [:th (or (:th-attrs col) {}) (:header col)]))
        ra (or row-attrs (constantly nil))]
    (grid-shell
     grid-id query
     effects
     toolbar
     pagination
     [:table
      [:thead [:tr (for [col columns] (col-header col params sh))]]
      [:tbody
       (if (empty? rows)
         [:tr [:td.grid-empty {:colspan (count columns)}
               (or empty-state "No issues match the current filter.")]]
         (for [row rows]
           [:tr (ra row)
            (for [col columns] (read-cell col row))]))]])))
