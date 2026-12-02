package io.kest.security

import io.kest.core.DynamicModule
import io.kest.core.Json
import io.kest.core.Module
import io.kest.core.ProviderDef
import io.kest.http.*
import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.PublicKey
import java.security.interfaces.RSAPublicKey
import java.security.Signature
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import java.time.Duration
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

class JwtException(message: String) : RuntimeException(message)

class JwtOptions {
    /** Shared secret for HS256/384/512. */
    var secret: String? = null
    /** PEM keys for RS256 (`-----BEGIN PRIVATE KEY-----`, PKCS#8) and its public key (X.509). */
    var privateKeyPem: String? = null
    var publicKeyPem: String? = null
    var algorithm: String = "HS256"
    /** Default lifetime of tokens made by [JwtService.sign]. */
    var expiresIn: Duration? = null
    var issuer: String? = null
    var audience: String? = null
    var clockToleranceSeconds: Long = 0
    /** The claim holding the caller's roles (a list or a space/comma separated string). */
    var rolesClaim: String = "roles"
    /** The key id (`kid`) of the signing key. It is written into every token's header, so verifiers and [Jwks] can pick the right key. */
    var keyId: String? = null
    internal val publicKeys = LinkedHashMap<String, String>()

    /**
     * An extra public key (PEM, X.509) that tokens with this `kid` are verified against: the old key, after a rotation.
     * The signing key stays [privateKeyPem] with [keyId]; tokens signed before the rotation keep working until they expire.
     */
    fun publicKey(kid: String, pem: String) { publicKeys[kid] = pem }
}

/** What [JwtAuthGuard] puts on the request: the `sub` claim as id, roles from the roles claim, and every claim. */
class JwtPrincipal(override val id: String, override val roles: Set<String>, val claims: Map<String, Any?>) : Principal

