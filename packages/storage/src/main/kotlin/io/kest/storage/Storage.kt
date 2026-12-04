package io.kest.storage

import io.kest.core.*
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.*
import java.security.MessageDigest
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

class StorageException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

/** What is stored under a key. */
class StoredInfo(val key: String, val size: Long, val contentType: String?, val lastModified: Instant?)

/** An object read back: close the stream when done. */
class StoredObject(val info: StoredInfo, val stream: InputStream) : AutoCloseable {
    fun readBytes(): ByteArray = stream.use { it.readAllBytes() }
    override fun close() = stream.close()
}

/** Where files live. Keys look like paths (`avatars/42.png`); `..`, absolute paths and control characters are refused. */
interface StorageDriver {
    fun put(key: String, content: ByteArray, contentType: String? = null)
    fun get(key: String): StoredObject?
    fun delete(key: String): Boolean
    fun exists(key: String): Boolean = head(key) != null
    fun head(key: String): StoredInfo?
    fun list(prefix: String = "", limit: Int = 1000): List<StoredInfo>
    /** A link that works without credentials for [expires], when the driver can make one (S3); null otherwise. */
    fun signedUrl(key: String, expires: Duration = Duration.ofMinutes(15)): String? = null
}

internal fun checkKey(key: String): String {
    if (key.isEmpty() || key.length > 1024) throw StorageException("A storage key must be 1 to 1024 characters")
    if (key.startsWith("/") || key.contains('\u0000') || key.any { it.code < 32 } || key.split('/').any { it == ".." || it == "." }) throw StorageException("Invalid storage key '${key.take(80)}'")
    return key
}

/**
 * One facade over a driver: `storage.put("avatars/42.png", bytes, "image/png")`, `storage.get(key)?.readBytes()`, `storage.delete(key)`, `storage.list("avatars/")`, `storage.signedUrl(key)`.
 * Inject it, and choose the driver in the module (`StorageModule.forRoot { driver = S3Storage(...) }`) so code does not change between a laptop (disk) and production (S3).
 */
@Provided
class StorageService(val driver: StorageDriver) {
    fun put(key: String, content: ByteArray, contentType: String? = null) = driver.put(checkKey(key), content, contentType)
    fun put(key: String, content: InputStream, contentType: String? = null) = put(key, content.use { it.readAllBytes() }, contentType)
    fun get(key: String): StoredObject? = driver.get(checkKey(key))
    fun delete(key: String): Boolean = driver.delete(checkKey(key))
    fun exists(key: String): Boolean = driver.exists(checkKey(key))
    fun head(key: String): StoredInfo? = driver.head(checkKey(key))
    fun list(prefix: String = "", limit: Int = 1000): List<StoredInfo> = driver.list(prefix, limit)
    fun signedUrl(key: String, expires: Duration = Duration.ofMinutes(15)): String? = driver.signedUrl(checkKey(key), expires)
}

/** Files below a directory. A key can never leave the directory. Content types are remembered next to the file. */
class LocalStorage(root: Path) : StorageDriver {
    private val root: Path = root.toAbsolutePath().normalize().also { Files.createDirectories(it) }
    private fun file(key: String): Path = root.resolve(key).normalize().also { if (!it.startsWith(root)) throw StorageException("Invalid storage key") }
    private fun meta(f: Path): Path = f.resolveSibling(f.fileName.toString() + ".kest-type")

