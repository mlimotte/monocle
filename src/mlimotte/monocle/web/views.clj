(ns mlimotte.monocle.web.views
  "Server-rendered HTML: the page shell every Monocle page wraps itself in, plus
   the placeholder home page. Rendering only — no data access, no business logic."
  (:require [hiccup.util :as hu]
            [hiccup2.core :as h]
            [mlimotte.monocle.web.assets :as assets]))

(def ^:private pico-cdn
  "https://cdn.jsdelivr.net/npm/@picocss/pico@2/css/pico.classless.min.css")

(defn page-shell
  "Wrap body content in a full HTML document: Pico classless for base typography,
   then the Monocle token layer + stylesheet, then Datastar."
  [title & body]
  (str
   (h/html
    (hu/raw-string "<!DOCTYPE html>")
    [:html {:lang "en" :data-theme "light"}
     [:head
      [:meta {:charset "utf-8"}]
      [:meta {:name "viewport" :content "width=device-width, initial-scale=1"}]
      [:title title]
      [:link {:rel "stylesheet" :href pico-cdn}]
      [:link {:rel "stylesheet" :href (assets/asset-href "/css/tokens.css")}]
      [:link {:rel "stylesheet" :href (assets/asset-href "/css/app.css")}]
      [:script {:type "module" :src assets/datastar-cdn}]]
     [:body.monocle-shell
      [:main
       [:h1 title]
       body]]])))

(defn render-html
  "Ring response wrapping `body` in the page shell."
  [title & body]
  {:status  200
   :headers {"Content-Type" "text/html; charset=utf-8"}
   :body    (apply page-shell title body)})

(defn home-page
  "Placeholder landing page — proof the shell, assets, and Datastar all load."
  [_req]
  (render-html "Monocle"
               [:p.muted "A viewer for Beads."]
               [:p "Nothing to see yet — scaffolding only."]))
