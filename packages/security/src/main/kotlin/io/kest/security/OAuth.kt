package io.kest.security

import io.kest.core.Json
import io.kest.http.*
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest as JdkRequest
import java.net.http.HttpResponse as JdkResponse
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Duration
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** The user as the identity provider describes them. [raw] is the provider's whole answer. */
class OAuthProfile(
    val provider: String,
    /** The provider's stable id for the user: store this, not the email. */
    val id: String,
    val email: String?,
    val name: String?,
    val avatarUrl: String?,
    val accessToken: String,
    val refreshToken: String?,
    val raw: Map<String, Any?>,
)

class OAuthException(message: String) : RuntimeException(message)

class OAuth2Options {
    var clientId = ""
    var clientSecret = ""
    /** Where the provider sends the user back; must be registered with the provider and point at your callback route. */
    var redirectUri = ""
    var scopes: List<String> = emptyList()
    var authorizeUrl = ""
    var tokenUrl = ""
    var userInfoUrl = ""
    /** Extra query parameters on the authorize URL, e.g. `access_type=offline`. */
    var authorizeParams: Map<String, String> = emptyMap()
    /** Secret used to sign the state cookie. Use the same value on every instance. */
    var stateSecret = ""
    var secureCookies = true
    var timeout: Duration = Duration.ofSeconds(10)
    /** Turns the provider's user-info JSON into a profile; the presets set this. */
    var mapProfile: (provider: String, accessToken: String, refreshToken: String?, info: Map<String, Any?>) -> OAuthProfile = { p, at, rt, info ->
        OAuthProfile(p, (info["sub"] ?: info["id"] ?: throw OAuthException("The user-info answer has no id")).toString(),
            info["email"] as? String, info["name"] as? String, (info["picture"] ?: info["avatar_url"]) as? String, at, rt, info)
    }
    /** PKCE (a code challenge) is sent by default. A few providers do not accept it: Facebook and Apple presets switch it off, and rely on the signed state instead. */
    var usePkce = true
    /** Authenticate to the token endpoint with HTTP Basic (`client_id:client_secret`) instead of form fields. The X preset does. */
    var clientAuthBasic = false
    /** The user-info call carries the token as this query parameter instead of a Bearer header. The Facebook preset uses `access_token`. */
    var userInfoTokenParam: String? = null
    /** `SameSite` of the state cookie. A provider that comes back with a cross-site POST (Apple's `form_post`) needs `None`, which also needs HTTPS. */
    var cookieSameSite = "Lax"
    /** Computes the client secret when it is not a fixed string (Apple signs one with your key). */
    var clientSecretSupplier: (() -> String)? = null
    /** `response_mode` on the authorize URL (Apple needs `form_post`: the callback is then a POST with the answer in the body). */
    var responseMode: String? = null
    /** Adds a nonce to the authorize URL and checks it in the `id_token`. */
    var useNonce = false
    /** For providers with no user-info endpoint: the profile is read from the claims of the `id_token` the token endpoint returns (Apple). */
    var profileFromIdToken = false
    /** GitHub hides the email behind another call; the preset uses this to fetch it. */
    var fetchExtra: ((accessToken: String, http: (String, Map<String, String>) -> String) -> Map<String, Any?>)? = null
}

/**
 * The OAuth 2.0 authorization-code flow with PKCE, for Google, GitHub, Microsoft, Facebook, X, Apple and any other provider.
 *
 * ```
 * val google = OAuth2Provider.google { clientId = ...; clientSecret = ...; redirectUri = "https://app/auth/google/callback"; stateSecret = secret }
 *
 * @Get("/auth/google") fun login(@Response res: RawResponse) { google.begin(res) }
 * @Get("/auth/google/callback") fun callback(ctx: HttpContext): TokenDto {
 *     val profile = google.complete(ctx)                     // verifies state + PKCE, swaps the code for tokens, loads the profile
 *     return TokenDto(jwt.sign(mapOf("sub" to users.findOrCreate(profile).id)))
 * }
 * ```
 * The state and the PKCE verifier travel in a signed, short-lived cookie, so no server-side state is needed and several instances work together.
 */