/** NestJS `JwtService`: sign, verify and decode compact JWTs (RFC 7519). */
@io.kest.core.Provided
class JwtService(private val o: JwtOptions) {
    private val alg = o.algorithm.uppercase()
    private val privateKey: PrivateKey? by lazy { o.privateKeyPem?.let { KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(pem(it))) } }
    private val publicKey: PublicKey? by lazy { o.publicKeyPem?.let { KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(pem(it))) } }
    private val keysByKid: Map<String, PublicKey> by lazy {
        o.publicKeys.mapValues { KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(pem(it.value))) }
    }
    private val b64 = Base64.getUrlEncoder().withoutPadding()
    private val unb64 = Base64.getUrlDecoder()

    init {
        require(alg.startsWith("HS") && !o.secret.isNullOrEmpty() || alg == "RS256" && (o.privateKeyPem != null || o.publicKeyPem != null)) {
            "JwtOptions needs a secret for $alg" + if (alg == "RS256") " (or RSA keys)" else ""
        }
        require(alg in setOf("HS256", "HS384", "HS512", "RS256")) { "Unsupported JWT algorithm $alg" }
    }

    /** [claims] plus `iat`, and `exp` / `iss` / `aud` when configured. */
    @JvmOverloads
    fun sign(claims: Map<String, Any?>, expiresIn: Duration? = o.expiresIn): String {
        val now = System.currentTimeMillis() / 1000
        val body = LinkedHashMap<String, Any?>(claims)
        body.putIfAbsent("iat", now)
        (expiresIn)?.let { body["exp"] = now + it.seconds }
        o.issuer?.let { body.putIfAbsent("iss", it) }
        o.audience?.let { body.putIfAbsent("aud", it) }
        val headerFields = LinkedHashMap<String, Any?>(mapOf("alg" to alg, "typ" to "JWT"))
        o.keyId?.let { headerFields["kid"] = it }
        val head = b64.encodeToString(Json.stringify(headerFields).toByteArray())
        val payload = b64.encodeToString(Json.stringify(body).toByteArray())
        val signingInput = "$head.$payload"
        return "$signingInput." + b64.encodeToString(signature(signingInput.toByteArray()))
    }

    /** Checks the signature and the `exp` / `nbf` / `iss` / `aud` claims; returns the claims. */
    fun verify(token: String): Map<String, Any?> {
        val parts = token.split('.')
        if (parts.size != 3) throw JwtException("malformed token")
        val header = try { Json.parseObject(String(unb64.decode(parts[0]))) } catch (e: Exception) { throw JwtException("malformed token header") }
        if ((header["alg"] as? String)?.uppercase() != alg) throw JwtException("unexpected algorithm ${header["alg"]}")   // blocks alg=none and key-confusion attacks
        val kid = header["kid"] as? String
        val ok = try { check("${parts[0]}.${parts[1]}".toByteArray(), unb64.decode(parts[2]), kid) } catch (e: IllegalArgumentException) { false }
        if (!ok) throw JwtException("invalid signature")
        val claims = try { Json.parseObject(String(unb64.decode(parts[1]))) } catch (e: Exception) { throw JwtException("malformed token payload") }
        val now = System.currentTimeMillis() / 1000; val tol = o.clockToleranceSeconds
        (claims["exp"] as? Number)?.let { if (now > it.toLong() + tol) throw JwtException("token expired") }
        (claims["nbf"] as? Number)?.let { if (now < it.toLong() - tol) throw JwtException("token not active yet") }
        o.issuer?.let { if (claims["iss"] != it) throw JwtException("wrong issuer") }
        o.audience?.let { aud -> val got = claims["aud"]; if (!(got == aud || (got is List<*> && aud in got))) throw JwtException("wrong audience") }
        return claims
    }

    /** Reads the claims WITHOUT checking anything. Never trust the result for access decisions. */
    fun decode(token: String): Map<String, Any?> = Json.parseObject(String(unb64.decode(token.split('.').getOrElse(1) { throw JwtException("malformed token") })))

    fun principal(claims: Map<String, Any?>): JwtPrincipal {
        val roles = when (val r = claims[o.rolesClaim]) { is List<*> -> r.map { it.toString() }.toSet(); is String -> r.split(' ', ',').filter { it.isNotEmpty() }.toSet(); else -> emptySet() }
        return JwtPrincipal(claims["sub"]?.toString() ?: "", roles, claims)
    }

    private fun signature(data: ByteArray): ByteArray = when {
        alg.startsWith("HS") -> mac().doFinal(data)
        else -> Signature.getInstance("SHA256withRSA").run { initSign(privateKey ?: throw JwtException("no private key to sign with")); update(data); sign() }
    }

    private fun check(data: ByteArray, sig: ByteArray, kid: String?): Boolean = when {
        alg.startsWith("HS") -> java.security.MessageDigest.isEqual(mac().doFinal(data), sig)   // constant time
        else -> {
            // a token names its key by kid; a rotated key is found in publicKeys, anything else uses the configured public key
            val key = if (kid != null && kid in keysByKid) keysByKid.getValue(kid) else publicKey ?: throw JwtException("no public key to verify with")
            Signature.getInstance("SHA256withRSA").run { initVerify(key); update(data); verify(sig) }
        }
    }

    /**
     * The public keys as a JWKS document (RFC 7517): the signing key first, then the rotated keys. Serve it with [useJwks]
     * so other services can verify tokens without holding the secret. Needs [JwtOptions.keyId] and an RS256 key.
     */
    fun jwks(): Map<String, Any?> {
        require(alg == "RS256") { "A JWKS publishes RSA public keys; this service signs with $alg" }
        val kid = requireNotNull(o.keyId) { "A JWKS needs JwtOptions.keyId, so that each key can be named" }
        val keys = LinkedHashMap<String, PublicKey>()
        keys[kid] = publicKey ?: throw JwtException("no public key to publish")
        keysByKid.forEach { (k, v) -> keys.putIfAbsent(k, v) }
        return Jwks.document(keys.map { (k, v) -> Jwks.publicJwk(k, v as RSAPublicKey) })
    }

    private fun mac(): Mac {
        val name = "Hmac" + alg.removePrefix("HS").let { "SHA$it" }
        return Mac.getInstance(name).also { it.init(SecretKeySpec(o.secret!!.toByteArray(), name)) }
    }

    private fun pem(text: String): ByteArray = Base64.getMimeDecoder().decode(text.replace(Regex("-----[A-Z ]+-----"), "").replace(Regex("\\s"), ""))
}

