package tutorials.googlelogin

import io.kest.http.*
import io.kest.http.jdk.JdkHttpAdapter
import io.kest.security.JwtAuthGuard
import org.junit.jupiter.api.Test
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.util.Base64
import kotlin.test.assertEquals

/** Google sign-in against a local stand-in for Google: RS256 ID tokens signed with a key this test holds. */
class GoogleLoginTest {
    private val google: KeyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
    private val impostor: KeyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
    private val publicPem = "-----BEGIN PUBLIC KEY-----\n" +
        Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(google.public.encoded) + "\n-----END PUBLIC KEY-----"
    private val audience = "tutorial-client-id.apps.googleusercontent.com"
    private val http = HttpClient.newHttpClient()

    private fun idToken(
        sub: String, email: String, aud: String = audience, verified: Boolean = true,
        expiresInSeconds: Long = 3600, key: KeyPair = google,
    ): String {
        val enc = Base64.getUrlEncoder().withoutPadding()
        val now = System.currentTimeMillis() / 1000
        val header = enc.encodeToString("""{"alg":"RS256","typ":"JWT"}""".toByteArray())
        val payload = enc.encodeToString(
            """{"iss":"https://accounts.google.com","aud":"$aud","sub":"$sub","email":"$email","email_verified":$verified,"iat":$now,"exp":${now + expiresInSeconds}}""".toByteArray())
        val signature = Signature.getInstance("SHA256withRSA").apply { initSign(key.private); update("$header.$payload".toByteArray()) }.sign()
        return "$header.$payload.${enc.encodeToString(signature)}"
    }

    private fun post(base: String, path: String, json: String, token: String? = null): Pair<Int, String> {
        val b = HttpRequest.newBuilder(URI("$base$path")).header("content-type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(json))
        if (token != null) b.header("authorization", "Bearer $token")
        val r = http.send(b.build(), HttpResponse.BodyHandlers.ofString())
        return r.statusCode() to r.body()
    }

    private fun get(base: String, path: String, token: String): Pair<Int, String> {
        val r = http.send(HttpRequest.newBuilder(URI("$base$path")).header("authorization", "Bearer $token").GET().build(), HttpResponse.BodyHandlers.ofString())
        return r.statusCode() to r.body()
    }

    private fun accessToken(base: String, googleToken: String): String {
        val (status, body) = post(base, "/auth/google", """{"idToken":"$googleToken"}""")
        assertEquals(201, status, body)
        return Regex("\"accessToken\":\"([^\"]+)\"").find(body)!!.groupValues[1]
    }

    private fun userId(base: String, access: String): String = Regex("\"id\":(\\d+)").find(get(base, "/auth/me", access).second)!!.groupValues[1]

    @Test fun `a Google ID token is verified, and the account is linked to one app user`() {
        val app = googleLoginApp(publicPem, audience)
        val server = app.http(JdkHttpAdapter(0)) { useGuards(JwtAuthGuard::class) }
        val base = "http://127.0.0.1:${server.port}"
        try {
            assertEquals(401, post(base, "/auth/google", """{"idToken":"${idToken("1", "ann@gmail.com", key = impostor)}"}""").first, "signed by someone else")
            assertEquals(401, post(base, "/auth/google", """{"idToken":"${idToken("1", "ann@gmail.com", aud = "another-app")}"}""").first, "issued to another app")
            assertEquals(401, post(base, "/auth/google", """{"idToken":"${idToken("1", "ann@gmail.com", expiresInSeconds = -60)}"}""").first, "expired")
            assertEquals(401, post(base, "/auth/google", """{"idToken":"${idToken("1", "ann@gmail.com", verified = false)}"}""").first, "email not verified")

            val ann = accessToken(base, idToken("google-ann", "ann@gmail.com"))
            val annId = userId(base, ann)
            assertEquals(annId, userId(base, accessToken(base, idToken("google-ann", "ann@gmail.com"))), "the same Google account is the same user")

            assertEquals(annId, userId(base, accessToken(base, idToken("google-ann-work", "ann@gmail.com"))), "a second Google account with the same verified email is linked to the same user")
            val ben = userId(base, accessToken(base, idToken("google-ben", "ben@gmail.com")))
            assert(ben != annId) { "a different email is a different user" }

            assertEquals(401, get(base, "/auth/me", "not-a-token").first, "the API's own token is what the guard checks")
        } finally { server.stop(); app.close() }
    }
}
