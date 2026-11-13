package io.kest.clojure

import clojure.java.api.Clojure
import io.kest.core.ModuleDescriptor
import io.kest.http.KestHttp
import io.kest.http.jdk.JdkHttpAdapter
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import kotlin.test.*

/** A Clojure application, defined as data and functions, loaded and served for real. */
class ClojureAppTest {
    private val app = """
        (ns demo.app
          (:require [kest.core :as kest])
          (:import [io.kest.json.jackson JacksonJsonModule]))
        (definterface App)
        (deftype Counter [^java.util.concurrent.atomic.AtomicInteger n])
        (deftype CounterCtl [^Counter counter])
        (def module
          (kest/module App
            {:imports [JacksonJsonModule]
             :providers [{:type Counter :factory (fn [_] (Counter. (java.util.concurrent.atomic.AtomicInteger.)))}]
             :controllers [{:type CounterCtl :path "/count" :factory (fn [r] (CounterCtl. (kest/get r Counter)))
                            :routes [{:method :get :path "/{name}" :handler (fn [self ctx] {:name (kest/path ctx "name") :tag (kest/query ctx "tag")})}
                                     {:method :post :path "" :status 201
                                      :handler (fn [self ctx] {:n (.incrementAndGet (.n (.counter ^CounterCtl self))) :got (get (kest/body-as ctx java.util.Map) "x")})}]}]}))
    """

    @Test fun `a clojure module is served over real http`() {
        Clojure.`var`("clojure.core", "load-string").invoke(app)
        val module = Clojure.`var`("clojure.core", "deref").invoke(Clojure.`var`("demo.app", "module")) as ModuleDescriptor
        val container = io.kest.core.Kest.run(module)
        val server = KestHttp.start(container, JdkHttpAdapter(0))
        try {
            val http = HttpClient.newHttpClient()
            fun call(m: String, p: String, body: String? = null) = http.send(HttpRequest.newBuilder(URI("http://localhost:${server.port}$p")).header("Content-Type", "application/json")
                .method(m, if (body == null) HttpRequest.BodyPublishers.noBody() else HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString())
            val get = call("GET", "/count/ada?tag=t")
            assertEquals(200, get.statusCode(), get.body()); assertTrue(get.body().contains("ada") && get.body().contains("\"t\""), get.body())
            val post = call("POST", "/count", """{"x":"hi"}""")
            assertEquals(201, post.statusCode(), post.body()); assertTrue(post.body().contains("\"n\":1") && post.body().contains("hi"), post.body())
            assertTrue(call("POST", "/count", "{}").body().contains("\"n\":2"))
            assertEquals(404, call("GET", "/nope").statusCode())
        } finally { server.stop(); container.close() }
    }
}
