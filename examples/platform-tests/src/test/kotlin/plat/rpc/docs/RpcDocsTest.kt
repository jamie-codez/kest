package plat.rpc.docs

import io.kest.core.Injectable
import io.kest.core.Kest
import io.kest.core.Module
import io.kest.http.*
import io.kest.http.netty.NettyHttpAdapter
import io.kest.json.jackson.JacksonJsonModule
import io.kest.rpc.*
import org.junit.jupiter.api.Test
import java.io.File
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest as JReq
import java.net.http.HttpResponse as JRes
import java.util.concurrent.ConcurrentHashMap
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

// The Todo API of the RPC docs (website/content/rpc). Every example on those pages is in this file, and this test runs them.

enum class Priority { LOW, HIGH }
data class Todo(val id: String, val title: String, val done: Boolean, val priority: Priority, val labels: List<String>, val createdAt: String)
data class TodoId(val id: String)
data class NewTodo(val title: String, val priority: Priority = Priority.LOW, val labels: List<String> = emptyList())

@Injectable class TodoStore {
    private val todos = ConcurrentHashMap<String, Todo>()
    fun all(): List<Todo> = todos.values.sortedBy { it.id }
    fun find(id: String): Todo? = todos[id]
    fun add(n: NewTodo): Todo = Todo("t${todos.size + 1}", n.title, false, n.priority, n.labels, "2026-01-01T00:00:00Z").also { todos[it.id] = it }
    fun complete(id: String): Todo {
        val done = todos[id]?.copy(done = true) ?: throw NotFoundException("no todo $id")
        todos[id] = done
        return done
    }
}

/** A guard: the procedure runs only when the call carries an authorization header. */
@Injectable class SignedInRpc : Guard {
    override suspend fun canActivate(ctx: ExecutionContext): Boolean = ctx.request.header("authorization") != null
}

/** A router named `todos`: its procedures are `todos.list`, `todos.byId`, and so on. */
@RpcRouter("todos") class TodoRouter(private val store: TodoStore) {
    @Procedure fun list(): List<Todo> = store.all()
    @Procedure fun byId(input: TodoId): Todo? = store.find(input.id)
    @Procedure(mutation = true) fun add(input: NewTodo): Todo = store.add(input)
    @Procedure(mutation = true) fun complete(input: TodoId): Todo = store.complete(input.id)
    @UseGuards(SignedInRpc::class) @Procedure fun mine(): List<Todo> = store.all()
    @Procedure fun missing(input: TodoId): Todo = throw NotFoundException("no todo ${input.id}")
}

/** No @RpcRouter: the name comes from the class, `ReportController` is `report`. */
@Injectable class ReportController {
    @Procedure fun total(): Int = 42
}

@Module(imports = [JacksonJsonModule::class], providers = [TodoRouter::class, TodoStore::class, SignedInRpc::class, ReportController::class])
class TodoModule

class RpcDocsTest {
    private val http = HttpClient.newHttpClient()
    private fun get(url: String, headers: Map<String, String> = emptyMap()): JRes<String> {
        val b = JReq.newBuilder(URI(url))
        headers.forEach { (k, v) -> b.header(k, v) }
        return http.send(b.build(), JRes.BodyHandlers.ofString())
    }
    private fun post(url: String, json: String): JRes<String> =
        http.send(JReq.newBuilder(URI(url)).header("content-type", "application/json").POST(JReq.BodyPublishers.ofString(json)).build(), JRes.BodyHandlers.ofString())
    private fun q(json: String) = "input=" + URLEncoder.encode(json, Charsets.UTF_8)

    @Test fun `a mutation is a POST with the input as JSON, and its reply is the result envelope`() {
        val app = Kest.create<TodoModule>()
        val server = app.http(NettyHttpAdapter(0)) { useRpc { } }
        try {
            val res = post("http://localhost:${server.port}/trpc/todos.add", """{"title":"Write docs","priority":"HIGH","labels":["docs"]}""")
            assertEquals(200, res.statusCode())
            assertEquals("""{"result":{"data":{"id":"t1","title":"Write docs","done":false,"priority":"HIGH","labels":["docs"],"createdAt":"2026-01-01T00:00:00Z"}}}""", res.body())
        } finally { server.stop(); app.close() }
    }

