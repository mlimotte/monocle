(ns mlimotte.monocle.web.theme-test
  "The `theme` setting end to end: the config file's raw value, the one gate
   that turns it into an attribute, and the stylesheet contract that attribute
   depends on. No real bd — the page renders its error state, which still
   carries the shell."
  (:require [cheshire.core :as json]
            [clojure.java.io :as io]
            [clojure.string :as string]
            [clojure.test :refer [deftest is testing]]
            [mlimotte.monocle.web.theme :as theme]
            [mlimotte.monocle.web.views :as views])
  (:import (java.nio.file Files)
           (java.nio.file.attribute FileAttribute)))

(deftest normalize-admits-three-themes-and-nothing-else
  (is (= "light" (theme/normalize "light")))
  (is (= "dark" (theme/normalize "dark")))
  (is (= "system" (theme/normalize "system")))
  (testing "\"auto\" is the other word people use for it"
    (is (= "system" (theme/normalize "auto"))))
  (testing "a hand-edited file gets case and whitespace forgiven"
    (is (= "dark" (theme/normalize "Dark")))
    (is (= "dark" (theme/normalize "  DARK  "))))
  (testing "anything else falls back rather than throwing — a typo must cost
            the colors, never the page"
    (is (= theme/default (theme/normalize nil)))
    (is (= theme/default (theme/normalize "")))
    (is (= theme/default (theme/normalize "darkk")))
    (is (= theme/default (theme/normalize {:mode "dark"})))
    (is (= theme/default (theme/normalize 42)))))

(deftest the-unconfigured-page-keeps-the-colors-it-had
  ;; The default is light, not system: a default that repaints an unconfigured
  ;; user's app when their OS flips is the surprise the setting exists to fix.
  (is (= "light" theme/default))
  (is (= {:data-theme "light"} (theme/html-attrs (theme/normalize nil)))))

(deftest system-is-spelled-by-the-attribute-being-absent
  ;; Pico's auto rule is `:root:not([data-theme])` and tokens.css mirrors it —
  ;; ANY value at all, `data-theme="system"` included, pins the page to light.
  (is (= {} (theme/html-attrs "system")))
  (is (= {:data-theme "dark"} (theme/html-attrs "dark")))
  (is (= {:data-theme "light"} (theme/html-attrs "light")))
  (testing "so the rendered document carries no data-theme under system"
    (let [html (views/page-shell {:theme "system"} "Monocle" [:p "b"])]
      (is (re-find #"<html[^>]*lang=\"en\"" html))
      (is (not (string/includes? html "data-theme"))))))

(deftest the-shell-stamps-the-configured-theme-on-html
  ;; One attribute is the whole mechanism: it selects the dark half of every
  ;; token AND flips Pico. Nothing else in the codebase branches on the theme.
  (doseq [[configured expected] [["dark" "dark"] ["light" "light"]
                                 ["Dark" "dark"] [nil "light"] ["bogus" "light"]]]
    (is (re-find (re-pattern (str "<html[^>]*data-theme=\"" expected "\""))
                 (views/page-shell {:theme configured} "Monocle" [:p "b"]))
        (str "theme " (pr-str configured)))))

(defn- ctx-with-theme
  "A handler context whose config file declares `theme`, or none at all."
  [declared]
  (let [dir (str (Files/createTempDirectory "monocle-theme-test" (make-array FileAttribute 0)))
        f   (str dir "/monocle.json")]
    (spit f (json/generate-string
             (cond-> {:version 1 :workspaces []}
               declared (assoc :theme declared))))
    {:beads/client       {:bd-bin "/nonexistent/monocle-test-bd" :timeout-ms 1000}
     :workspace/registry {:file f :default-workspace "/nonexistent/monocle-test-launch"}
     :page-size          40}))

(deftest the-setting-reaches-a-real-page-without-a-restart
  ;; It rides on the parse `resolve-request` already does per request — the
  ;; same one the workspace list comes off — so an edit shows up on the next
  ;; navigation, exactly like adding a workspace does.
  (doseq [[declared expected] [["dark" "data-theme=\"dark\""]
                               ["light" "data-theme=\"light\""]
                               [nil "data-theme=\"light\""]]]
    (is (string/includes? (:body (views/list-page (ctx-with-theme declared)
                                                  {:query-params {} :cookies {}}))
                          expected)
        (str "theme " (pr-str declared))))
  (testing "and the standalone issue page reads the same setting"
    (is (string/includes?
         (:body (views/issue-page (ctx-with-theme "dark")
                                  {:query-params {} :cookies {} :path-params {:id "mono-1"}}))
         "data-theme=\"dark\"")))
  (testing "system leaves the attribute off both pages"
    (is (not (string/includes?
              (:body (views/list-page (ctx-with-theme "system")
                                      {:query-params {} :cookies {}}))
              "data-theme")))))

;; ---------------------------------------------------------------------------
;; The stylesheet side of the same contract
;; ---------------------------------------------------------------------------

(def ^:private tokens (delay (slurp (io/resource "public/css/tokens.css"))))
(def ^:private app-css (delay (slurp (io/resource "public/css/app.css"))))

(deftest every-color-token-carries-both-halves
  ;; The palette is not duplicated into a second block, so a token added with
  ;; one value is visibly half-written instead of silently light-only.
  (let [decls (re-seq #"(?m)^\s*(--mc-[a-z0-9-]+):\s*([^;]+);" @tokens)
        color? (fn [[_ _ v]] (re-find #"#[0-9a-f]{3,8}|\brgba?\(" v))
        ;; the two exceptions, each documented at its definition
        exempt #{"--mc-pill-ink-light" "--mc-pill-ink-dark" "--mc-select-caret"}]
    (doseq [[_ n v :as d] decls
            :when (and (color? d) (not (exempt n)))]
      (is (string/starts-with? v "light-dark(")
          (str n " has a literal color that does not switch with the theme")))))

(deftest the-caret-is-the-only-token-a-rule-has-to-switch
  ;; It cannot use light-dark(): its stroke is baked into a data URI. Both
  ;; dark selectors must define it — pinned dark, and system-following dark.
  (is (re-find #"(?s):root\[data-theme=\"dark\"\]\s*\{[^}]*--mc-select-caret" @tokens))
  (is (re-find #"(?s)prefers-color-scheme:\s*dark.*?:root:not\(\[data-theme\]\)\s*\{[^}]*--mc-select-caret"
               @tokens))
  (testing "and both dark carets use the dark muted-fg ink"
    (is (= 2 (count (re-seq #"stroke='%238b93a3'" @tokens))))))

(deftest app-css-still-holds-no-color-of-its-own
  ;; The whole reason one attribute re-skins the app: a literal here would keep
  ;; its light value in dark mode, and only that one component would look wrong.
  (is (empty? (re-seq #"#[0-9a-fA-F]{3,8}\b|\brgba?\(" @app-css))))

(deftest the-scheme-is-pinned-for-both-explicit-themes
  ;; light-dark() reads the USED color-scheme, so tokens.css declares it itself
  ;; rather than inheriting whatever Pico's cascade happens to leave behind.
  (is (re-find #"(?s):root\s*\{[^}]*color-scheme:\s*light dark" @tokens))
  (is (re-find #":root\[data-theme=\"light\"\]\s*\{\s*color-scheme:\s*light" @tokens))
  (is (re-find #":root\[data-theme=\"dark\"\]\s*\{\s*color-scheme:\s*dark" @tokens)))