    override fun put(key: String, content: ByteArray, contentType: String?) {
        val f = file(key); Files.createDirectories(f.parent)
        val tmp = Files.createTempFile(f.parent, ".kest-", ".part")                        // write then move, so a reader never sees half a file
        try { Files.write(tmp, content); Files.move(tmp, f, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE) } finally { Files.deleteIfExists(tmp) }
        if (contentType != null) Files.writeString(meta(f), contentType) else Files.deleteIfExists(meta(f))
    }
    override fun head(key: String): StoredInfo? = file(key).takeIf { Files.isRegularFile(it) }?.let { f ->
        StoredInfo(key, Files.size(f), if (Files.exists(meta(f))) Files.readString(meta(f)) else runCatching { Files.probeContentType(f) }.getOrNull(), Files.getLastModifiedTime(f).toInstant())
    }
    override fun get(key: String): StoredObject? = head(key)?.let { StoredObject(it, Files.newInputStream(file(key))) }
    override fun delete(key: String): Boolean { val f = file(key); Files.deleteIfExists(meta(f)); return Files.deleteIfExists(f) }
    override fun list(prefix: String, limit: Int): List<StoredInfo> {
        if (!Files.isDirectory(root)) return emptyList()
        Files.walk(root).use { s ->
            return s.filter { Files.isRegularFile(it) && !it.fileName.toString().endsWith(".kest-type") && !it.fileName.toString().startsWith(".kest-") }
                .map { root.relativize(it).toString().replace('\\', '/') }.filter { it.startsWith(prefix) }.sorted().limit(limit.toLong()).map { head(it)!! }.collect(java.util.stream.Collectors.toList())
        }
    }
}

/** For tests and caches: nothing leaves the process. */
class InMemoryStorage : StorageDriver {
    private class Item(val bytes: ByteArray, val type: String?, val at: Instant)
    private val items = ConcurrentHashMap<String, Item>()
    override fun put(key: String, content: ByteArray, contentType: String?) { items[key] = Item(content.copyOf(), contentType, Instant.now()) }
    override fun head(key: String) = items[key]?.let { StoredInfo(key, it.bytes.size.toLong(), it.type, it.at) }
    override fun get(key: String) = items[key]?.let { StoredObject(StoredInfo(key, it.bytes.size.toLong(), it.type, it.at), ByteArrayInputStream(it.bytes)) }
    override fun delete(key: String) = items.remove(key) != null
    override fun list(prefix: String, limit: Int) = items.keys.filter { it.startsWith(prefix) }.sorted().take(limit).map { head(it)!! }
}

/** AWS Signature Version 4, the signing scheme of S3 and every S3-compatible service. Public so it can be checked against AWS's published examples. */
object SigV4 {
    private val fmt = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC)
    fun amzDate(at: Instant): String = fmt.format(at)
    fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
    fun sha256(b: ByteArray) = hex(MessageDigest.getInstance("SHA-256").digest(b))
    private fun hmac(key: ByteArray, data: String): ByteArray = Mac.getInstance("HmacSHA256").also { it.init(SecretKeySpec(key, "HmacSHA256")) }.doFinal(data.toByteArray())
    /** Percent-encoding as AWS wants it: unreserved characters stay, everything else (and `/` unless [keepSlash]) is encoded. */
    fun encode(s: String, keepSlash: Boolean = false): String = URLEncoder.encode(s, Charsets.UTF_8).replace("+", "%20").replace("*", "%2A").replace("%7E", "~").let { if (keepSlash) it.replace("%2F", "/") else it }

    fun signingKey(secret: String, date: String, region: String, service: String): ByteArray = hmac(hmac(hmac(hmac(("AWS4$secret").toByteArray(), date), region), service), "aws4_request")

    /** The signature (hex) for a request; [headers] must include every header you will send that is to be signed, with lower-case names. */
    fun signature(method: String, canonicalUri: String, query: Map<String, String>, headers: Map<String, String>, payloadHash: String, amzDate: String, region: String, service: String, secret: String): String {
        val signedHeaders = headers.keys.sorted()
        val canonical = listOf(method, canonicalUri, query.entries.sortedBy { it.key }.joinToString("&") { "${encode(it.key)}=${encode(it.value)}" },
            signedHeaders.joinToString("") { "$it:${headers[it]!!.trim()}\n" }, signedHeaders.joinToString(";"), payloadHash).joinToString("\n")
        val scope = "${amzDate.substring(0, 8)}/$region/$service/aws4_request"
        val toSign = "AWS4-HMAC-SHA256\n$amzDate\n$scope\n${sha256(canonical.toByteArray())}"
        return hex(hmac(signingKey(secret, amzDate.substring(0, 8), region, service), toSign))
    }
}

