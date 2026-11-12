package plat

import io.kest.core.*
import io.kest.http.*
import io.kest.http.netty.NettyHttpAdapter
import io.kest.json.jackson.JacksonJsonModule
import io.kest.mailer.*
import io.kest.template.*
import io.kest.testing.*
import io.kest.graphql.useGraphQL
import io.kest.views.ViewsModule
import io.kest.views.freemarker.FreeMarkerEngine
import io.kest.views.thymeleaf.ThymeleafEngine
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import kotlin.test.*

data class Item(val name: String, val price: Int)
data class HomePage(val title: String, val items: List<Item>)

@Controller("/shop")
class ShopPages {
    @Get("/") @Render("home") fun home() = mapOf("title" to "Shop", "items" to listOf(Item("boots", 40), Item("socks", 5)), "owner" to mapOf("name" to "Ann"))
    @Get("/empty") @Render("home") fun empty() = HomePage("Empty", emptyList())          // an object works as a model too
    @Get("/missing") fun missing(): View = View("nope", mapOf("title" to "x"), status = 404)
    @Get("/escaped") @Render("home") fun escaped() = mapOf("title" to "<script>alert(1)</script>", "items" to emptyList<Item>())
}
@Module(imports = [JacksonJsonModule::class], controllers = [ShopPages::class]) class ShopModule

class ViewsTest {
    @Test fun `Mustache covers variables, sections, inverted sections, partials, paths, comments and delimiters`() {
        val e = MustacheEngine(TemplateLoader.inMemory(mapOf("p" to "[{{x}}]", "main" to "{{> p}}{{> p}}")))
        fun r(t: String, m: Map<String, Any?>) = e.renderString(t, m)
        assertEquals("a &amp; b &lt;i&gt; &quot;q&quot;", r("{{v}}", mapOf("v" to "a & b <i> \"q\"")))
        assertEquals("<i>", r("{{{v}}}", mapOf("v" to "<i>"))); assertEquals("<i>", r("{{&v}}", mapOf("v" to "<i>")))
        assertEquals("1-2-3-", r("{{#xs}}{{.}}-{{/xs}}", mapOf("xs" to listOf(1, 2, 3))))
        assertEquals("none", r("{{#xs}}x{{/xs}}{{^xs}}none{{/xs}}", mapOf("xs" to emptyList<Int>())))
        assertEquals("Ann/Pro", r("{{u.name}}/{{u.plan.title}}", mapOf("u" to mapOf("name" to "Ann", "plan" to mapOf("title" to "Pro")))))
        assertEquals("yes", r("{{#on}}yes{{/on}}{{#off}}no{{/off}}", mapOf("on" to true, "off" to false)))
        assertEquals("Ann:x,y,", r("{{#u}}{{name}}:{{#tags}}{{.}},{{/tags}}{{/u}}", mapOf("u" to mapOf("name" to "Ann", "tags" to listOf("x", "y")))), "inner contexts see outer names")
        assertEquals("ab", r("a{{! a comment }}b", emptyMap()))
        assertEquals("1 {{x}}", r("{{=<% %>=}}<% a %> {{x}}", mapOf("a" to 1)))
        assertEquals("[1][1]", e.render("main", mapOf("x" to 1)), "partials come from the loader")
        assertEquals("Ann is 5", r("{{name}} is {{age}}", mapOf("name" to "Ann", "age" to 5)))
        assertEquals("x=7", r("x={{n}}", mapOf("n" to 7)), "numbers render")
        class Bean(val label: String) { fun isOk() = true }
        assertEquals("L yes", r("{{b.label}} {{#b.ok}}yes{{/b.ok}}", mapOf("b" to Bean("L"))), "getters and properties of objects")
        assertFailsWith<TemplateException> { r("{{#a}}never closed", emptyMap()) }
        assertFailsWith<TemplateException> { r("{{/a}}", emptyMap()) }
        assertFailsWith<TemplateException> { e.render("missing", emptyMap()) }
    }

