package parity

import com.sun.net.httpserver.HttpServer
import io.kest.core.*
import io.kest.http.*
import io.kest.http.netty.NettyHttpAdapter
import io.kest.json.jackson.JacksonJsonModule
import io.kest.security.*
import io.kest.testing.*
import org.junit.jupiter.api.Test
import java.math.BigInteger
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import kotlin.test.*

@Controller("/social")
class SocialController(private val h: OAuthHolder) {
    @Get("/login") fun login(@Response res: RawResponse) { h.p.begin(res) }
    @Get("/callback") fun cbGet(ctx: HttpContext) = profile(ctx)
    @Post("/callback") fun cbPost(ctx: HttpContext) = profile(ctx)
    private fun profile(ctx: HttpContext) = h.p.complete(ctx).let { mapOf("provider" to it.provider, "id" to it.id, "email" to it.email, "name" to it.name, "avatar" to it.avatarUrl) }
}
@Module(imports = [JacksonJsonModule::class], controllers = [SocialController::class]) class SocialModule

class SocialLoginTest {
    private fun form(body: String) = body.split('&').filter { it.isNotEmpty() }.associate { URLDecoder.decode(it.substringBefore('='), "UTF-8") to URLDecoder.decode(it.substringAfter('=', ""), "UTF-8") }
    private val b64 = Base64.getUrlEncoder().withoutPadding()
    private fun sha(s: String) = b64.encodeToString(MessageDigest.getInstance("SHA-256").digest(s.toByteArray()))
    private fun HttpServer.reply(path: String, status: Int = 200, handler: (com.sun.net.httpserver.HttpExchange) -> String) = createContext(path) { x -> val out = handler(x); x.sendResponseHeaders(status, out.length.toLong()); x.responseBody.use { it.write(out.toByteArray()) } }
    private fun run(provider: OAuth2Provider, block: (TestServer) -> Unit) {
        val m = Testing.createModule<SocialModule> { provide<OAuthHolder> { OAuthHolder(provider) } }
        val s = m.startHttp(NettyHttpAdapter(0))
        try { block(s) } finally { m.close() }
    }

    @Test fun `X uses PKCE, HTTP Basic client authentication and reads the profile from data`() {
        var verifierSeen = ""; var auth = ""; var secretInBody = true
        val idp = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        idp.reply("/token") { x -> auth = x.requestHeaders.getFirst("authorization") ?: ""; val f = form(String(x.requestBody.readAllBytes())); secretInBody = "client_secret" in f; verifierSeen = f["code_verifier"] ?: ""
            if (f["code"] == "good") """{"access_token":"at-x","refresh_token":"rt-x","token_type":"bearer"}""" else """{"error":"invalid_grant"}""" }
        idp.reply("/2/users/me") { x -> if (x.requestHeaders.getFirst("authorization") == "Bearer at-x") """{"data":{"id":"2244994945","name":"Ann Lee","username":"ann","profile_image_url":"http://img/a.png"}}""" else "{}" }
        idp.start()
        try {
            val base = "http://127.0.0.1:${idp.address.port}"
            val p = OAuth2Provider.x { clientId = "xcid"; clientSecret = "xsecret"; redirectUri = "http://localhost/social/callback"; stateSecret = "0123456789abcdef-x"; secureCookies = false
                authorizeUrl = "$base/authorize"; tokenUrl = "$base/token"; userInfoUrl = "$base/2/users/me" }
            run(p) { s ->
                val login = s.get("/social/login"); val q = form(login.header("location")!!.substringAfter('?'))
                assertEquals("S256", q["code_challenge_method"]); assertEquals("tweet.read users.read offline.access", q["scope"])
                val cookie = login.headers["set-cookie"]!!.first { it.startsWith("kest_oauth_x=") }.substringBefore(';')
                val ok = s.get("/social/callback?code=good&state=${q["state"]}", mapOf("cookie" to cookie)); assertEquals(200, ok.status, ok.text)
                assertTrue("\"id\":\"2244994945\"" in ok.text && "Ann Lee" in ok.text && "http://img/a.png" in ok.text && "\"provider\":\"x\"" in ok.text, ok.text)
                assertTrue("\"email\":null" in ok.text, "X shares no email")
                assertEquals("Basic " + Base64.getEncoder().encodeToString("xcid:xsecret".toByteArray()), auth, "client authentication by HTTP Basic"); assertFalse(secretInBody, "and not in the form")
                assertEquals(q["code_challenge"], sha(verifierSeen), "PKCE verifier matches the challenge")
            }
        } finally { idp.stop(0) }
    }

