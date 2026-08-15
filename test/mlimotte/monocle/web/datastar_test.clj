(ns mlimotte.monocle.web.datastar-test
  "Transport-only tests: no bd, no server. The SSE side is exercised through
   the SDK's test adapter, which records events instead of sending them."
  (:require [clojure.string :as string]
            [clojure.test :refer [deftest is testing]]
            [mlimotte.monocle.web.datastar :as datastar]
            [starfederation.datastar.clojure.adapter.test :as d*-test]))

(defn- sse-events
  "Run `f` against a recording generator and return the raw event strings."
  [f]
  (-> (datastar/sse-response d*-test/->sse-response {} f) :body deref))

(deftest patch-elements-and-signals
  (testing "one response carries both the element and the signal patch"
    (let [events (sse-events #(datastar/patch! % {:elements [[:div#fld-title-6d "ok"]]
                                                  :signals  {"ed_title_6d" nil}}))
          all    (string/join "\n" events)]
      (is (= 2 (count events)))
      (is (string/includes? all "datastar-patch-elements"))
      (is (string/includes? all "<div id=\"fld-title-6d\">ok</div>"))
      (is (string/includes? all "datastar-patch-signals"))
      ;; a nil value must reach the wire as JSON null — that REMOVES the
      ;; signal, so the next data-signals__ifmissing seed applies again
      (is (string/includes? all "{\"ed_title_6d\":null}")))))

(deftest patch-drops-nil-elements
  (testing "nil elements are dropped so callers can build the seq with `when`"
    (is (= 1 (count (sse-events #(datastar/patch! % {:elements [nil [:p#a "a"] nil]})))))
    (is (empty? (sse-events #(datastar/patch! % {:elements [nil] :signals {}}))))))

(deftest patch-many-elements-one-event
  (testing "several top-level elements ride one patch-elements event"
    (let [all (string/join (sse-events #(datastar/patch!
                                         % {:elements [[:div#issue-panel] [:div#notice "closed"]]})))]
      (is (string/includes? all "id=\"issue-panel\""))
      (is (string/includes? all "id=\"notice\"")))))

(deftest read-signals-shapes
  (testing "POST body already consumed by muuntaja"
    (is (= {"gq" "x"} (datastar/read-signals {:body-params {:gq "x"}}))))
  (testing "GET query param"
    (is (= {"ed_title_6d" "new"}
           (datastar/read-signals {:request-method :get
                                   :query-params  {"datastar" "{\"ed_title_6d\":\"new\"}"}}))))
  (testing "malformed or non-object input never throws"
    (is (= {} (datastar/read-signals {:request-method :get
                                      :query-params  {"datastar" "{not json"}})))
    (is (= {} (datastar/read-signals {:request-method :get
                                      :query-params  {"datastar" "[1,2]"}})))
    (is (= {} (datastar/read-signals {:request-method :get})))))