    @Test fun `Render returns HTML from a template, with layout, globals, objects as models, escaping and a chosen status`() {
        val m = Testing.createModule<ShopModule> { import(ViewsModule.forRoot { layout = "layout"; globals = mapOf("site" to "Kest Shop") }) }
        val s = m.startHttp(NettyHttpAdapter(0))
        try {
            val home = s.get("/shop/"); assertEquals(200, home.status)
            assertTrue(home.header("content-type")!!.startsWith("text/html"))
            for (frag in listOf("<title>Kest Shop - Shop</title>", "<li>boots (40)</li>", "<li>socks (5)</li>", "<footer>by Ann</footer>")) assertTrue(frag in home.text, "'$frag' in ${home.text}")
            assertTrue("<p>nothing</p>" in s.get("/shop/empty").text, "an object is a model: HomePage(title, items)")
            assertTrue("&lt;script&gt;alert(1)&lt;/script&gt;" in s.get("/shop/escaped").text && "<script>" !in s.get("/shop/escaped").text, "variables are escaped")
        } finally { m.close() }
    }

    @Test fun `a missing template is a server error, not a blank page`() {
        val m = Testing.createModule<ShopModule> { import(ViewsModule.forRoot { }) }
        val s = m.startHttp(NettyHttpAdapter(0))
        try { assertEquals(500, s.get("/shop/missing").status) } finally { m.close() }
    }

    @Test fun `FreeMarker and Thymeleaf engines render the same page`() {
        val model = mapOf("title" to "Shop & Co", "items" to listOf(Item("boots", 1), Item("socks", 2)))
        val ftl = FreeMarkerEngine("ftl").render("page", model)
        assertTrue("<h1>Shop &amp; Co</h1>" in ftl && "<li>boots</li><li>socks</li>" in ftl, ftl)
        val th = ThymeleafEngine("th").render("page", model)
        assertTrue("<h1>Shop &amp; Co</h1>" in th && "<li>boots</li>" in th && "<li>socks</li>" in th, th)
        assertEquals("Hi Ann", FreeMarkerEngine("ftl").renderString("Hi \${n}", mapOf("n" to "Ann")))
        assertTrue("Hi Ann" in ThymeleafEngine("th").renderString("<p th:text=\"'Hi ' + \${n}\"></p>", mapOf("n" to "Ann")))
        assertFailsWith<TemplateException> { FreeMarkerEngine("ftl").render("nope", model) }
        assertFailsWith<TemplateException> { ThymeleafEngine("th").render("nope", model) }
    }

    @Test fun `mail templates come from files through the engine, with an inline subject and a text part`() {
        assumeTrue(try { Socket().use { it.connect(InetSocketAddress("localhost", 51025), 400); true } } catch (e: Exception) { false }, "mailpit is not running (tools/test-infra.sh up brokers)")
        val mailer = MailerService(MailerOptions().apply {
            host = "localhost"; port = 51025; from = "Shop <shop@example.com>"
            views = MustacheEngine(TemplateLoader.classpath("mail", ".html")); textViews = MustacheEngine(TemplateLoader.classpath("mail", ".txt"))
        })
        val subject = "Welcome ${System.nanoTime()}, {{name}}"
        mailer.sendView(listOf("ann@example.com"), subject, "welcome", mapOf("name" to "Ann <&>", "perks" to listOf("free shipping", "early access")))
        val http = HttpClient.newHttpClient()
        val q = java.net.URLEncoder.encode("subject:\"Welcome\" ann@example.com", "UTF-8")
        val ids = Regex("\"ID\":\"([^\"]+)\"").findAll(http.send(HttpRequest.newBuilder(URI("http://localhost:58025/api/v1/search?query=$q")).build(), HttpResponse.BodyHandlers.ofString()).body()).map { it.groupValues[1] }.toList()
        assertTrue(ids.isNotEmpty(), "the mail arrived")
        val msg = http.send(HttpRequest.newBuilder(URI("http://localhost:58025/api/v1/message/${ids.first()}")).build(), HttpResponse.BodyHandlers.ofString()).body()
        assertTrue("<b>Ann &lt;&amp;&gt;</b>" in msg.replace("\\u003c", "<").replace("\\u003e", ">").replace("\\u0026", "&").replace("\\\"", "\"") || "Ann &lt;" in msg, "the HTML part is rendered and escaped: $msg")
        assertTrue("free shipping" in msg && "early access" in msg, "sections repeat in mail too")
        assertFailsWith<TemplateException> { mailer.sendView(listOf("a@x.com"), "s", "no-such-template", emptyMap()) }
    }
}

