(ns kest.core
  "Kest for Clojure. Describe a module as data, with functions for the code:

     (definterface App)
     (kest/module App
       {:imports     [io.kest.json.jackson.JacksonJsonModule]
        :providers   [{:type Greeter :factory (fn [r] (Greeter.))}]
        :controllers [{:type GreetCtl :path \"/greet\" :factory (fn [r] (GreetCtl. (kest/get r Greeter)))
                       :routes [{:method :get :path \"/{name}\" :handler (fn [self ctx] {:message (str \"hello \" (kest/path ctx \"name\"))})}]}]})

   then (kest/run App)."
  (:refer-clojure :exclude [get run])
  (:require [clojure.walk :as walk])
  (:import [io.kest.reflect ModuleBuilder]
           [io.kest.core Kest Resolver Scope]
           [io.kest.http HttpMethod HttpContext]
           [java.util.function Function BiFunction]))

(def ^:private methods {:get HttpMethod/GET :post HttpMethod/POST :put HttpMethod/PUT :patch HttpMethod/PATCH :delete HttpMethod/DELETE})

(defn- fn1 [f] (reify Function (apply [_ a] (f a))))
(defn- fn2 [f] (reify BiFunction (apply [_ a b] (f a b))))

(defn module
  "Builds a module descriptor named by the class `id`. Keys: :imports (classes), :providers, :controllers, :global, :exports."
  [^Class id {:keys [imports providers controllers global exports]}]
  (let [b (ModuleBuilder. id)]
    (when (seq imports) (.imports b (into-array Class imports)))
    (when (seq exports) (.exports b (into-array Class exports)))
    (when global (.global b true))
    (doseq [{:keys [type factory scope]} providers]
      (if scope
        (.provide b ^Class type ^Scope scope (fn1 factory))
        (.provide b ^Class type (fn1 factory))))
    (doseq [{:keys [type path factory routes]} controllers]
      (.controller b ^Class type ^String (or path "") (fn1 factory)
                   (into-array io.kest.http.RouteDef
                               (for [{:keys [method path handler status name]} routes]
                                 (ModuleBuilder/route (clojure.core/get methods method) path (fn2 (fn [self ctx] (walk/stringify-keys (handler self ctx)))) (int (or status 0)) (or name ""))))))
    (.build b)))

(defn run "Starts the application: providers are created and controllers are registered, the way `Kest.run` does for a Kotlin module." [descriptor] (Kest/run descriptor))

(defn get "A provider by class." [^Resolver r ^Class type] (.get r ^kotlin.reflect.KClass (kotlin.jvm.internal.Reflection/getOrCreateKotlinClass type)))

(defn path "A path parameter of the request." [^HttpContext ctx name] (clojure.core/get (.getPathParams ctx) name))
(defn query "The first value of a query parameter, or nil." [^HttpContext ctx name] (first (clojure.core/get (.. ctx getRequest getQuery) name)))
(defn header "A request header, or nil." [^HttpContext ctx name] (.header (.getRequest ctx) name))
(defn body-as "The JSON request body decoded to `type` (a class), e.g. a Map." [^HttpContext ctx ^Class type] (.decode (.getCodec ctx) (.getBody (.getRequest ctx)) type))