/** An RSA key pair as PEM, ready for [JwtOptions.privateKeyPem] and [JwtOptions.publicKeyPem]. */
class RsaKeyPem(val kid: String, val privateKeyPem: String, val publicKeyPem: String)

/**
 * JSON Web Keys (RFC 7517): create the RSA keys an RS256 service signs with, and describe their public halves for a JWKS.
 * `val keys = Jwks.generateRsa("2026-12")` gives the PEM for the options; `useJwks(jwt)` publishes the public part.
 */
object Jwks {
    @JvmStatic @JvmOverloads
    fun generateRsa(kid: String, bits: Int = 2048): RsaKeyPem {
        require(bits >= 2048) { "RSA keys below 2048 bits are not accepted" }
        val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(bits) }.generateKeyPair()
        fun pem(label: String, der: ByteArray) = "-----BEGIN $label-----\n" + Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(der) + "\n-----END $label-----\n"
        return RsaKeyPem(kid, pem("PRIVATE KEY", pair.private.encoded), pem("PUBLIC KEY", pair.public.encoded))
    }

    /** One public key as a JWK: `kty`, `use`, `alg`, `kid`, and the modulus and exponent. */
    @JvmStatic fun publicJwk(kid: String, key: RSAPublicKey): Map<String, Any?> {
        val enc = Base64.getUrlEncoder().withoutPadding()
        return linkedMapOf("kty" to "RSA", "use" to "sig", "alg" to "RS256", "kid" to kid,
            "n" to enc.encodeToString(unsigned(key.modulus)), "e" to enc.encodeToString(unsigned(key.publicExponent)))
    }

    @JvmStatic fun document(keys: List<Map<String, Any?>>): Map<String, Any?> = mapOf("keys" to keys)

    /** The big-endian bytes of a positive integer, without the sign byte that BigInteger adds. */
    private fun unsigned(v: BigInteger): ByteArray = v.toByteArray().let { if (it.size > 1 && it[0] == 0.toByte()) it.copyOfRange(1, it.size) else it }
}

/** Publishes the JWKS at [path] (the RFC 7517 location is `/.well-known/jwks.json`). Public keys are not secret, so the route is open. */
fun HttpConfig.useJwks(jwt: JwtService, path: String = "/.well-known/jwks.json") {
    mount(HttpMethod.GET, path) { HttpResponse(200, mapOf("content-type" to "application/json", "cache-control" to "public, max-age=300"), Json.stringify(jwt.jwks()).toByteArray()) }
}

// ---- decorators and guard ----