// ---------------------------------------------------------------- GraphQL data loaders
class Author(val id: String, val name: String)
class BlogPost(val id: String, val authorId: String)

@io.kest.graphql.Resolver
class BlogResolvers {
    companion object { val authorBatches: MutableList<List<String>> = java.util.Collections.synchronizedList(ArrayList()) }
    @io.kest.graphql.Query fun posts(): List<BlogPost> = (1..6).map { BlogPost("p$it", "a${it % 3}") }
    @io.kest.graphql.BatchLoader("authors") fun authors(ids: List<String>): List<Author?> { authorBatches += ids; return ids.map { if (it == "a9") null else Author(it, "Author $it") } }
    @io.kest.graphql.ResolveField("Post") fun author(post: BlogPost, authors: org.dataloader.DataLoader<String, Author?>) = authors.load(post.authorId)
}
@Module(imports = [JacksonJsonModule::class], controllers = [BlogResolvers::class]) class BlogModule

class DataLoaderTest {
    @Test fun `a batch loader answers every author of a list of posts in one call`() {
        val m = Testing.createModule<BlogModule>()
        val s = m.startHttp(NettyHttpAdapter(0)) { useGraphQL { schema = "type Author { id: ID! name: String! } type Post { id: ID! author: Author } type Query { posts: [Post!]! }" } }
        try {
            BlogResolvers.authorBatches.clear()
            val r = s.post("/graphql", """{"query":"{ posts { id author { id name } } }"}""")
            assertEquals(200, r.status, r.text)
            assertEquals(6, Regex("\"name\":\"Author a[0-2]\"").findAll(r.text).count(), r.text)
            assertEquals(1, BlogResolvers.authorBatches.size, "six posts, one call to the loader: ${BlogResolvers.authorBatches}")
            assertEquals(setOf("a0", "a1", "a2"), BlogResolvers.authorBatches.single().toSet(), "and the duplicate keys were folded: three authors asked for once each")
            // each request has its own loaders: the second request batches again, nothing is carried over
            s.post("/graphql", """{"query":"{ posts { author { id } } }"}"""); assertEquals(2, BlogResolvers.authorBatches.size)
        } finally { m.close() }
    }
}

// ---------------------------------------------------------------- GraphQL subscriptions
class OrderEvent(val id: String, val item: String)

@io.kest.graphql.Resolver
class LiveResolvers(private val topics: io.kest.graphql.Topics) {
    @io.kest.graphql.Query fun ping(): String = "pong"
    @io.kest.graphql.Subscription fun orderCreated(): org.reactivestreams.Publisher<OrderEvent> = topics.publisher("orders")
    /** A finite stream: 1..upTo, then complete. */
    @io.kest.graphql.Subscription fun counter(upTo: Int): org.reactivestreams.Publisher<Int> = org.reactivestreams.Publisher { s ->
        var cancelled = false
        s.onSubscribe(object : org.reactivestreams.Subscription { override fun request(n: Long) {}; override fun cancel() { cancelled = true } })
        Thread.ofVirtual().start { for (i in 1..upTo) { if (cancelled) return@start; s.onNext(i) }; s.onComplete() }
    }
}
@Module(imports = [JacksonJsonModule::class, io.kest.graphql.GraphQLModule::class], controllers = [LiveResolvers::class]) class LiveModule

