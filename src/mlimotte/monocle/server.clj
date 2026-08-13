(ns mlimotte.monocle.server
  "HTTP server — integrant-managed http-kit with reitit routing. The route table
   is built once from the component context (`make-handler`); handler bodies
   hot-reload through var refs, but changing a route's SHAPE needs a restart
   (`(reset)`)."
  (:require [integrant.core :as ig]
            [muuntaja.core :as m]
            [mlimotte.monocle.web.views :as views]
            [org.httpkit.server :as hk]
            [reitit.coercion.malli]
            [reitit.dev.pretty]
            [reitit.ring :as ring]
            [reitit.ring.coercion :as coercion]
            [reitit.ring.middleware.exception :as exception]
            [reitit.ring.middleware.muuntaja :as muuntaja]
            [reitit.ring.middleware.parameters :as parameters]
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
  "Build the ring handler. `ctx` is the integrant component map for :http/server."
  [_ctx]
  (-> (ring/ring-handler
       (ring/router
        [["/" {:get {:handler #'views/home-page}}]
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
                                  muuntaja/format-middleware
                                  coercion/coerce-exceptions-middleware
                                  coercion/coerce-request-middleware
                                  coercion/coerce-response-middleware]}
         :exception reitit.dev.pretty/exception})
       (ring/routes
        (ring/redirect-trailing-slash-handler)
        (ring/create-default-handler)))
      wrap-request-log))

(defmethod ig/init-key :http/server [_ {:keys [port] :as ctx}]
  (let [server (hk/run-server (make-handler ctx) {:port port})]
    (log/log! {:level :info :data {:msg "HTTP server started" :port port}})
    server))

(defmethod ig/halt-key! :http/server [_ stop-fn]
  (when stop-fn
    (stop-fn :timeout 100)
    (log/log! {:level :info :data {:msg "HTTP server stopped"}})))
