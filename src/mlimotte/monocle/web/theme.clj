(ns mlimotte.monocle.web.theme
  "The page's color scheme — `theme` in the user's `local/monocle.json`.

   Three values, and the third is not a color: `\"light\"`, `\"dark\"`, and
   `\"system\"` (\"follow the OS\"). Which one a person wants is not derivable
   from anything Monocle can see, so it is configuration, read on every request
   like the workspace list beside it (ui-conventions.md §12).

   **The whole mechanism is one attribute on `<html>`.** `app.css` holds no
   color literal — every one comes from a token in `tokens.css` — so a second
   palette under `[data-theme=\"dark\"]` re-skins the entire app, and the same
   attribute simultaneously flips Pico, whose dark rules Monocle would
   otherwise have to fight. Nothing else in the codebase branches on the theme.

   **`\"system\"` means the attribute is ABSENT, not `data-theme=\"system\"`.**
   Pico's auto rule is `@media (prefers-color-scheme: dark) { :root:not([data-theme]) }`
   — it matches on the attribute being missing, so any value at all pins the
   page to light. `tokens.css` mirrors that selector exactly. This is why
   `html-attrs` returns a map to merge rather than a string to stamp.

   `normalize` is the ONE gate: the value reaches an HTML attribute, so it is
   turned into a member of a closed set here and re-checked nowhere."
  (:require [clojure.string :as string]))

(def default
  "The theme when the config says nothing. `\"light\"` rather than `\"system\"`:
   it is what every page rendered before the setting existed, and a default
   that changes an unconfigured user's colors when their OS flips is a
   surprise the setting was supposed to put them in charge of."
  "light")

(def ^:private known
  "Accepted spellings → the canonical theme. `\"auto\"` is admitted alongside
   `\"system\"` because both are what people call it, and a config that
   silently does nothing over a synonym is the failure this setting must not
   have."
  {"light"  "light"
   "dark"   "dark"
   "system" "system"
   "auto"   "system"})

(defn normalize
  "The raw `theme` value out of the config file → `\"light\"`, `\"dark\"` or
   `\"system\"`. Anything unrecognised — a typo, a nil, a map — falls back to
   `default` rather than throwing: this is a hand-edited file, and a bad theme
   must cost the user their colors, never their page."
  [declared]
  (get known (string/lower-case (string/trim (str declared))) default))

(defn html-attrs
  "`<html>` attributes for a normalized theme: `{:data-theme \"dark\"}`,
   `{:data-theme \"light\"}`, or — for `\"system\"` — nothing at all, which is
   the only spelling both Pico and `tokens.css` read as \"follow the OS\"."
  [theme]
  (if (= "system" theme)
    {}
    {:data-theme theme}))
