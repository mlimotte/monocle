(ns mlimotte.monocle.web.datastar
  "Datastar<->Ring transport helpers. Plain request/response: text/html
   responses morph elements by id, application/json responses patch signals
   (JSON Merge Patch). Nothing here is page-specific."
  (:require [cheshire.core :as cheshire]
            [clojure.string :as string]
            [hiccup2.core :as h]
            [starfederation.datastar.clojure.api :as d*]))

(defn read-signals
  "Datastar signals from a ring request as a {string-name value} map.
   GET actions carry signals in the `datastar` query param (a string); POST
   carries a JSON body — which muuntaja's format middleware may have already
   consumed into :body-params (keyword keys). Nil/blank/malformed/non-object
   JSON -> {} (a crafted `datastar` param must not 500 the handler)."
  [request]
  (let [parsed (or (:body-params request)
                   (let [raw (d*/get-signals request)
                         s   (if (string? raw) raw (some-> raw slurp))]
                     (when-not (string/blank? s)
                       (try (cheshire/parse-string s)
                            (catch com.fasterxml.jackson.core.JsonProcessingException _ nil)))))]
    (if (map? parsed) (update-keys parsed name) {})))

(defn html-fragment
  "text/html response for hiccup element(s); Datastar morphs each top-level
   element into the DOM by its id, so every top-level element MUST carry a
   stable id (a fragment with no id silently no-ops)."
  [& elements]
  {:status  200
   :headers {"Content-Type" "text/html; charset=utf-8"}
   ;; h/html is a macro: hand it the runtime seq (hiccup renders seqs in order)
   :body    (str (h/html elements))})
