package plat.rpc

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

enum class Plan { FREE, PRO }
data class UserId(val id: String)
data class User(val id: String, val name: String, val plan: Plan, val tags: List<String>, val nickname: String?)
data class NewUser(val name: String, val plan: Plan = Plan.FREE)

@RpcRouter("user") class UserRouter {
    private val users = ConcurrentHashMap<String, User>()
    @Procedure fun byId(input: UserId): User? = users[input.id]
    @Procedure fun list(): List<User> = users.values.sortedBy { it.id }
    @Procedure(mutation = true) fun create(input: NewUser): User {
        val user = User("u${users.size + 1}", input.name, input.plan, emptyList(), null)
        users[user.id] = user
        return user
    }
    @Procedure fun missing(input: UserId): User = throw NotFoundException("no user ${input.id}")
    @UseGuards(RpcDeny::class) @Procedure fun secret(): String = "classified"
}

// A router named from its class: TodoController is `todo`.
@Injectable class TodoController {
    @Procedure fun count(): Int = 3
}

@Injectable class RpcDeny : Guard {
    override suspend fun canActivate(ctx: ExecutionContext): Boolean = false
}

@Module(imports = [JacksonJsonModule::class], providers = [UserRouter::class, TodoController::class, RpcDeny::class])
class RpcModule

class RpcTest {
    private val http = HttpClient.newHttpClient()

    private fun get(url: String) = http.send(JReq.newBuilder(URI(url)).build(), JRes.BodyHandlers.ofString())
    private fun post(url: String, json: String) = http.send(JReq.newBuilder(URI(url)).header("content-type", "application/json").POST(JReq.BodyPublishers.ofString(json)).build(), JRes.BodyHandlers.ofString())
    private fun q(json: String) = "input=" + URLEncoder.encode(json, Charsets.UTF_8)

