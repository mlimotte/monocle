(ns mlimotte.monocle.web.nav
  "Top navigation bar: brand + data-freshness stamp + bd version + workspace
   selector.
   Present on every page (FR-007), living in the shell OUTSIDE every morph
   target, so it survives fragment updates and stays usable when the grid
   shows an error state (FR-005c).

   The selector is a native <select> in a plain POST form (ladder rung b); it
   carries its own dimension name as a heading option, the way the filter
   choosers do, so the bar needs no caption beside it. Its final option is
   \"+ Add workspace…\", which opens a native <dialog> holding the US5 add form
   instead of submitting — so adding costs no nav real estate. The only
   Datastar touch is the change expression branching between requestSubmit and
   showModal (rung d, UI bookkeeping). Workspaces display by LABEL — the
   canonical path is identity, not presentation (FR-015b) — with the path
   inspectable via title attributes."
  (:require [cheshire.core :as cheshire]
            [hiccup.util :as hu]
            [mlimotte.monocle.web.editors :as editors]))

(def ^:private add-sentinel "__add__")

(def ^:private asof-text-js
  "Elapsed time between the freshness stamp ($asof, moved by the server on
   every read) and the ticking clock ($now) as a coarse phrase. Rung (d): the
   only thing derived here is how long ago *now* is, which is a device fact
   the server cannot see (ui-conventions §2) — no issue value is computed."
  (str "(()=>{let s=Math.max(0,(($now||Date.now())-($asof||Date.now()))/1000);"
       "return s<45?'just now'"
       ":s<3600?Math.round(s/60)+'m ago'"
       ":s<86400?Math.round(s/3600)+'h ago'"
       ":Math.round(s/86400)+'d ago'})()"))

(defn- as-of
  "How stale the issues on screen are, beside the brand. $asof is seeded by the
   page shell and re-stamped by every grid fetch; $now ticks so the phrase ages
   honestly instead of freezing at \"just now\" while the tab sits open."
  []
  [:span.nav-asof
   {"data-on-interval__duration.30s" "$now=Date.now()"
    "data-attr:title" "'Issues read at '+new Date($asof||Date.now()).toLocaleTimeString()"
    "data-text" asof-text-js}])

(defn- bd-version-chip
  "Which bd answered, beside the freshness stamp. bd's OUTPUT is Monocle's
   contract (Principle I.3), so the version of the binary producing it is a
   fact about the data on screen — and until now it was only ever said once, to
   whoever had the startup log open (monocle-4jc).

   `info` is `client/version-info`. The chip carries the number; the whole
   `--version` line rides in the title, because that is where the build detail
   (`(Homebrew)`) is worth having and nowhere the bar can spend width on. A
   failed read shows `bd ?` with the reason in the title rather than nothing:
   an absent chip and a working bd look identical."
  [{:keys [version raw error]}]
  (if error
    [:span.nav-bd.nav-bd-unknown {:title (str "bd --version failed: " error)} "bd ?"]
    [:span.nav-bd {:title raw} "bd " version]))

