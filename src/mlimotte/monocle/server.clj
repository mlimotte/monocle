(ns mlimotte.monocle.server
  "HTTP server — integrant-managed http-kit with reitit routing. The route table
   is built once from the component context (`make-handler`); handler bodies
   hot-reload through var refs, but changing a route's SHAPE needs a restart
   (`(reset)`)."
  (:require [integrant.core :as ig]
            [muuntaja.core :as m]
            [mlimotte.monocle.web.activity :as activity]
            [mlimotte.monocle.web.graph :as graph]
            [mlimotte.monocle.web.views :as views]
            [mlimotte.monocle.web.writes :as writes]
            [org.httpkit.server :as hk]
            [reitit.coercion.malli]
            [reitit.dev.pretty]
            [reitit.ring :as ring]
            [reitit.ring.coercion :as coercion]
            [reitit.ring.middleware.exception :as exception]
            [reitit.ring.middleware.muuntaja :as muuntaja]
            [reitit.ring.middleware.parameters :as parameters]
            [ring.middleware.cookies :as cookies]
            [taoensso.telemere :as log]))

(defn- wrap-request-log
  "Log every request. A normal 2xx/3xx is just a URL — DEBUG; surface only the
   interesting ones: client errors WARN, server errors ERROR."
  [handler]
  (fn [req]
    (let [start   (System/currentTimeMillis)
          resp    (handler req)
          elapsed (- (System/currentTimeMillis) start)
          status  (:status resp)
          level   (cond (nil? status)   :info
                        (>= status 500) :error
                        (>= status 400) :warn
                        :else           :debug)]
      (log/log! {:level level
                 :data  {:msg    "http"
                         :method (name (:request-method req))
                         :uri    (:uri req)
                         :status status
                         :ms     elapsed}})
      resp)))

(def ^:private muuntaja-instance
  (m/create (assoc-in m/default-options
                      [:formats "application/json" :encoder-opts :pretty] true)))

(defn make-handler
  "Build the ring handler. `ctx` is the integrant component map for
   :http/server — handlers receive it from this closure (Principle II).
   Handler BODIES hot-reload via the var refs; adding or reshaping a route
   needs (reset)."
  [ctx]
  (-> (ring/ring-handler
       (ring/router
        [["/" {:get {:handler (fn [req] (#'views/list-page ctx req))}}]
         ["/grid" {:get {:handler (fn [req] (#'views/grid-fragment ctx req))}}]
         ["/panel" {:get {:handler (fn [req] (#'views/panel-fragment ctx req))}}]
         ;; 002 writes. GET opens/closes an editor (a read: html), POST commits
         ;; it (SSE — one response patches the element AND clears the editor's
         ;; signals).
         ;;
         ;; /issue/field OVERLAPS /issue/:id, and reitit refuses to build a
         ;; router with an unacknowledged conflict — it throws at server start,
         ;; not at match time. `:conflicting true` says the overlap is
         ;; deliberate; reitit's trie then prefers the STATIC segment, so
         ;; /issue/field reaches the editor and /issue/anything-else reaches the
         ;; page. The consequence is that no issue whose id is literally
         ;; "field" can be opened full-page — bd ids are <prefix>-<hash>, so
         ;; that id cannot occur.
         ["/issue/field" {:conflicting true
                          :get  {:handler (fn [req] (#'writes/field-fragment ctx req))}
                          :post {:handler (fn [req] (#'writes/commit-field ctx req))}}]
         ["/issue/label" {:conflicting true
                          :get  {:handler (fn [req] (#'writes/label-editor ctx req))}
                          :post {:handler (fn [req] (#'writes/label-op ctx req))}}]
         ["/issue/comment" {:conflicting true
                            :post {:handler (fn [req] (#'writes/comment-add ctx req))}}]
         ["/issue/create" {:conflicting true
                           :get  {:handler (fn [req] (#'writes/create-fragment ctx req))}
                           :post {:handler (fn [req] (#'writes/create-issue ctx req))}}]
         ;; the DRAFT's labels: a set the server computes before the issue it
         ;; belongs to exists (ui-conventions §11)
         ["/issue/create/label"
          {:post {:handler (fn [req] (#'writes/create-label-op ctx req))}}]
         ["/issue/close" {:conflicting true
                          :post {:handler (fn [req] (#'writes/close-issue ctx req))}}]
         ["/issue/:id" {:conflicting true
                        :get {:handler (fn [req] (#'views/issue-page ctx req))}}]
         ;; The graph page (monocle-8rd). Same shape as / and /grid: a page and
         ;; the one fragment its toolbar refetches. "/graph/grid" is what
         ;; `grid/grid-url` names for this base — the shared toolbar builds the
         ;; URL, so the route follows its convention rather than the other way.
         ["/graph" {:get {:handler (fn [req] (#'graph/page ctx req))}}]
         ["/graph/grid" {:get {:handler (fn [req] (#'graph/fragment ctx req))}}]
         ;; The workspace activity feed (monocle-4r7). No fragment endpoint:
         ;; nothing on it morphs, so it is a plain page with plain links.
         ["/activity" {:get {:handler (fn [req] (#'activity/page ctx req))}}]
         ["/workspace/select" {:post {:handler (fn [req] (#'views/select-workspace ctx req))}}]
         ["/workspace/add" {:post {:handler (fn [req] (#'views/add-workspace ctx req))}}]
         ["/healthz" {:get {:handler (fn [_] {:status 200 :body "ok"})}}]
         ["/assets/*" (ring/create-resource-handler {:root "public"})]]
        {:data      {:muuntaja   muuntaja-instance
                     :coercion   reitit.coercion.malli/coercion
                     :middleware [(exception/create-exception-middleware
                                   (merge exception/default-handlers
                                          {::exception/default
                                           (fn [e _]
                                             (log/log! {:level :error :error e
                                                        :data  {:msg "Unhandled exception"}})
                                             {:status 500 :body {:error "Internal server error"}})}))
                                  parameters/parameters-middleware
                                  cookies/wrap-cookies
                                  muuntaja/format-middleware
                                  coercion/coerce-exceptions-middleware
                                  coercion/coerce-request-middleware
                                  coercion/coerce-response-middleware]}
         :exception reitit.dev.pretty/exception})
       (ring/routes
        (ring/redirect-trailing-slash-handler)
        (ring/create-default-handler)))
      wrap-request-log))

(defmethod ig/init-key :http/server [_ {:keys [port ip] :as ctx}]
  ;; :ip must be explicit: http-kit defaults to 0.0.0.0, and the loopback bind
  ;; is the only security control Monocle has (FR-027).
  (let [server (hk/run-server (make-handler ctx) {:port port :ip ip})]
    (log/log! {:level :info :data {:msg "HTTP server started" :port port :ip ip}})
    server))

(defmethod ig/halt-key! :http/server [_ stop-fn]
  (when stop-fn
    (stop-fn :timeout 100)
    (log/log! {:level :info :data {:msg "HTTP server stopped"}})))