/** Skips authentication for a handler or controller: `@Public`. */
@Metadata
@Target(AnnotationTarget.CLASS, AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class Public

/**
 * NestJS `AuthGuard('jwt')`: requires `Authorization: Bearer <token>`, verifies it and sets the principal (a [JwtPrincipal]).
 * Register globally with `useGuards(JwtAuthGuard::class)`; mark open routes `@Public`.
 */
@io.kest.core.Provided
class JwtAuthGuard(private val jwt: JwtService) : Guard, Authenticator {
    /** For `@Authenticated`: no Bearer header means "not mine"; a bad token is a 401 saying why. */
    override suspend fun authenticate(request: HttpRequest): Principal? {
        val header = request.header("authorization")?.takeIf { it.startsWith("Bearer ", ignoreCase = true) } ?: return null
        return try { jwt.principal(jwt.verify(header.substring(7).trim())) } catch (e: JwtException) { throw UnauthorizedException(e.message ?: "Invalid token") }
    }
    override suspend fun canActivate(ctx: ExecutionContext): Boolean {
        if (ctx.annotation<Public>() != null) return true
        val header = ctx.request.header("authorization") ?: throw UnauthorizedException("Missing Authorization header")
        if (!header.startsWith("Bearer ", ignoreCase = true)) throw UnauthorizedException("Expected a Bearer token")
        try { ctx.principal = jwt.principal(jwt.verify(header.substring(7).trim())) } catch (e: JwtException) { throw UnauthorizedException(e.message ?: "Invalid token") }
        return true
    }
}

/** NestJS `JwtModule.register(...)`. Provides [JwtService] and [JwtAuthGuard]. */
@Module(global = true)
class JwtModule {
    companion object {
        @JvmStatic fun register(configure: JwtOptions.() -> Unit): DynamicModule {
            val service = JwtService(JwtOptions().apply(configure))
            val guard = JwtAuthGuard(service)
            return DynamicModule(JwtModule::class, listOf(
                ProviderDef(type = JwtService::class, factory = { service }),
                ProviderDef(type = JwtAuthGuard::class, factory = { guard }),
            ))
        }
        /** `JwtModule.registerAsync { r -> secret = r.get(ConfigService::class).getOrThrow("jwt.secret") }`, NestJS `JwtModule.registerAsync`. */
        @JvmStatic fun registerAsync(configure: JwtOptions.(io.kest.core.Resolver) -> Unit): DynamicModule =
            DynamicModule.async(JwtModule::class, listOf(JwtService::class, JwtAuthGuard::class)) { r -> register { configure(r) } }
        @kotlin.jvm.JvmName("typedAsync")
        inline fun <reified A : Any> registerAsync(crossinline configure: JwtOptions.(A) -> Unit): DynamicModule = registerAsync { r -> configure(r.get(A::class)) }
        @JvmStatic fun register(configure: java.util.function.Consumer<JwtOptions>): DynamicModule = register { configure.accept(this) }

        /** The name the other Kest modules use for [register]: `JwtModule.forRoot { algorithm = "RS256"; keyId = "2026-12" ... }`. */
        @JvmStatic fun forRoot(configure: JwtOptions.() -> Unit): DynamicModule = register(configure)
        /** The name the other Kest modules use for [registerAsync]: keys and secrets come from the container. */
        @JvmStatic fun forRootAsync(configure: JwtOptions.(io.kest.core.Resolver) -> Unit): DynamicModule = registerAsync(configure)
        @kotlin.jvm.JvmName("typedForRootAsync")
        inline fun <reified A : Any> forRootAsync(crossinline configure: JwtOptions.(A) -> Unit): DynamicModule = registerAsync<A>(configure)
        @JvmStatic fun forRoot(configure: java.util.function.Consumer<JwtOptions>): DynamicModule = register(configure)
    }
}

// ---- passwords ----

// ---- authentication strategies ----

/** An authentication strategy: turn a request into a principal, or return null to reject it. */
fun interface AuthStrategy : Authenticator

/** `@UseGuards(StrategyGuard::class)` needs a subclass; or create one directly: `useGuards(StrategyGuard(ApiKeyStrategy("secret")))`. */
open class StrategyGuard(private val strategy: AuthStrategy) : Guard {
    override suspend fun canActivate(ctx: ExecutionContext): Boolean {
        if (ctx.annotation<Public>() != null) return true
        ctx.principal = strategy.authenticate(ctx.request) ?: throw UnauthorizedException("Authentication failed")
        return true
    }
}

/** Header-based API keys: `ApiKeyStrategy("x-api-key", mapOf("secret" to SimplePrincipal("svc", setOf("SERVICE"))))`. */
class ApiKeyStrategy(private val header: String, private val keys: Map<String, Principal>) : AuthStrategy {
    override suspend fun authenticate(request: HttpRequest): Principal? = request.header(header)?.let { keys[it] }
}

/** HTTP Basic: the [verify] function gets the user name and password and returns a principal or null. */
class BasicStrategy(private val verify: (String, String) -> Principal?) : AuthStrategy {
    override suspend fun authenticate(request: HttpRequest): Principal? {
        val h = request.header("authorization") ?: return null
        if (!h.startsWith("Basic ", ignoreCase = true)) return null
        val decoded = runCatching { String(Base64.getDecoder().decode(h.substring(6).trim())) }.getOrNull() ?: return null
        val i = decoded.indexOf(':'); if (i < 0) return null
        return verify(decoded.substring(0, i), decoded.substring(i + 1))
    }
}

/** The security package as an importable module (it provides nothing by itself; see [JwtModule]). */
@Module
class SecurityModule
