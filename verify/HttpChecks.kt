import io.kest.core.*
import io.kest.http.*
import io.kest.http.jdk.JdkHttpAdapter
import example.AppModule_Kest
import io.kest.validation.ValidationPipe
import example.users.CreateUserDto
import example.users.UserDto
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest as JReq
import java.net.http.HttpResponse as JRes
import kotlin.reflect.KType

/** Stand-in codec: no kotlinx plugin is available offline, so this only exercises the plumbing around it. */
object FakeCodec : Codec {
    override fun decode(bytes: ByteArray, type: KType): Any? {
        val text = String(bytes)
        fun field(n: String) = Regex("\"$n\"\\s*:\\s*\"([^\"]*)\"").find(text)?.groupValues?.get(1)
        return CreateUserDto(field("email") ?: throw IllegalArgumentException("bad json"), field("password") ?: "")
    }
    override fun encode(value: Any, type: KType?): ByteArray = when (value) {
        is UserDto -> """{"id":"${value.id}","email":"${value.email}"}"""
        is List<*> -> value.joinToString(",", "[", "]") { """{"id":"${(it as UserDto).id}"}""" }
        else -> error("unexpected ${value::class}")
    }.toByteArray()
}

// A controller built by hand: exercises routing precedence, Unit -> 204 and unexpected exceptions without generated code.
class Misc
object MiscModule : ModuleDescriptor(
    type = Misc::class,
    controllers = listOf(
        ProviderDef(Misc::class, attachments = listOf(HttpController("/misc", listOf(
            RouteDef(HttpMethod.GET, "/me") { _, _ -> "literal" },
            RouteDef(HttpMethod.GET, "/{x}") { _, ctx -> "var:" + ctx.param<String>("x") },
            RouteDef(HttpMethod.DELETE, "/gone") { _, _ -> Unit },
            RouteDef(HttpMethod.GET, "/boom/now") { _, _ -> throw IllegalStateException("secret internals") },
            RouteDef(HttpMethod.GET, "/forbidden") { _, _ -> throw ForbiddenException("nope") },
            RouteDef(HttpMethod.GET, "/num/{n}") { _, ctx -> "n=" + ctx.param<Int>("n") },
            RouteDef(HttpMethod.GET, "/suspend") { _, _ -> suspendValue() },
            RouteDef(HttpMethod.GET, "/deep/{a}/x/{b}") { _, ctx -> ctx.param<String>("a") + "|" + ctx.param<String>("b") },
            RouteDef(HttpMethod.GET, "/deep/me/x/{b}") { _, ctx -> "me-literal|" + ctx.param<String>("b") },
            RouteDef(HttpMethod.POST, "/deep/me/x/{b}") { _, _ -> "post" },
        )))) { Misc() },
    ),
)
suspend fun suspendValue(): String = kotlin.coroutines.suspendCoroutine { c -> Thread { Thread.sleep(20); c.resumeWith(Result.success("resumed")) }.start() }

fun check(name: String, ok: Boolean, detail: String = "") {
    println((if (ok) "PASS " else "FAIL ") + name + (if (!ok && detail.isNotEmpty()) "   -> $detail" else ""))
    if (!ok) System.exit(1)
}

