(ns mlimotte.monocle.web.datastar
  "Datastar<->Ring transport, BOTH directions. Nothing here is page-specific.

   Reads (fragments, editor opens, cancels) are plain request/response:
   `html-fragment` returns text/html and Datastar morphs each top-level
   element by its id.

   Writes are SSE (`sse-response` + `patch!`), because a commit has to patch an
   element AND clear that editor's signals in one response — patch the element
   alone and the next fragment re-applies the stale pending value; do it as two
   round-trips and they can interleave with a concurrent change. That is the
   case ui-conventions.md §4 reserves SSE for (docs/decisions.md 2026-08-15).

   `contentType: 'form'` is never used: it swaps the signals payload for form
   fields, which silently loses pending edits."
  (:require [cheshire.core :as cheshire]
            [clojure.string :as string]
            [hiccup2.core :as h]
            [starfederation.datastar.clojure.adapter.http-kit :as hk-sse]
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

;; --- the write side: SSE ----------------------------------------------------

(defn patch!
  "Apply one write's worth of patches to an open SSE generator `gen`:

     :elements  seq of hiccup top-level elements — each morphed by ITS OWN id,
                so every one of them needs a stable id, exactly as for
                `html-fragment`. nils are dropped, so a caller can build the
                seq with `when`.
     :signals   {signal-name value} — JSON Merge Patch. A **nil value REMOVES
                the signal**, which is what clearing an editor means: removed,
                the next `data-signals__ifmissing` seed applies again, whereas
                a signal set to \"\" would leave a re-opened editor blank.

   Both go out under the generator's lock, so a concurrent write cannot
   interleave its events between this one's elements and its signals. Returns
   `gen`."
  [gen {:keys [elements signals]}]
  (d*/lock-sse! gen
                (when-let [els (not-empty (remove nil? elements))]
                  (d*/patch-elements! gen (str (h/html els))))
                (when (seq signals)
                  (d*/patch-signals! gen (cheshire/generate-string signals))))
  gen)

(defn sse-response
  "SSE response for `req` that hands the open generator to `(f gen)` and closes
   it when `f` returns — the connection stays open until closed, so the close
   lives here rather than in every write handler.

   `->response` defaults to the http-kit adapter; tests pass
   `starfederation.datastar.clojure.adapter.test/->sse-response`, which records
   the events instead of sending them. The callback key is the SDK's own
   namespaced keyword (`hk-sse/on-open`), not a bare `:on-open` — a plain
   keyword is silently ignored and the adapter then NPEs on a nil callback."
  ([req f] (sse-response hk-sse/->sse-response req f))
  ([->response req f]
   (->response req {hk-sse/on-open (fn [gen] (d*/with-open-sse gen (f gen)))})))