    @Test fun `a query is a GET with its input in the query string, and the reply is the tRPC result envelope`() {
        val app = Kest.create<RpcModule>()
        val server = app.http(NettyHttpAdapter(0)) { useRpc { } }
        try {
            post("http://localhost:${server.port}/trpc/user.create", """{"name":"Ann","plan":"PRO"}""")
            val res = get("http://localhost:${server.port}/trpc/user.byId?${q("""{"id":"u1"}""")}")
            assertEquals(200, res.statusCode())
            assertEquals("""{"result":{"data":{"id":"u1","name":"Ann","plan":"PRO","tags":[],"nickname":null}}}""", res.body())
        } finally { server.stop(); app.close() }
    }

    @Test fun `a mutation is a POST with its input as the body, and a query with no result is the null data`() {
        val app = Kest.create<RpcModule>()
        val server = app.http(NettyHttpAdapter(0)) { useRpc { } }
        try {
            val created = post("http://localhost:${server.port}/trpc/user.create", """{"name":"Ben"}""")
            assertEquals("""{"result":{"data":{"id":"u1","name":"Ben","plan":"FREE","tags":[],"nickname":null}}}""", created.body())
            assertEquals(200, get("http://localhost:${server.port}/trpc/user.byId?${q("""{"id":"nobody"}""")}").statusCode())
            assertEquals("""{"result":{"data":null}}""", get("http://localhost:${server.port}/trpc/user.byId?${q("""{"id":"nobody"}""")}").body())
        } finally { server.stop(); app.close() }
    }

    @Test fun `several procedures in one request are answered as an array, one entry each`() {
        val app = Kest.create<RpcModule>()
        val server = app.http(NettyHttpAdapter(0)) { useRpc { } }
        try {
            post("http://localhost:${server.port}/trpc/user.create", """{"name":"Cy"}""")
            val res = get("http://localhost:${server.port}/trpc/user.byId,todo.count?batch=1&${q("""{"0":{"id":"u1"},"1":null}""")}")
            assertEquals(200, res.statusCode())
            assertEquals("""[{"result":{"data":{"id":"u1","name":"Cy","plan":"FREE","tags":[],"nickname":null}}},{"result":{"data":3}}]""", res.body())
            assertEquals(400, get("http://localhost:${server.port}/trpc/user.byId,todo.count?${q("""{"id":"u1"}""")}").statusCode(), "several procedures need batch=1")
        } finally { server.stop(); app.close() }
    }

    @Test fun `errors carry the tRPC code, the HTTP status and the procedure, and a handler's exception keeps its status`() {
        val app = Kest.create<RpcModule>()
        val server = app.http(NettyHttpAdapter(0)) { useRpc { } }
        try {
            val base = "http://localhost:${server.port}/trpc"
            val missing = get("$base/user.missing?${q("""{"id":"x"}""")}")
            assertEquals(404, missing.statusCode())
            assertEquals("""{"error":{"message":"no user x","code":-32004,"data":{"code":"NOT_FOUND","httpStatus":404,"path":"user.missing"}}}""", missing.body())

            val unknown = get("$base/user.nope")
            assertEquals(404, unknown.statusCode())
            assertTrue("\"NOT_FOUND\"" in unknown.body())

            val wrongVerb = get("$base/user.create")
            assertEquals(405, wrongVerb.statusCode(), "a mutation is not a GET")
            assertTrue("METHOD_NOT_SUPPORTED" in wrongVerb.body())
            assertEquals(405, post("$base/user.byId", """{"id":"u1"}""").statusCode(), "a query is not a POST")

            assertEquals(400, get("$base/user.byId?${q("not json")}").statusCode())
            assertEquals(403, get("$base/user.secret").statusCode(), "the guard refuses, and that is FORBIDDEN")
        } finally { server.stop(); app.close() }
    }

    @Test fun `the Kotlin client calls the procedures with their types and turns a failure into RpcError`() {
        val app = Kest.create<RpcModule>()
        val server = app.http(NettyHttpAdapter(0)) { useRpc { } }
        try {
            val client = RpcClient("http://localhost:${server.port}", "/trpc") { app.get(io.kest.http.Codec::class) }
            val ann = client.mutate<User>("user.create", NewUser("Ann", Plan.PRO))
            assertEquals(Plan.PRO, ann.plan)
            assertEquals(ann, client.query<User?>("user.byId", UserId(ann.id)))
            assertEquals(listOf(ann), client.query<List<User>>("user.list"))
            assertEquals(3, client.query<Int>("todo.count"))
            val error = assertFailsWith<RpcError> { client.query<User>("user.missing", UserId("zz")) }
            assertEquals("NOT_FOUND", error.code); assertEquals(404, error.httpStatus); assertEquals("no user zz", error.message)
        } finally { server.stop(); app.close() }
    }

    @Test fun `the TypeScript types describe the inputs, outputs and routers, and are written when asked`() {
        val app = Kest.create<RpcModule>()
        val written = File("build/rpc/api.ts")
        written.delete()
        val server = app.http(NettyHttpAdapter(0)) { useRpc { typescriptFile = written.path } }
        try {
            val ts = RpcTypes.typescript(app)
            assertTrue("export type Plan = \"FREE\" | \"PRO\";" in ts, ts)
            assertTrue("export interface User {\n  id: string;\n  name: string;\n  plan: Plan;\n  tags: string[];\n  nickname: string | null;\n}" in ts, ts)
            assertTrue("export interface UserId {\n  id: string;\n}" in ts)
            assertTrue("export type AppRouter = {\n  user: {" in ts && "  todo: {" in ts, ts)
            assertTrue("    byId: { kind: \"query\"; input: UserId; output: User | null };" in ts)
            assertTrue("    create: { kind: \"mutation\"; input: NewUser; output: User };" in ts)
            assertTrue("    secret: { kind: \"query\"; input: void; output: string };" in ts)
            assertTrue("    count: { kind: \"query\"; input: void; output: number };" in ts)
            assertTrue("\"user.byId\": { kind: \"query\"; input: UserId; output: User | null };" in ts)
            assertTrue("export function createRpcClient(" in ts)
            assertTrue(written.exists(), "typescriptFile writes the same text at startup")
            assertEquals(ts.trim(), written.readText().trim())
        } finally { server.stop(); app.close() }
    }
}