    @Test fun `Facebook sends no PKCE, carries the token as a query parameter and reads the nested picture`() {
        var formSeen = emptyMap<String, String>(); var tokenParam = ""
        val idp = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        idp.reply("/token") { x -> formSeen = form(String(x.requestBody.readAllBytes())); """{"access_token":"at-fb","token_type":"bearer"}""" }
        idp.reply("/me") { x -> tokenParam = form(x.requestURI.rawQuery ?: "")["access_token"] ?: ""; """{"id":"10158","name":"Ann Lee","email":"ann@fb.example","picture":{"data":{"url":"http://img/fb.png"}}}""" }
        idp.start()
        try {
            val base = "http://127.0.0.1:${idp.address.port}"
            val p = OAuth2Provider.facebook { clientId = "fcid"; clientSecret = "fsecret"; redirectUri = "http://localhost/social/callback"; stateSecret = "0123456789abcdef-f"; secureCookies = false
                authorizeUrl = "$base/dialog/oauth"; tokenUrl = "$base/token"; userInfoUrl = "$base/me?fields=id,name,email,picture" }
            run(p) { s ->
                val login = s.get("/social/login"); val q = form(login.header("location")!!.substringAfter('?'))
                assertNull(q["code_challenge"], "Facebook does not take PKCE"); assertEquals("email public_profile", q["scope"])
                val cookie = login.headers["set-cookie"]!!.first { it.startsWith("kest_oauth_facebook=") }.substringBefore(';')
                val ok = s.get("/social/callback?code=c&state=${q["state"]}", mapOf("cookie" to cookie)); assertEquals(200, ok.status, ok.text)
                assertTrue("\"id\":\"10158\"" in ok.text && "ann@fb.example" in ok.text && "http://img/fb.png" in ok.text, ok.text)
                assertFalse("code_verifier" in formSeen); assertEquals("fsecret", formSeen["client_secret"]); assertEquals("at-fb", tokenParam)
            }
        } finally { idp.stop(0) }
    }