class OAuth2Provider(val name: String, configure: OAuth2Options.() -> Unit) {
    private val o = OAuth2Options().apply(configure)
    private val http = HttpClient.newBuilder().connectTimeout(o.timeout).build()
    private val random = SecureRandom()
    private val cookieName = "kest_oauth_$name"

    init {
        require(o.clientId.isNotEmpty() && o.authorizeUrl.isNotEmpty() && o.tokenUrl.isNotEmpty()) { "OAuth provider '$name' needs clientId, authorizeUrl and tokenUrl" }
        require(o.stateSecret.length >= 16) { "OAuth provider '$name' needs a stateSecret of at least 16 characters" }
    }

    private fun b64(b: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(b)
    private fun sign(v: String) = b64(Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(o.stateSecret.toByteArray(), "HmacSHA256")) }.doFinal(v.toByteArray()))
    private fun q(s: String) = URLEncoder.encode(s, Charsets.UTF_8)
    private fun rnd() = b64(ByteArray(32).also(random::nextBytes))

    /** The URL to send the user to, plus the cookie value that [complete] needs. Use [begin] unless you manage the response yourself. */
    fun start(): Pair<String, ResponseCookie> {
        val state = rnd(); val verifier = rnd()
        val challenge = b64(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()))
        val params = linkedMapOf("response_type" to "code", "client_id" to o.clientId, "redirect_uri" to o.redirectUri, "state" to state)
        if (o.usePkce) { params["code_challenge"] = challenge; params["code_challenge_method"] = "S256" }
        if (o.useNonce) params["nonce"] = challenge
        o.responseMode?.let { params["response_mode"] = it }
        if (o.scopes.isNotEmpty()) params["scope"] = o.scopes.joinToString(" ")
        params.putAll(o.authorizeParams)
        val url = o.authorizeUrl + (if ('?' in o.authorizeUrl) "&" else "?") + params.entries.joinToString("&") { "${q(it.key)}=${q(it.value)}" }
        val payload = "$state.$verifier"
        // SameSite=Lax lets the cookie come back on the top-level redirect from the provider.
        return url to ResponseCookie(cookieName, "$payload.${sign(payload)}", maxAge = Duration.ofMinutes(10), secure = o.secureCookies, sameSite = o.cookieSameSite, path = "/")
    }

    /** Redirects the user to the provider. */
    fun begin(res: RawResponse) { val (url, cookie) = start(); res.cookie(cookie).redirect(url) }

    /** Finishes the login on the callback route. Throws [UnauthorizedException] for a bad state, a provider error or a failed exchange. */
    fun complete(ctx: HttpContext): OAuthProfile {
        // the answer is in the query string, or in a form body when the provider POSTs back (response_mode=form_post)
        val form = if (ctx.request.method == io.kest.http.HttpMethod.POST && ctx.request.header("content-type")?.contains("application/x-www-form-urlencoded", true) == true)
            String(ctx.request.body, Charsets.UTF_8).split('&').filter { it.isNotEmpty() }.associate { java.net.URLDecoder.decode(it.substringBefore('='), Charsets.UTF_8) to java.net.URLDecoder.decode(it.substringAfter('=', ""), Charsets.UTF_8) } else emptyMap()
        fun param(k: String) = ctx.request.query[k]?.firstOrNull() ?: form[k]
        param("error")?.let { throw UnauthorizedException("$name login refused: $it") }
        val code = param("code") ?: throw BadRequestException("Missing 'code'")
        val state = param("state") ?: throw BadRequestException("Missing 'state'")
        val cookie = ctx.cookie(cookieName)?.split('.')?.takeIf { it.size == 3 } ?: throw UnauthorizedException("No login in progress")
        val payload = "${cookie[0]}.${cookie[1]}"
        if (!MessageDigest.isEqual(sign(payload).toByteArray(), cookie[2].toByteArray())) throw UnauthorizedException("Login state was tampered with")
        if (!MessageDigest.isEqual(cookie[0].toByteArray(), state.toByteArray())) throw UnauthorizedException("Login state does not match")
        ctx.setCookie(ResponseCookie(cookieName, "", maxAge = Duration.ZERO, secure = o.secureCookies))   // single use
        return exchange(code, cookie[1], form["user"]?.let { u -> runCatching { Json.parseObject(u) }.getOrNull() } ?: emptyMap())
    }

    /**
     * The token exchange and profile lookup, for flows where the code arrives some other way (a mobile app). [extra] is data that came with the callback itself, such as the
     * `user` JSON Apple posts on the first sign-in.
     */
    fun exchange(code: String, codeVerifier: String, extra: Map<String, Any?> = emptyMap()): OAuthProfile {
        val secret = o.clientSecretSupplier?.invoke() ?: o.clientSecret
        val form = linkedMapOf("grant_type" to "authorization_code", "code" to code, "redirect_uri" to o.redirectUri, "client_id" to o.clientId)
        if (!o.clientAuthBasic) form["client_secret"] = secret
        if (o.usePkce) form["code_verifier"] = codeVerifier
        val req = JdkRequest.newBuilder(URI(o.tokenUrl)).header("accept", "application/json").header("content-type", "application/x-www-form-urlencoded")
        if (o.clientAuthBasic) req.header("authorization", "Basic " + Base64.getEncoder().encodeToString("${o.clientId}:$secret".toByteArray()))
        val tokenJson = try { Json.parseObject(send(req.POST(JdkRequest.BodyPublishers.ofString(form.entries.joinToString("&") { "${q(it.key)}=${q(it.value)}" }))).second) }
            catch (e: IllegalArgumentException) { throw UnauthorizedException("$name returned an unreadable token answer") }
        val access = tokenJson["access_token"] as? String ?: throw UnauthorizedException("$name refused the code: ${tokenJson["error_description"] ?: tokenJson["error"] ?: "no access token"}")
        val info = LinkedHashMap<String, Any?>()
        if (o.profileFromIdToken) {
            val idToken = tokenJson["id_token"] as? String ?: throw UnauthorizedException("$name returned no id_token")
            val claims = try { Json.parseObject(String(Base64.getUrlDecoder().decode(idToken.split('.').getOrElse(1) { "" }))) } catch (e: Exception) { throw UnauthorizedException("$name returned an unreadable id_token") }
            val aud = claims["aud"].let { if (it is List<*>) it.map(Any?::toString) else listOf(it.toString()) }
            if (o.clientId !in aud) throw UnauthorizedException("The id_token was issued for another client")
            (claims["exp"] as? Number)?.let { if (it.toLong() < System.currentTimeMillis() / 1000) throw UnauthorizedException("The id_token has expired") }
            if (o.useNonce && claims["nonce"] != b64(MessageDigest.getInstance("SHA-256").digest(codeVerifier.toByteArray()))) throw UnauthorizedException("The id_token nonce does not match this login")
            info.putAll(claims)
            // the name is only posted with the first sign-in: {"name":{"firstName":"A","lastName":"B"},"email":"..."}
            (extra["name"] as? Map<*, *>)?.let { n -> info["name"] = listOfNotNull(n["firstName"], n["lastName"]).joinToString(" ").ifBlank { null } }
            if (info["email"] == null) (extra["email"] as? String)?.let { info["email"] = it }
        } else {
            val param = o.userInfoTokenParam
            val url = if (param != null) o.userInfoUrl + (if ('?' in o.userInfoUrl) "&" else "?") + "$param=${q(access)}" else o.userInfoUrl
            info.putAll(Json.parseObject(if (param != null) send(JdkRequest.newBuilder(URI(url)).header("accept", "application/json").GET()).second else get(url, access)))
            o.fetchExtra?.invoke(access) { u, h -> get(u, access, h) }?.let { info.putAll(it) }
        }
        return o.mapProfile(name, access, tokenJson["refresh_token"] as? String, info)
    }

    private fun get(url: String, token: String, extra: Map<String, String> = emptyMap()): String =
        send(JdkRequest.newBuilder(URI(url)).header("authorization", "Bearer $token").header("accept", "application/json").also { b -> extra.forEach { (k, v) -> b.header(k, v) } }.GET()).second

    private fun send(b: JdkRequest.Builder): Pair<Int, String> {
        val r = try { http.send(b.timeout(o.timeout).build(), JdkResponse.BodyHandlers.ofString()) } catch (e: java.io.IOException) { throw UnauthorizedException("Cannot reach $name: ${e.message}") }
        if (r.statusCode() >= 500) throw UnauthorizedException("$name is unavailable (HTTP ${r.statusCode()})")
        return r.statusCode() to r.body()
    }

    companion object {
        fun google(configure: OAuth2Options.() -> Unit) = OAuth2Provider("google") {
            authorizeUrl = "https://accounts.google.com/o/oauth2/v2/auth"; tokenUrl = "https://oauth2.googleapis.com/token"
            userInfoUrl = "https://openidconnect.googleapis.com/v1/userinfo"; scopes = listOf("openid", "email", "profile")
            configure()
        }

        fun github(configure: OAuth2Options.() -> Unit) = OAuth2Provider("github") {
            authorizeUrl = "https://github.com/login/oauth/authorize"; tokenUrl = "https://github.com/login/oauth/access_token"
            userInfoUrl = "https://api.github.com/user"; scopes = listOf("read:user", "user:email")
            // GitHub leaves `email` null when it is private: the primary verified address comes from /user/emails.
            fetchExtra = { _, get ->
                @Suppress("UNCHECKED_CAST")
                val emails = runCatching { Json.parse(get("https://api.github.com/user/emails", mapOf("x-github-api-version" to "2022-11-28"))) as? List<Map<String, Any?>> }.getOrNull()
                val primary = emails?.firstOrNull { it["primary"] == true && it["verified"] == true }?.get("email")
                if (primary != null) mapOf("email" to primary) else emptyMap()
            }
            configure()
        }

        fun microsoft(tenant: String = "common", configure: OAuth2Options.() -> Unit) = OAuth2Provider("microsoft") {
            authorizeUrl = "https://login.microsoftonline.com/$tenant/oauth2/v2.0/authorize"; tokenUrl = "https://login.microsoftonline.com/$tenant/oauth2/v2.0/token"
            userInfoUrl = "https://graph.microsoft.com/oidc/userinfo"; scopes = listOf("openid", "email", "profile")
            configure()
        }

        /** Facebook / Meta login. The email is only present when the user grants it and has a confirmed one. */
        fun facebook(configure: OAuth2Options.() -> Unit) = OAuth2Provider("facebook") {
            authorizeUrl = "https://www.facebook.com/v19.0/dialog/oauth"; tokenUrl = "https://graph.facebook.com/v19.0/oauth/access_token"
            userInfoUrl = "https://graph.facebook.com/v19.0/me?fields=id,name,email,picture.type(large)"; scopes = listOf("email", "public_profile")
            usePkce = false; userInfoTokenParam = "access_token"
            mapProfile = { p, at, rt, info ->
                @Suppress("UNCHECKED_CAST") val pic = ((info["picture"] as? Map<String, Any?>)?.get("data") as? Map<String, Any?>)?.get("url") as? String
                OAuthProfile(p, (info["id"] ?: throw OAuthException("The Facebook answer has no id")).toString(), info["email"] as? String, info["name"] as? String, pic, at, rt, info)
            }
            configure()
        }

        /** X (Twitter) OAuth 2.0 with PKCE. X does not share an email address through this API, so `email` is null. */
        fun x(configure: OAuth2Options.() -> Unit) = OAuth2Provider("x") {
            authorizeUrl = "https://twitter.com/i/oauth2/authorize"; tokenUrl = "https://api.twitter.com/2/oauth2/token"
            userInfoUrl = "https://api.twitter.com/2/users/me?user.fields=profile_image_url"; scopes = listOf("tweet.read", "users.read", "offline.access")
            clientAuthBasic = true
            mapProfile = { p, at, rt, info ->
                @Suppress("UNCHECKED_CAST") val d = info["data"] as? Map<String, Any?> ?: throw OAuthException("The X answer has no data")
                OAuthProfile(p, (d["id"] ?: throw OAuthException("The X answer has no id")).toString(), null, (d["name"] ?: d["username"]) as? String, d["profile_image_url"] as? String, at, rt, info)
            }
            configure()
        }

        /**
         * Sign in with Apple. Apple's client secret is a short-lived JWT signed with the private key (`.p8` file) of your Sign in with Apple key, so give the team id, the key id and the key.
         * Apple answers with a **POST** to your callback route (`response_mode=form_post`), so the callback must be a `@Post` handler, the state cookie is `SameSite=None` (HTTPS only), and a CSRF
         * check must skip that route. The user's name is sent only the first time they authorise your app.
         */
        fun apple(teamId: String, keyId: String, privateKeyPem: String, configure: OAuth2Options.() -> Unit) = OAuth2Provider("apple") {
            authorizeUrl = "https://appleid.apple.com/auth/authorize"; tokenUrl = "https://appleid.apple.com/auth/token"
            scopes = listOf("name", "email"); responseMode = "form_post"
            usePkce = false; useNonce = true; profileFromIdToken = true; cookieSameSite = "None"; secureCookies = true
            clientSecretSupplier = { AppleClientSecret.create(teamId, keyId, clientId, privateKeyPem) }
            configure()
        }

        /** Any OAuth 2.0 / OpenID Connect provider that has these three endpoints. */
        fun custom(name: String, configure: OAuth2Options.() -> Unit) = OAuth2Provider(name, configure)
    }
}