(def ^:private pages
  "The surfaces the bar navigates between, in reading order: `[key href-base
   label shares-view-state?]`. Plain links — each is a whole different page, so
   there is nothing to morph and no signal to move (ladder rung b).

   The flag is the fourth element because it is a fact about the PAGE, not
   about the link: `/` and `/graph` read the same filter params out of the same
   query string, so a link between them can carry the view. `/activity` reads
   `n` and nothing else, so handing it `?q=&status=…` would be noise it
   ignores — and, worse, would displace the `?ws=` pin it does need."
  [[:issues "/" "Issues" true]
   [:graph "/graph" "Graph" true]
   [:activity "/activity" "Activity" false]])

(defn- page-links
  "The page links. The active one links to ITSELF, stripped back to `?ws=`.

   That address names no filter, and `views/view-params` reads a request's
   SILENCE as the default view (ready work, page 1, no search, no open record,
   nothing folded) — so the surface you are already on is the way back to how
   the app opens, and the link needs no cleanup logic of its own, only the
   discipline of carrying NOTHING but the workspace pin. The grid's
   `clear filters` stays the narrower action beside it: it spares the open
   issue and the folds, and names every filter as empty rather than restoring
   the `ready` default.

   It is a real navigation, so glue item 3's `beforeunload` listener already
   warns about an open editor (FR-008) — `guarded-js` is for the IN-PAGE
   changes, and would double the prompt here.

   **A link to a page that shares this one's view state carries it.** The
   caller supplies `:link-query` (this render's canonical query string) and
   `:link-query-js` (a JS expression producing the same from the live signals);
   `nav` interpolates only its own href literal, so it still names no signal.
   A page owning no view-state signals (/activity, /issue/:id) passes neither
   and its links are unchanged. **The ACTIVE link carries nothing** — it is the
   view reset, and that is now visibly distinct from a neighbour holding state.

   **Each link carries ?ws.** A bare href would fall back to the session cookie
   — and the cookie is written only by the selector, so a reader who arrived on
   a `?ws=` deep link and never used it would be moved to a DIFFERENT workspace
   by a link that looks like it only changes page. The address pins the
   workspace here for the same reason every fetch does."
  [active current {:keys [link-query link-query-js]}]
  (let [q (when-let [p (:path active)] (str "?ws=" (hu/url-encode p)))]
    (for [[k href label shares?] pages]
      (if (= k current)
        [:a.nav-link.nav-link-on
         {:href (str href q) :aria-current "page"
          :title (str "Reset " label " to the default view")}
         label]
        (let [carry? (and shares? link-query)]
          [:a.nav-link
           (cond-> {:href (str href (if carry? link-query q))}
             carry? (assoc :title (str "Open " label " with the current filters"))
             ;; the nav is rendered once per page load and sits outside every
             ;; morph target, so a server-stamped href goes stale the moment a
             ;; filter changes. This re-evaluates on every signal change; the
             ;; static href above is the no-JS floor and the pre-hydration
             ;; value.
             (and carry? link-query-js)
             (assoc "data-attr:href"
                    (str (cheshire/generate-string href) "+(" link-query-js ")")))
           label])))))

(defn- ws-option
  [active {:keys [path label reachable?]}]
  [:option (cond-> {:value path :title path}
             (= path (:path active)) (assoc :selected true))
   (str label (when-not reachable? " (unreachable)"))])

(defn- add-workspace-dialog
  "Native <dialog> holding the add-workspace form (US5). Server-rendered
   `open` when a submission failed, so the message naming the failed check
   (FR-016) is visible with the rejected value still in place."
  [{:keys [add-error add-value]}]
  [:dialog#add-ws-dialog.add-ws-dialog (when add-error {:open true})
   [:form.add-ws-form {:method "post" :action "/workspace/add"}
    [:h4 "Add workspace"]
    [:input {:type "text" :name "path" :placeholder "~/projects/my-project"
             :title "Directory containing .beads/ — ~ is expanded"
             :value (or add-value "")}]
    (when add-error [:p.nav-error add-error])
    [:div.dialog-actions
     [:button.dialog-cancel
      {:type "button"
       "data-on:click" "document.getElementById('add-ws-dialog').close()"}
      "Cancel"]
     [:button {:type "submit"} "Add"]]]])

(defn top-nav
  "The nav bar: brand on the left, the workspace selector on the right.
   `workspaces` is the selectable list ({:path :label :reachable?}), `active`
   the active workspace or nil. opts: `:error` an optional registry-read
   problem to surface; `:bd-version` the `client/version-info` map; `:page` the
   surface being rendered (`:issues` / `:activity`), which is the one the links
   do not offer; `:add-error`/`:add-value` feedback for a failed add-workspace
   submission."
  [workspaces active & [{:keys [error bd-version page] :as opts}]]
  (let [active-json (cheshire/generate-string (or (:path active) ""))]
    [:nav.top-nav
     [:span.nav-brand "Monocle"]
     (as-of)
     ;; after the freshness stamp, not before it: the stamp is glanced at
     ;; constantly and the version is looked up rarely, so the busy one keeps
     ;; the place next to the brand
     (when bd-version (bd-version-chip bd-version))
     (page-links active page opts)
     (when error [:span.nav-warning error])
     [:span.nav-spacer]
     ;; FR-031: immediately left of the workspace selector, on every page.
     ;; Offered only when the active workspace can actually be written to
     ;; (FR-007) — a control that cannot work is worse than none.
     (when (:reachable? active) (editors/create-control))
     ;; autocomplete=off: this select navigates on change, so the browser must
     ;; NOT restore the user's changed value onto a back/forward-restored page —
     ;; that pairs the OLD page with the NEW selection (ui-conventions.md §8)
     [:form.nav-ws-form {:method "post" :action "/workspace/select"
                         :autocomplete "off"}
      (into [:select#ws-select
             {:name "ws"
              ;; the heading option below carries the dimension name, so the
              ;; bar needs no <label> beside the control — but a screen reader
              ;; still needs one
              :aria-label "Workspace"
              :title (:path active)
              ;; the add option opens the dialog and resets the select to what
              ;; this render represents; a real workspace submits the form
              "data-on:change"
              (str "if(el.value==='" add-sentinel "'){el.value=" active-json
                   ";document.getElementById('add-ws-dialog').showModal()}"
                   ;; Switching workspace navigates away and takes any open
                   ;; editor's text with it, so it warns first (FR-008).
                   ;; Declining also puts the select back to what this render
                   ;; represents — leaving it showing a workspace the page is
                   ;; not in would be the same lie bfcache restore causes.
                   "else{" (editors/guarded-js "el.form.requestSubmit()"
                                               (str "el.value=" active-json ";"))
                   "}")
              ;; bfcache restore freezes the select at the value the user
              ;; changed it TO before navigating away; reset to this render's
              ;; value (server-inlined via cheshire, Principle VI)
              "data-on:pageshow__window" (str "el.value=" active-json)}
             ;; The dimension name lives IN the box until something is chosen,
             ;; matching the filter choosers. Disabled: it names the control,
             ;; it is not a workspace anyone can select back to.
             [:option (cond-> {:value "" :disabled true}
                        (not active) (assoc :selected true))
              "Workspace"]]
            (concat (map #(ws-option active %) workspaces)
                    [[:option {:value "" :disabled true} "────────"]
                     [:option {:value add-sentinel} "＋ Add workspace…"]]))
      ;; requestSubmit needs no JS glue; this button is the no-Datastar fallback
      [:noscript [:button {:type "submit"} "Go"]]]
     (add-workspace-dialog opts)]))