class GraphQlSubscriptionTest {
    private class Ws(port: Int) {
        val inbox = java.util.concurrent.LinkedBlockingQueue<Map<String, Any?>>()
        private val ws = java.net.http.HttpClient.newHttpClient().newWebSocketBuilder().subprotocols("graphql-transport-ws")
            .buildAsync(java.net.URI("ws://localhost:$port/graphql"), object : java.net.http.WebSocket.Listener {
                override fun onText(w: java.net.http.WebSocket, data: CharSequence, last: Boolean): java.util.concurrent.CompletionStage<*>? { inbox.add(Json.parseObject(data.toString())); w.request(1); return null }
                override fun onOpen(w: java.net.http.WebSocket) { w.request(1) }
            }).get(5, java.util.concurrent.TimeUnit.SECONDS)
        val subprotocol: String get() = ws.subprotocol
        fun send(vararg kv: Pair<String, Any?>) { ws.sendText(Json.stringify(mapOf(*kv)), true).get(5, java.util.concurrent.TimeUnit.SECONDS) }
        fun next(ms: Long = 5000): Map<String, Any?> = inbox.poll(ms, java.util.concurrent.TimeUnit.MILLISECONDS) ?: error("no message within $ms ms")
        fun close() { runCatching { ws.sendClose(1000, "bye") } }
    }

    @Test fun `subscriptions stream events over graphql-transport-ws`() {
        val m = Testing.createModule<LiveModule>()
        val s = m.startHttp(NettyHttpAdapter(0)) { useGraphQL { schema = "type Order { id: ID! item: String } type Query { ping: String } type Subscription { orderCreated: Order counter(upTo: Int!): Int! }" } }
        try {
            val topics = m.get<io.kest.graphql.Topics>()
            val c = Ws(s.port)
            assertEquals("graphql-transport-ws", c.subprotocol, "the sub-protocol is negotiated")
            c.send("type" to "connection_init"); assertEquals("connection_ack", c.next()["type"])
            c.send("type" to "ping"); assertEquals("pong", c.next()["type"])

            // a live subscription: each published event arrives as a "next", shaped by the selection set
            c.send("id" to "1", "type" to "subscribe", "payload" to mapOf("query" to "subscription { orderCreated { id item } }"))
            val deadline = System.currentTimeMillis() + 3000; while (topics.subscribers("orders") == 0 && System.currentTimeMillis() < deadline) Thread.sleep(20)
            topics.publish("orders", OrderEvent("o1", "boots")); topics.publish("orders", OrderEvent("o2", "socks"))
            for ((id, item) in listOf("o1" to "boots", "o2" to "socks")) {
                val msg = c.next(); assertEquals("next", msg["type"]); assertEquals("1", msg["id"])
                @Suppress("UNCHECKED_CAST") val order = ((msg["payload"] as Map<String, Any?>)["data"] as Map<String, Any?>)["orderCreated"] as Map<String, Any?>
                assertEquals(id, order["id"]); assertEquals(item, order["item"])
            }
            c.send("id" to "1", "type" to "complete")
            val gone = System.currentTimeMillis() + 3000; while (topics.subscribers("orders") > 0 && System.currentTimeMillis() < gone) Thread.sleep(20)
            assertEquals(0, topics.subscribers("orders"), "the client's complete cancelled the subscription")

            // a finite stream with an argument, then complete
            c.send("id" to "2", "type" to "subscribe", "payload" to mapOf("query" to "subscription (\$n: Int!) { counter(upTo: \$n) }", "variables" to mapOf("n" to 3)))
            val got = ArrayList<Int>(); while (true) { val msg = c.next(); if (msg["type"] == "complete") break; @Suppress("UNCHECKED_CAST") got += (((msg["payload"] as Map<String, Any?>)["data"] as Map<String, Any?>)["counter"] as Number).toInt() }
            assertEquals(listOf(1, 2, 3), got)

            // a query on the same socket is one next and a complete; a bad query is an error message
            c.send("id" to "3", "type" to "subscribe", "payload" to mapOf("query" to "{ ping }"))
            assertEquals("next", c.next()["type"]); assertEquals("complete", c.next()["type"])
            c.send("id" to "4", "type" to "subscribe", "payload" to mapOf("query" to "subscription { nothingHere }"))
            assertEquals("error", c.next()["type"])
            c.close()
        } finally { m.close() }
    }
}
