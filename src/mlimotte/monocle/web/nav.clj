(ns mlimotte.monocle.web.nav
  "Top navigation bar: brand + workspace selector. Present on every page
   (FR-007), living in the shell OUTSIDE every morph target, so it survives
   fragment updates and stays usable when the grid shows an error state
   (FR-005c).

   The selector is a native <select> in a plain POST form (ladder rung b);
   its final option is \"+ Add workspace…\", which opens a native <dialog>
   holding the US5 add form instead of submitting — so adding costs no nav
   real estate. The only Datastar touch is the change expression branching
   between requestSubmit and showModal (rung d, UI bookkeeping). Workspaces
   display by LABEL — the canonical path is identity, not presentation
   (FR-015b) — with the path inspectable via title attributes."
  (:require [cheshire.core :as cheshire]
            [mlimotte.monocle.web.editors :as editors]))

(def ^:private add-sentinel "__add__")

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
   problem to surface; `:add-error`/`:add-value` feedback for a failed
   add-workspace submission."
  [workspaces active & [{:keys [error] :as opts}]]
  (let [active-json (cheshire/generate-string (or (:path active) ""))]
    [:nav.top-nav
     [:span.nav-brand "Monocle"]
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
      [:label.nav-ws-label {:for "ws-select"} "Workspace"]
      (into [:select#ws-select
             {:name "ws"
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
             (when-not active
               [:option {:value "" :selected true :disabled true} "— choose —"])]
            (concat (map #(ws-option active %) workspaces)
                    [[:option {:value "" :disabled true} "────────"]
                     [:option {:value add-sentinel} "＋ Add workspace…"]]))
      ;; requestSubmit needs no JS glue; this button is the no-Datastar fallback
      [:noscript [:button {:type "submit"} "Go"]]]
     (add-workspace-dialog opts)]))
