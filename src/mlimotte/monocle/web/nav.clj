(ns mlimotte.monocle.web.nav
  "Top navigation bar: brand + workspace selector. Present on every page
   (FR-007), living in the shell OUTSIDE every morph target, so it survives
   fragment updates and stays usable when the grid shows an error state
   (FR-005c).

   The selector is a native <select> in a plain POST form (ladder rung b);
   the only Datastar touch is change→requestSubmit so switching is one
   interaction (SC-003). Workspaces display by LABEL — the canonical path is
   identity, not presentation (FR-015b) — with the path inspectable via
   title attributes."
  (:require [cheshire.core :as cheshire]))

(defn- ws-option
  [active {:keys [path label reachable?]}]
  [:option (cond-> {:value path :title path}
             (= path (:path active)) (assoc :selected true))
   (str label (when-not reachable? " (unreachable)"))])

(defn- add-workspace-menu
  "Native <details> disclosure (ladder rung b) rendered as a small submenu of
   the workspace cluster; its popover holds the add-workspace form (US5).
   Opens itself when a submission failed so the message naming the failed
   check (FR-016) is visible with the rejected value still in place."
  [{:keys [add-error add-value]}]
  [:details.nav-add (when add-error {:open true})
   [:summary {:title "Add a workspace"} "add…"]
   [:div.nav-add-pop
    [:form.nav-add-form {:method "post" :action "/workspace/add"}
     [:input {:type "text" :name "path" :placeholder "~/projects/my-project"
              :title "Directory containing .beads/ — ~ is expanded"
              :value (or add-value "")}]
     [:button {:type "submit"} "Add"]
     (when add-error [:span.nav-error add-error])]]])

(defn top-nav
  "The nav bar: brand on the left, the workspace cluster (selector + add
   submenu) on the right. `workspaces` is the selectable list
   ({:path :label :reachable?}), `active` the active workspace or nil.
   opts: `:error` an optional registry-read problem to surface;
   `:add-error`/`:add-value` feedback for a failed add-workspace submission."
  [workspaces active & [{:keys [error] :as opts}]]
  [:nav.top-nav
   [:span.nav-brand "Monocle"]
   (when error [:span.nav-warning error])
   [:span.nav-spacer]
   ;; autocomplete=off: this select navigates on change, so the browser must
   ;; NOT restore the user's changed value onto a back/forward-restored page —
   ;; that pairs the OLD page with the NEW selection (ui-conventions.md §8)
   [:form.nav-ws-form {:method "post" :action "/workspace/select"
                       :autocomplete "off"}
    [:label.nav-ws-label {:for "ws-select"} "Workspace"]
    (into [:select#ws-select
           {:name "ws"
            :title (:path active)
            "data-on:change" "el.form.requestSubmit()"
            ;; A back/forward-cache restore freezes the select at the value the
            ;; user changed it TO before navigating away — the old page wearing
            ;; the new selection. pageshow resets it to the value this render
            ;; actually represents (server-inlined via cheshire, Principle VI).
            "data-on:pageshow__window" (str "el.value="
                                            (cheshire/generate-string (or (:path active) "")))}
           (when-not active
             [:option {:value "" :selected true :disabled true} "— choose —"])]
          (map #(ws-option active %) workspaces))
    ;; requestSubmit needs no JS glue; this button is the no-Datastar fallback
    [:noscript [:button {:type "submit"} "Go"]]]
   (add-workspace-menu opts)])