/** The client secret Apple wants: a JWT signed with ES256 by the key you downloaded (`AuthKey_XXXX.p8`). Valid for up to six months; the preset creates a fresh one for each exchange. */
object AppleClientSecret {
    fun create(teamId: String, keyId: String, clientId: String, privateKeyPem: String, now: Long = System.currentTimeMillis() / 1000, lifetimeSeconds: Long = 300): String {
        val enc = Base64.getUrlEncoder().withoutPadding()
        val header = enc.encodeToString(Json.stringify(mapOf("alg" to "ES256", "kid" to keyId)).toByteArray())
        val claims = enc.encodeToString(Json.stringify(mapOf("iss" to teamId, "iat" to now, "exp" to now + lifetimeSeconds, "aud" to "https://appleid.apple.com", "sub" to clientId)).toByteArray())
        val der = Base64.getMimeDecoder().decode(privateKeyPem.replace("-----BEGIN PRIVATE KEY-----", "").replace("-----END PRIVATE KEY-----", "").replace("\\s".toRegex(), ""))
        val key = java.security.KeyFactory.getInstance("EC").generatePrivate(java.security.spec.PKCS8EncodedKeySpec(der))
        val sig = java.security.Signature.getInstance("SHA256withECDSA").run { initSign(key); update("$header.$claims".toByteArray()); sign() }
        return "$header.$claims.${enc.encodeToString(derToRaw(sig, 32))}"
    }
    /** A JWT wants the signature as R || S, 32 bytes each; Java produces ASN.1 DER. */
    internal fun derToRaw(der: ByteArray, size: Int): ByteArray {
        var i = 3; val rLen = der[i].toInt() and 0xff; i++
        val r = der.copyOfRange(i, i + rLen); i += rLen + 1
        val sLen = der[i].toInt() and 0xff; i++
        val s = der.copyOfRange(i, i + sLen)
        fun fix(b: ByteArray): ByteArray = b.dropWhile { it == 0.toByte() }.toByteArray().let { t -> ByteArray(size).also { System.arraycopy(t, 0, it, size - t.size, t.size) } }
        return fix(r) + fix(s)
    }
}