/**
 * S3 and S3-compatible services (AWS S3, MinIO, Cloudflare R2, DigitalOcean Spaces, Backblaze B2...). Requests are signed with SigV4 over plain HTTP calls; no SDK is needed.
 * ```
 * S3Storage(endpoint = "https://s3.eu-west-1.amazonaws.com", region = "eu-west-1", bucket = "app-files", accessKey = env("AWS_ACCESS_KEY_ID"), secretKey = env("AWS_SECRET_ACCESS_KEY"))
 * S3Storage(endpoint = "http://minio:9000", region = "us-east-1", bucket = "dev", accessKey = "minio", secretKey = "minio123", pathStyle = true)       // MinIO
 * ```
 * Uploads are held in memory while they are sent (use [signedUrl]-style direct uploads from the browser for very large files).
 */
class S3Storage(endpoint: String, private val region: String, private val bucket: String, private val accessKey: String, private val secretKey: String, private val pathStyle: Boolean = true,
                private val timeout: Duration = Duration.ofSeconds(30), private val clock: () -> Instant = Instant::now) : StorageDriver {
    private val base = URI(endpoint.trimEnd('/'))
    private val http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build()
    private fun host() = if (pathStyle) base.authority else "$bucket.${base.authority}"
    private fun path(key: String) = (if (pathStyle) "/$bucket" else "") + (if (key.isEmpty()) "/" else "/" + SigV4.encode(key, keepSlash = true))

    private fun call(method: String, key: String, query: Map<String, String> = emptyMap(), body: ByteArray = ByteArray(0), contentType: String? = null): HttpResponse<ByteArray> {
        val now = SigV4.amzDate(clock()); val payload = SigV4.sha256(body)
        val headers = sortedMapOf("host" to host(), "x-amz-content-sha256" to payload, "x-amz-date" to now)
        val sig = SigV4.signature(method, path(key), query, headers, payload, now, region, "s3", secretKey)
        val auth = "AWS4-HMAC-SHA256 Credential=$accessKey/${now.substring(0, 8)}/$region/s3/aws4_request, SignedHeaders=${headers.keys.joinToString(";")}, Signature=$sig"
        val url = base.scheme + "://" + host() + path(key) + if (query.isEmpty()) "" else "?" + query.entries.sortedBy { it.key }.joinToString("&") { "${SigV4.encode(it.key)}=${SigV4.encode(it.value)}" }
        val b = HttpRequest.newBuilder(URI(url)).timeout(timeout).header("x-amz-content-sha256", payload).header("x-amz-date", now).header("authorization", auth)
        contentType?.let { b.header("content-type", it) }
        val req = b.method(method, if (body.isEmpty() && method != "PUT") HttpRequest.BodyPublishers.noBody() else HttpRequest.BodyPublishers.ofByteArray(body)).build()
        return try { http.send(req, HttpResponse.BodyHandlers.ofByteArray()) } catch (e: java.io.IOException) { throw StorageException("Cannot reach the storage service: ${e.message}", e) }
    }
    private fun fail(r: HttpResponse<ByteArray>, what: String): Nothing = throw StorageException("$what failed with HTTP ${r.statusCode()}: ${String(r.body()).take(300)}")

    /** Creates the bucket if it does not exist (handy for MinIO and tests; in AWS create buckets with your infrastructure tooling). */
    fun createBucket() { val r = call("PUT", ""); if (r.statusCode() !in 200..299 && r.statusCode() != 409) fail(r, "Creating bucket $bucket") }

    override fun put(key: String, content: ByteArray, contentType: String?) { val r = call("PUT", key, body = content, contentType = contentType); if (r.statusCode() !in 200..299) fail(r, "Uploading $key") }
    override fun head(key: String): StoredInfo? { val r = call("HEAD", key); return when (r.statusCode()) { 404 -> null; in 200..299 -> info(key, r); else -> fail(r, "Reading $key") } }
    override fun get(key: String): StoredObject? { val r = call("GET", key); return when (r.statusCode()) { 404 -> null; in 200..299 -> StoredObject(info(key, r), ByteArrayInputStream(r.body())); else -> fail(r, "Reading $key") } }
    private fun info(key: String, r: HttpResponse<ByteArray>) = StoredInfo(key, r.headers().firstValue("content-length").map { it.toLong() }.orElse(r.body().size.toLong()), r.headers().firstValue("content-type").orElse(null),
        r.headers().firstValue("last-modified").map { runCatching { java.time.ZonedDateTime.parse(it, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant() }.getOrNull() }.orElse(null))
    override fun delete(key: String): Boolean { val existed = head(key) != null; val r = call("DELETE", key); if (r.statusCode() !in 200..299) fail(r, "Deleting $key"); return existed }
    override fun list(prefix: String, limit: Int): List<StoredInfo> {
        val r = call("GET", "", mapOf("list-type" to "2", "prefix" to prefix, "max-keys" to limit.coerceIn(1, 1000).toString())); if (r.statusCode() !in 200..299) fail(r, "Listing $prefix")
        val xml = String(r.body())
        return Regex("<Contents>(.*?)</Contents>", RegexOption.DOT_MATCHES_ALL).findAll(xml).map { m ->
            fun tag(t: String) = Regex("<$t>(.*?)</$t>").find(m.groupValues[1])?.groupValues?.get(1)
            StoredInfo(unescape(tag("Key") ?: ""), tag("Size")?.toLong() ?: 0, null, tag("LastModified")?.let { runCatching { Instant.parse(it) }.getOrNull() })
        }.toList()
    }
    private fun unescape(s: String) = s.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'").replace("&amp;", "&")

    /** A pre-signed GET link: anyone holding it can download the object until it expires. [expires] up to 7 days. */
    override fun signedUrl(key: String, expires: Duration): String {
        val now = SigV4.amzDate(clock()); val scope = "${now.substring(0, 8)}/$region/s3/aws4_request"
        val query = sortedMapOf("X-Amz-Algorithm" to "AWS4-HMAC-SHA256", "X-Amz-Credential" to "$accessKey/$scope", "X-Amz-Date" to now, "X-Amz-Expires" to expires.seconds.coerceIn(1, 604800).toString(), "X-Amz-SignedHeaders" to "host")
        val sig = SigV4.signature("GET", path(key), query, mapOf("host" to host()), "UNSIGNED-PAYLOAD", now, region, "s3", secretKey)
        return base.scheme + "://" + host() + path(key) + "?" + query.entries.joinToString("&") { "${SigV4.encode(it.key)}=${SigV4.encode(it.value)}" } + "&X-Amz-Signature=$sig"
    }
}

class StorageOptions { var driver: StorageDriver = InMemoryStorage() }

@Module(global = true)
class StorageModule {
    companion object {
        @JvmStatic fun register(configure: StorageOptions.() -> Unit): DynamicModule = forRoot(configure)
        @JvmStatic fun registerAsync(configure: StorageOptions.(io.kest.core.Resolver) -> Unit): DynamicModule = forRootAsync(configure)
        /** `import(StorageModule.forRoot { driver = LocalStorage(Path.of("uploads")) })` */
        @JvmStatic fun forRoot(configure: StorageOptions.() -> Unit = {}): DynamicModule {
            val service = StorageService(StorageOptions().apply(configure).driver)
            return DynamicModule(StorageModule::class, listOf(ProviderDef(type = StorageService::class, factory = { service })))
        }
        @JvmStatic fun forRootAsync(configure: StorageOptions.(Resolver) -> Unit): DynamicModule =
            DynamicModule.async(StorageModule::class, listOf(StorageService::class)) { r -> forRoot { configure(r) } }

        /** NestJS `forRootAsync({ inject: [ConfigService], useFactory })`: the injected dependency is the lambda's parameter. */
        @kotlin.jvm.JvmName("typedAsync")
        inline fun <reified A : Any> forRootAsync(crossinline configure: StorageOptions.(A) -> Unit): DynamicModule = forRootAsync { r -> configure(r.get(A::class)) }
    }
}