    @Test fun `Apple signs its client secret with ES256, comes back as a cross-site POST, reads the id_token and checks the nonce`() {
        val kp = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
        val pem = "-----BEGIN PRIVATE KEY-----\n" + Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(kp.private.encoded) + "\n-----END PRIVATE KEY-----"
        fun rawToDer(raw: ByteArray): ByteArray {
            fun enc(b: ByteArray): ByteArray { val v = BigInteger(1, b).toByteArray(); return byteArrayOf(2, v.size.toByte()) + v }
            val r = enc(raw.copyOfRange(0, 32)); val s = enc(raw.copyOfRange(32, 64)); return byteArrayOf(0x30, (r.size + s.size).toByte()) + r + s
        }
        var expectedNonce = ""; var secretChecked = false
        fun idToken(nonce: String, aud: String = "com.example.web") = "x." + b64.encodeToString(Json.stringify(mapOf("iss" to "https://appleid.apple.com", "aud" to aud, "sub" to "001234.abc", "email" to "ann@privaterelay.appleid.com", "exp" to System.currentTimeMillis() / 1000 + 600, "nonce" to nonce)).toByteArray()) + ".sig"
        val idp = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        idp.reply("/auth/token") { x ->
            val f = form(String(x.requestBody.readAllBytes())); val jwt = f["client_secret"]!!.split('.')
            val header = Json.parseObject(String(Base64.getUrlDecoder().decode(jwt[0]))); val claims = Json.parseObject(String(Base64.getUrlDecoder().decode(jwt[1])))
            val verified = Signature.getInstance("SHA256withECDSA").run { initVerify(kp.public); update("${jwt[0]}.${jwt[1]}".toByteArray()); verify(rawToDer(Base64.getUrlDecoder().decode(jwt[2]))) }
            secretChecked = verified && header["alg"] == "ES256" && header["kid"] == "KEYID123" && claims["iss"] == "TEAM12345" && claims["sub"] == "com.example.web" && claims["aud"] == "https://appleid.apple.com"
            when (f["code"]) { "good" -> """{"access_token":"at-a","id_token":"${idToken(expectedNonce)}"}"""; "bad-nonce" -> """{"access_token":"at-a","id_token":"${idToken("something-else")}"}"""
                "bad-aud" -> """{"access_token":"at-a","id_token":"${idToken(expectedNonce, "other.client")}"}"""; else -> """{"error":"invalid_grant"}""" }
        }
        idp.start()
        try {
            val base = "http://127.0.0.1:${idp.address.port}"
            val p = OAuth2Provider.apple("TEAM12345", "KEYID123", pem) { clientId = "com.example.web"; redirectUri = "https://app.example/social/callback"; stateSecret = "0123456789abcdef-a"
                authorizeUrl = "$base/auth/authorize"; tokenUrl = "$base/auth/token" }
            run(p) { s ->
                val login = s.get("/social/login"); val q = form(login.header("location")!!.substringAfter('?'))
                assertEquals("form_post", q["response_mode"]); assertEquals("name email", q["scope"]); assertNull(q["code_challenge"]); expectedNonce = q.getValue("nonce")
                val setCookie = login.headers["set-cookie"]!!.first { it.startsWith("kest_oauth_apple=") }
                assertTrue("SameSite=None" in setCookie && "Secure" in setCookie, "a cross-site POST needs SameSite=None; Secure: $setCookie"); val cookie = setCookie.substringBefore(';')
                fun post(code: String, user: String? = null) = s.post("/social/callback", "code=$code&state=${q["state"]}" + (user?.let { "&user=" + java.net.URLEncoder.encode(it, "UTF-8") } ?: ""), mapOf("cookie" to cookie, "content-type" to "application/x-www-form-urlencoded"))

                val ok = post("good", """{"name":{"firstName":"Ann","lastName":"Lee"},"email":"ann@real.example"}"""); assertEquals(201, ok.status, ok.text)
                assertTrue("\"id\":\"001234.abc\"" in ok.text && "ann@privaterelay.appleid.com" in ok.text && "Ann Lee" in ok.text && "\"provider\":\"apple\"" in ok.text, ok.text)
                assertTrue(secretChecked, "the client secret was an ES256 JWT with the right kid, issuer, subject and audience, signed by our key")
                assertEquals(401, post("bad-nonce").status, "an id_token for another login is refused"); assertEquals(401, post("bad-aud").status, "an id_token for another client is refused")
                assertEquals(401, post("nope").status)
            }
        } finally { idp.stop(0) }
    }

    @Test fun `Microsoft uses the tenant in its URLs, and the client secret helper produces a valid compact JWT`() {
        val p = OAuth2Provider.microsoft("contoso.onmicrosoft.com") { clientId = "mcid"; clientSecret = "s"; redirectUri = "https://app/cb"; stateSecret = "0123456789abcdef-m" }
        val (url, cookie) = p.start()
        assertTrue(url.startsWith("https://login.microsoftonline.com/contoso.onmicrosoft.com/oauth2/v2.0/authorize?") && "code_challenge=" in url && "scope=openid+email+profile" in url, url)
        assertTrue("Secure" in cookie.toHeader() && "SameSite=Lax" in cookie.toHeader())
        val kp = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
        val secret = AppleClientSecret.create("T", "K", "C", "-----BEGIN PRIVATE KEY-----\n" + Base64.getEncoder().encodeToString(kp.private.encoded) + "\n-----END PRIVATE KEY-----")
        assertEquals(3, secret.split('.').size); assertEquals(64, Base64.getUrlDecoder().decode(secret.split('.')[2]).size, "R and S are 32 bytes each")
    }
}
