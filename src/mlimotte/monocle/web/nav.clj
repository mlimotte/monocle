(ns mlimotte.monocle.web.nav
  "Top navigation bar: brand + workspace selector. Present on every page
   (FR-007), living in the shell OUTSIDE every morph target, so it survives
   fragment updates and stays usable when the grid shows an error state
   (FR-005c).

   The selector is a native <select> in a plain POST form (ladder rung b);
   the only Datastar touch is change→requestSubmit so switching is one
   interaction (SC-003). Workspaces display by LABEL — the canonical path is
   identity, not presentation (FR-015b) — with the path inspectable via
   title attributes.")

(defn- ws-option
  [active {:keys [path label reachable?]}]
  [:option (cond-> {:value path :title path}
             (= path (:path active)) (assoc :selected true))
   (str label (when-not reachable? " (unreachable)"))])

(defn- add-workspace-form
  "Native <details> disclosure (ladder rung b) holding the add-workspace form
   (US5). Opens itself when a submission failed so the message naming the
   failed check (FR-016) is visible with the rejected value still in place."
  [{:keys [add-error add-value]}]
  [:details.nav-add (when add-error {:open true})
   [:summary "add workspace"]
   [:form.nav-add-form {:method "post" :action "/workspace/add"}
    [:input {:type "text" :name "path" :placeholder "~/projects/my-project"
             :title "Directory containing .beads/ — ~ is expanded"
             :value (or add-value "")}]
    [:button {:type "submit"} "Add"]
    (when add-error [:span.nav-error add-error])]])

(defn top-nav
  "The nav bar. `workspaces` is the selectable list ({:path :label :reachable?}),
   `active` the active workspace or nil. opts: `:error` an optional
   registry-read problem to surface (e.g. a malformed config file);
   `:add-error`/`:add-value` feedback for a failed add-workspace submission."
  [workspaces active & [{:keys [error] :as opts}]]
  [:nav.top-nav
   [:span.nav-brand "Monocle"]
   [:form.nav-ws-form {:method "post" :action "/workspace/select"}
    [:label.nav-ws-label {:for "ws-select"} "Workspace"]
    (into [:select#ws-select
           {:name "ws"
            :title (:path active)
            "data-on:change" "el.form.requestSubmit()"}
           (when-not active
             [:option {:value "" :selected true :disabled true} "— choose —"])]
          (map #(ws-option active %) workspaces))
    ;; requestSubmit needs no JS glue; this button is the no-Datastar fallback
    [:noscript [:button {:type "submit"} "Go"]]]
   (add-workspace-form opts)
   (when error [:span.nav-warning error])])
