(ns mlimotte.monocle.web.grid-test
  "The generic grid engine's rendered output: query strings and fetch
   expressions (every value URL-encoded), sort headers, pagination, and the
   morph-target stamp."
  (:require [clojure.string :as string]
            [clojure.test :refer [deftest is testing]]
            [hiccup2.core :as h]
            [java-time.api :as jt]
            [mlimotte.monocle.web.grid :as grid])
  (:import (java.net URLDecoder)))

(def ^:private now (jt/instant "2026-08-13T12:00:00Z"))

(defn- render [hiccup] (str (h/html hiccup)))

;; ── status-aware date column (FR-002b/c) ────────────────────────────────────

(deftest date-cell-names-its-event
  ;; the cell renders the event name stacked above the relative time
  (let [t     #(jt/instant %)
        txt   (fn [i] (render (grid/date-cell now i)))
        names (fn [out event rel]
                (and (string/includes? out (str ">" event "</span>"))
                     (string/includes? out (str ">" rel "</span>"))))]
    (is (names (txt {:closed-at (t "2026-08-10T12:00:00Z")}) "closed" "3d ago"))
    (is (names (txt {:started-at (t "2026-08-11T12:00:00Z")
                     :created-at (t "2026-01-01T00:00:00Z")}) "started" "2d ago"))
    (is (names (txt {:created-at (t "2026-07-09T12:00:00Z")}) "created" "5w ago"))
    (testing "fallback chain labels what it actually shows (FR-002c)"
      (is (names (txt {:status "closed" ; closed but no closed_at
                       :started-at (t "2026-08-10T12:00:00Z")
                       :created-at (t "2026-01-01T00:00:00Z")})
                 "started" "3d ago")))
    (testing "a future date never renders a negative age"
      (let [out (txt {:created-at (t "2026-08-16T12:00:00Z")})]
        (is (names out "created" "in 3d"))
        (is (not (re-find #"in -|-\d+[a-z] ago" out)) "no \"in -3d\"")))
    (testing "the absolute timestamp stays inspectable on the title attribute"
      (is (string/includes? (txt {:closed-at (t "2026-08-10T12:00:00Z")})
                            "title=\"2026-08-10T12:00:00Z\"")))))

;; ── label pills (FR-002a) ───────────────────────────────────────────────────

(deftest label-pills-are-discrete-badges
  (let [out (render (grid/label-pills nil ["US1" "setup"]))]
    (is (= 2 (count (re-seq #"label-pill\"" out))) "one badge per label")
    (is (not (string/includes? out "US1, setup")) "not a comma-joined string")))

(deftest no-labels-renders-nothing
  (is (nil? (grid/label-pills nil nil)) "bd omits the key entirely — no placeholder")
  (is (nil? (grid/label-pills nil []))))

(deftest label-text-is-escaped
  (is (string/includes? (render (grid/label-pills nil ["<script>"])) "&lt;script&gt;")))

(deftest a-pinned-label-is-marked-and-sorted-first-in-the-list-too
  (let [out (render (grid/label-pills [{:name "polish" :color "#f5c542"}]
                                      ["setup" "polish"]))]
    (is (string/includes? out "label-pill pinned"))
    (is (string/includes? out "--mc-pill-bg:#f5c542"))
    (is (< (string/index-of out "polish") (string/index-of out "setup")))))

;; ── tree depth classes (FR-002d) ────────────────────────────────────────────

(deftest depth-classes-not-inline-styles
  (is (= "grid-row depth-0" (grid/depth-class {})))
  (is (= "grid-row depth-2" (grid/depth-class {:depth 2})))
  (let [out (render (grid/render-grid
                     {:grid-id "g" :columns [{:key :id :header "Id" :render :id}]
                      :rows [{:id "a" :depth 0} {:id "a.1" :depth 1}]
                      :row-attrs (fn [r] {:class (grid/depth-class r)})}))]
    (is (string/includes? out "depth-1"))
    (is (not (string/includes? out "style=")) "no inline styles (Principle VII)")))

;; ── query-string encoding (Principle VI — XSS-load-bearing) ────────────────
;; These strings embed in hrefs AND inside single-quoted JS string literals in
;; data-on:* attributes, where a raw quote is reflected XSS.

(deftest query-string-encodes-every-parameter
  (let [hostile "'</a><script>alert(1)</script>&\\\"x"
        qs      (grid/query-string {:q hostile :status "open" :page 1}
                                   [{:param :label}])]
    (testing "no dangerous character survives raw"
      (is (not (string/includes? qs "'")))
      (is (not (string/includes? qs "<")))
      (is (not (string/includes? qs "\\")))
      (is (not (string/includes? qs "\""))))
    (testing "the value round-trips through URL decoding"
      (let [decoded (-> qs
                        (string/replace #"^\?" "")
                        (string/split #"&")
                        (->> (map #(string/split % #"=" 2))
                             (into {})))]
        (is (= hostile (URLDecoder/decode ^String (get decoded "q") "UTF-8")))))))

(deftest query-string-drops-blank-params
  (is (nil? (grid/query-string {} nil)))
  (is (= "?page=2" (grid/query-string {:page 2 :q "" :status nil} nil)))
  (is (= "?q=a&page=1&label=x"
         (grid/query-string {:q "a" :page 1 :label "x"} [{:param :label}]))
      "extra filters append after the standard params"))

(deftest hostile-issue-id-safe-in-generated-expressions
  ;; the id enters a JS expression via cheshire in views/issue-row-attrs; the
  ;; grid engine's own contribution is that fetch-js/hrefs stay URL-encoded
  (let [expr (grid/fetch-js "/" "$gpage=1;" [{:param :label :signal "glabel"}])]
    (is (string/includes? expr "encodeURIComponent($glabel||'')")
        "signal values are URI-encoded client-side before entering the URL")))