    @Test fun `a query is a GET, its input is the input parameter, and a query with no input takes none`() {
        val app = Kest.create<TodoModule>()
        val server = app.http(NettyHttpAdapter(0)) { useRpc { } }
        try {
            post("http://localhost:${server.port}/trpc/todos.add", """{"title":"A"}""")
            val byId = get("http://localhost:${server.port}/trpc/todos.byId?${q("""{"id":"t1"}""")}")
            assertEquals(200, byId.statusCode())
            assertTrue(byId.body().startsWith("""{"result":{"data":{"id":"t1","title":"A",""""), byId.body())

            val list = get("http://localhost:${server.port}/trpc/todos.list")
            assertTrue(list.body().startsWith("""{"result":{"data":[{"id":"t1""""), list.body())

            assertEquals("""{"result":{"data":42}}""", get("http://localhost:${server.port}/trpc/report.total").body(), "ReportController is named report")
        } finally { server.stop(); app.close() }
    }

    @Test fun `several procedures in one request are a batch, answered as an array in the order asked`() {
        val app = Kest.create<TodoModule>()
        val server = app.http(NettyHttpAdapter(0)) { useRpc { } }
        try {
            post("http://localhost:${server.port}/trpc/todos.add", """{"title":"A"}""")
            val res = get("http://localhost:${server.port}/trpc/todos.byId,report.total?batch=1&${q("""{"0":{"id":"t1"},"1":null}""")}")
            assertEquals(200, res.statusCode())
            assertTrue(res.body().startsWith("[{\"result\":{\"data\":{\"id\":\"t1\""), res.body())
            assertTrue(res.body().endsWith(",{\"result\":{\"data\":42}}]"), res.body())
            assertEquals(400, get("http://localhost:${server.port}/trpc/todos.byId,report.total?${q("""{"id":"t1"}""")}").statusCode(), "two procedures need batch=1")
        } finally { server.stop(); app.close() }
    }

    @Test fun `an error is the tRPC error envelope, with the code, the HTTP status and the procedure`() {
        val app = Kest.create<TodoModule>()
        val server = app.http(NettyHttpAdapter(0)) { useRpc { } }
        try {
            val base = "http://localhost:${server.port}/trpc"
            val missing = get("$base/todos.missing?${q("""{"id":"t9"}""")}")
            assertEquals(404, missing.statusCode())
            assertEquals("""{"error":{"message":"no todo t9","code":-32004,"data":{"code":"NOT_FOUND","httpStatus":404,"path":"todos.missing"}}}""", missing.body())

            assertEquals(405, get("$base/todos.add").statusCode(), "a mutation sent as GET")
            assertEquals(405, post("$base/todos.list", "null").statusCode(), "a query sent as POST")
            assertEquals(404, get("$base/todos.nope").statusCode(), "an unknown procedure")
            assertEquals(400, get("$base/todos.byId?${q("not json")}").statusCode(), "input that is not JSON")
            assertEquals(403, get("$base/todos.mine").statusCode(), "the guard refuses without an authorization header")
            assertEquals(200, get("$base/todos.mine", mapOf("authorization" to "Bearer demo")).statusCode(), "and allows it with one")
        } finally { server.stop(); app.close() }
    }

    @Test fun `the Kotlin client calls procedures with their types and throws RpcError on a failure`() {
        val app = Kest.create<TodoModule>()
        val server = app.http(NettyHttpAdapter(0)) { useRpc { } }
        try {
            val client = RpcClient("http://localhost:${server.port}", "/trpc") { app.get(io.kest.http.Codec::class) }
            val created = client.mutate<Todo>("todos.add", NewTodo("Ship", Priority.HIGH, listOf("release")))
            assertEquals(Priority.HIGH, created.priority)
            assertEquals(created, client.query<Todo?>("todos.byId", TodoId(created.id)))
            assertEquals(listOf(created), client.query<List<Todo>>("todos.list"))
            assertEquals(42, client.query<Int>("report.total"))

            assertFailsWith<RpcError>("no authorization header") { client.query<List<Todo>>("todos.mine") }
            client.headers["authorization"] = "Bearer demo"
            assertEquals(1, client.query<List<Todo>>("todos.mine").size)

            val error = assertFailsWith<RpcError> { client.query<Todo>("todos.missing", TodoId("t9")) }
            assertEquals("NOT_FOUND", error.code); assertEquals(404, error.httpStatus); assertEquals("todos.missing", error.procedure)
            assertEquals("no todo t9", error.message)
        } finally { server.stop(); app.close() }
    }

    @Test fun `the TypeScript the docs show is the TypeScript the server writes`() {
        val app = Kest.create<TodoModule>()
        val written = File("build/rpc/docs/todos.ts").apply { parentFile.mkdirs() }
        RpcTypes.writeTo(written, app, listOf(TodoRouter::class, ReportController::class))
        val ts = written.readText()
        assertTrue("export type Priority = \"LOW\" | \"HIGH\";" in ts, ts)
        assertTrue("export interface Todo {\n  id: string;\n  title: string;\n  done: boolean;\n  priority: Priority;\n  labels: string[];\n  createdAt: string;\n}" in ts, ts)
        assertTrue("export interface TodoId {\n  id: string;\n}" in ts, ts)
        assertTrue("export type AppRouter = {\n  todos: {" in ts && "  report: {" in ts, ts)
        assertTrue("    byId: { kind: \"query\"; input: TodoId; output: Todo | null };" in ts, ts)
        assertTrue("    add: { kind: \"mutation\"; input: NewTodo; output: Todo };" in ts, ts)
        assertTrue("    total: { kind: \"query\"; input: void; output: number };" in ts, ts)
        assertTrue("\"todos.complete\": { kind: \"mutation\"; input: TodoId; output: Todo };" in ts, ts)
    }

    @Test fun `routers limits the procedures served, and path changes where they are served`() {
        val app = Kest.create<TodoModule>()
        val only = app.http(NettyHttpAdapter(0)) { useRpc { routers = listOf(TodoRouter::class); path = "/api/rpc" } }
        try {
            assertEquals(200, get("http://localhost:${only.port}/api/rpc/todos.list").statusCode())
            assertEquals(404, get("http://localhost:${only.port}/api/rpc/report.total").statusCode(), "ReportController is not in routers")
            assertEquals(404, get("http://localhost:${only.port}/trpc/todos.list").statusCode(), "the default path is not served")
        } finally { only.stop(); app.close() }
    }
}