fun main() {
    val client = HttpClient.newHttpClient()
    fun call(port: Int, method: String, path: String, body: String? = null): JRes<String> {
        val b = JReq.newBuilder(URI("http://localhost:$port$path"))
        b.method(method, if (body == null) JReq.BodyPublishers.noBody() else JReq.BodyPublishers.ofString(body))
        return client.send(b.build(), JRes.BodyHandlers.ofString())
    }

    // --- the real example app over real HTTP ---
    val app = Kest.create(AppModule_Kest) { override<Codec>(FakeCodec) }
    val server = app.http(JdkHttpAdapter(port = 0)) { usePipes(ValidationPipe::class) }
    val p = server.port

    var r = call(p, "POST", "/users", """{"email":"cruise@example.com","password":"supersecret"}""")
    check("POST /users -> 201 + body", r.statusCode() == 201 && r.body().contains("\"id\":\"cruise\""), "${r.statusCode()} ${r.body()}")
    check("content-type is json", r.headers().firstValue("content-type").orElse("") == "application/json")
    r = call(p, "GET", "/users/cruise")
    check("GET /users/{id} -> 200", r.statusCode() == 200 && r.body().contains("cruise@example.com"), r.body())
    r = call(p, "GET", "/users/nobody")
    check("NotFoundException -> 404 json", r.statusCode() == 404 && r.body().contains("user nobody not found") && r.body().contains("\"error\":\"Not Found\""), r.body())
    r = call(p, "GET", "/users?limit=abc")
    check("bad @QueryParam type -> 400", r.statusCode() == 400 && r.body().contains("limit"), r.body())
    r = call(p, "GET", "/users?limit=1")
    check("optional @QueryParam bound -> 200 list", r.statusCode() == 200 && r.body().startsWith("["), r.body())
    r = call(p, "GET", "/users")
    check("optional @QueryParam absent -> 200", r.statusCode() == 200, r.body())
    r = call(p, "POST", "/users", """{"email":"nope","password":"x"}""")
    check("validation failure -> 400 with every message", r.statusCode() == 400 &&
        r.body() == """{"statusCode":400,"message":["email must be an email","password must be between 8 and 72 characters long"],"error":"Bad Request"}""", r.body())
    r = call(p, "POST", "/users", """{"email":"","password":"supersecret"}""")
    check("@NotBlank + @Email both reported", r.statusCode() == 400 && r.body().contains("email should not be empty") && r.body().contains("email must be an email"), r.body())
    r = call(p, "POST", "/users", "not json")
    check("malformed body -> 400", r.statusCode() == 400 && r.body().contains("Malformed"), r.body())
    r = call(p, "POST", "/users")
    check("missing required body -> 400", r.statusCode() == 400 && r.body().contains("body is required"), r.body())
    r = call(p, "GET", "/nope")
    check("unknown path -> 404", r.statusCode() == 404, r.body())
    r = call(p, "DELETE", "/users/cruise")
    check("wrong method -> 405 + Allow", r.statusCode() == 405 && r.headers().firstValue("allow").orElse("") == "GET", r.headers().toString())
    server.stop(); app.close()

    // --- hand-built controller: routing rules and error handling ---
    val misc = Kest.create(MiscModule)
    val s2 = misc.http(JdkHttpAdapter(port = 0)); val q = s2.port
    r = call(q, "GET", "/misc/me");       check("literal route beats variable", r.body() == "literal", r.body())
    r = call(q, "GET", "/misc/other");    check("variable route matches", r.body() == "var:other", r.body())
    r = call(q, "GET", "/misc/me/");      check("trailing slash tolerated", r.statusCode() == 200, "${r.statusCode()}")
    r = call(q, "DELETE", "/misc/gone");  check("Unit result -> 204 empty", r.statusCode() == 204 && r.body().isEmpty())
    r = call(q, "GET", "/misc/boom/now"); check("unexpected exception -> 500, no internals leaked", r.statusCode() == 500 && !r.body().contains("secret"), r.body())
    r = call(q, "GET", "/misc/forbidden"); check("ForbiddenException -> 403", r.statusCode() == 403, r.body())
    r = call(q, "GET", "/misc/num/12");   check("Int path param converts", r.body() == "n=12", r.body())
    r = call(q, "GET", "/misc/num/x");    check("bad Int path param -> 400", r.statusCode() == 400, r.body())
    r = call(q, "GET", "/misc/suspend");  check("suspend handler resumes from another thread", r.body() == "resumed", r.body())
    r = call(q, "GET", "/misc/deep/a1/x/b1"); check("two path variables extracted in order", r.body() == "a1|b1", r.body())
    r = call(q, "GET", "/misc/deep/me/x/b2"); check("trie prefers literal branch", r.body() == "me-literal|b2", r.body())
    r = call(q, "POST", "/misc/deep/me/x/b3"); check("literal branch with different method", r.body() == "post", r.body())
    r = call(q, "PUT", "/misc/deep/zzz/x/b4"); check("405 found via variable branch after literal miss", r.statusCode() == 405 && r.headers().firstValue("allow").orElse("") == "GET", "${r.statusCode()} ${r.headers()}")
    r = call(q, "GET", "/misc/deep/a1/x");  check("partial path is 404", r.statusCode() == 404, "${r.statusCode()}")
    r = call(q, "GET", "/misc/%7Bx%7D");  check("encoded chars decoded", r.statusCode() == 200, "${r.statusCode()}")
    s2.stop()

    check("duplicate routes rejected at startup", runCatching {
        val dup = object : ModuleDescriptor(type = Misc::class, controllers = listOf(
            ProviderDef(Misc::class, attachments = listOf(HttpController("/a", listOf(
                RouteDef(HttpMethod.GET, "/{id}") { _, _ -> "1" }, RouteDef(HttpMethod.GET, "/{other}") { _, _ -> "2" })))) { Misc() })) {}
        HttpApplication(Kest.create(dup))
    }.exceptionOrNull()?.message?.startsWith("Duplicate route") == true)
}
