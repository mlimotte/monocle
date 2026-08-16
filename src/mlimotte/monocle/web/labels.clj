(ns mlimotte.monocle.web.labels
  "Pinned labels — the handful a user's workflows actually turn on
   (`pinnedLabels` in the user's `local/monocle.json`), among the many Beads
   labels created ad hoc. Which ones are significant varies per user, so the
   list is configuration; this namespace is everything the UI does with it.

   **Rendering only, and it knows nothing about bd.** Two jobs:

   1. **The pill.** A pinned label renders with its own tokens, and a
      configured color overrides those tokens INLINE on the element. That is
      the data-driven case ui-conventions.md §7 licenses an inline style for:
      the value comes from a user's config file, so it cannot be a stylesheet
      rule. Custom properties cascade normally, so the inline pair beats the
      class rule without `!important`.

      The INK is computed from the background's luminance, never configured.
      A pill whose text cannot be read is not a color choice, it is a bug, and
      a config file has no way to know it made one.

   2. **The order.** Pinned labels come first everywhere labels are listed —
      the panel's quick-add selector, the list's label filter, and the pill row
      itself. In the choosers the split is a `<optgroup>` rather than mere
      position: \"these two are yours, the rest is what the workspace happens
      to hold\" is the whole point of the feature.

   `normalize` is the ONE gate: it takes the raw `pinnedLabels` value out of
   the user's `local/monocle.json` and is the only thing allowed to produce an
   entry the renderers below will trust. A color reaches a `style` attribute,
   so a CSS injection surface is exactly what a second, laxer path would open."
  (:require [clojure.string :as string]))

;; ---------------------------------------------------------------------------
;; The configured list — `pinnedLabels` in the user's config file
;; ---------------------------------------------------------------------------

(def ^:private hex-color-re
  "#rgb / #rgba / #rrggbb / #rrggbbaa, and nothing else. Hex ONLY, for two
   reasons: the value is rendered into a `style` attribute, so a form that can
   carry `;` or `(` is CSS injection rather than a color; and the pill picks
   its ink from the background's luminance, which only a hex value can be read
   for."
  #"(?i)#(?:[0-9a-f]{3,4}|[0-9a-f]{6}|[0-9a-f]{8})")

(defn- entry
  "One declared entry — `\"polish\"` or `{:name \"polish\" :color \"#f5c542\"}` —
   normalised. nil for a blank name; an unreadable color is DROPPED rather
   than rendered, so a typo costs the pill its color and never the label."
  [x]
  (let [{:keys [name color]} (if (map? x) x {:name x})
        nm (string/trim (str name))]
    (when-not (string/blank? nm)
      (cond-> {:name nm}
        (re-matches hex-color-re (str color))
        (assoc :color (string/lower-case (str color)))))))

(defn normalize
  "The raw `pinnedLabels` value → the vector every function below expects, in
   declaration order, first duplicate winning. Anything unusable is skipped
   rather than thrown on: this is a hand-edited file, and one bad entry must
   not cost the user the other five."
  [declared]
  (->> (if (sequential? declared) declared [])
       (keep entry)
       (reduce (fn [{:keys [seen out]} {:keys [name] :as l}]
                 (if (seen name)
                   {:seen seen :out out}
                   {:seen (conj seen name) :out (conj out l)}))
               {:seen #{} :out []})
       :out))

(defn by-name
  "{name → pinned entry}. Rendering a row's labels is a hot path; without the
   index every pill scans the whole pinned list."
  [pinned]
  (into {} (map (juxt :name identity)) pinned))

(defn- channels
  "The three 0–255 sRGB channels of a #rgb / #rgba / #rrggbb / #rrggbbaa color.
   Alpha is ignored — it composites against a background this code cannot see."
  [hex]
  (let [h      (subs hex 1)
        short? (<= (count h) 4)]
    (for [i (range 3)]
      (if short?
        (Integer/parseInt (str (nth h i) (nth h i)) 16)
        (Integer/parseInt (subs h (* 2 i) (+ 2 (* 2 i))) 16)))))

(defn light-bg?
  "Whether `hex` wants DARK ink. WCAG relative luminance, not a channel average
   — an average calls #ffff00 dark and puts white text on yellow. The 0.4
   threshold sits between the two ink tokens rather than at WCAG's black/white
   crossover (0.179): neither token is pure."
  [hex]
  (> (->> (map (fn [w c]
                 (let [s (/ c 255.0)]
                   (* w (if (<= s 0.03928)
                          (/ s 12.92)
                          (Math/pow (/ (+ s 0.055) 1.055) 2.4)))))
               [0.2126 0.7152 0.0722]
               (channels hex))
          (reduce +))
     0.4))

(defn pill-attrs
  "`<span>` attributes for one label pill, given the index from `by-name`. A
   pinned label takes the `pinned` class; a colored one ALSO carries the color
   as a local override of the pill's two custom properties."
  [idx label]
  (if-let [entry (get idx label)]
    (cond-> {:class "label-pill pinned"}
      (:color entry)
      (assoc :style (str "--mc-pill-bg:" (:color entry)
                         ";--mc-pill-fg:var(--mc-pill-ink-"
                         (if (light-bg? (:color entry)) "dark" "light") ")")))
    {:class "label-pill"}))

(defn pill
  "One label pill. `body` extends it — the panel's chips carry a remove
   control, the list's do not."
  [idx label & body]
  (into [:span (pill-attrs idx label) label] body))

(defn ordered
  "`labels` with the pinned ones first, in the order the config declares them;
   the rest keep the order they arrived in. Applied to the pill row too, not
   only the choosers — a significant label is worth seeing first wherever it
   is shown."
  [pinned labels]
  (let [rank (into {} (map-indexed (fn [i {:keys [name]}] [name i])) pinned)]
    ;; `sort` is stable, so everything unpinned shares one key and keeps the
    ;; order bd returned it in
    (sort-by #(rank % Long/MAX_VALUE) labels)))

(defn chooser-options
  "Grouped `<select>` options for a chooser that lists labels:

     [{:group \"Pinned\" :options [[value text] …]} …]

   `others` is whatever the caller found in use (the workspace's labels, or an
   editor's suggestions); a pinned label is never repeated there. `exclude`
   drops out of both groups — the panel passes the labels already on the issue,
   because offering to add one the issue already has is offering a no-op.

   A group with no members is omitted, so a workspace with no pinned config
   renders exactly what it rendered before."
  [pinned others & [exclude]]
  (let [ex     (set exclude)
        pnames (remove ex (map :name pinned))
        rest'  (->> others distinct sort (remove ex) (remove (set (map :name pinned))))
        group  (fn [g names] {:group g :options (mapv #(vector % %) names)})]
    (cond-> []
      (seq pnames) (conj (group "Pinned" pnames))
      (seq rest')  (conj (group "In use" rest')))))

(defn suggestion-values
  "Flat, pinned-first, de-duplicated label list for a `<datalist>` — which has
   no groups, so the ordering is the only signal available. Pinned values come
   from config, so they are offered even when the suggestion read never landed
   (002 FR-016c)."
  [pinned others & [exclude]]
  (let [ex (set exclude)]
    (->> (concat (map :name pinned)
                 (sort (distinct (remove string/blank? others))))
         distinct
         (remove ex)
         not-empty)))
