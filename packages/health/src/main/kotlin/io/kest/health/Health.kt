package io.kest.health

import io.kest.core.Json
import io.kest.core.Module
import io.kest.http.HttpConfig
import io.kest.http.HttpMethod
import io.kest.http.HttpResponse
import java.io.File
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.time.Duration

/** One component's state: [up] with details, or down with the reason. */
class HealthIndicatorResult(val key: String, val up: Boolean, val details: Map<String, Any?> = emptyMap())

class HealthReport(val results: List<HealthIndicatorResult>) {
    val ok: Boolean get() = results.all { it.up }
    /** The Terminus shape: `{status, info, error, details}`. */
    fun toMap(): Map<String, Any?> = linkedMapOf(
        "status" to if (ok) "ok" else "error",
        "info" to results.filter { it.up }.associate { it.key to (mapOf("status" to "up") + it.details) },
        "error" to results.filter { !it.up }.associate { it.key to (mapOf("status" to "down") + it.details) },
        "details" to results.associate { it.key to (mapOf("status" to if (it.up) "up" else "down") + it.details) },
    )
}

class HealthChecks {
    internal val checks = ArrayList<() -> HealthIndicatorResult>()

    /** Any check: return normally for up, throw (or return false) for down. */
    fun check(key: String, probe: () -> Any?) {
        checks += {
            try { if (probe() == false) HealthIndicatorResult(key, false, mapOf("message" to "check returned false")) else HealthIndicatorResult(key, true) }
            catch (e: Throwable) { HealthIndicatorResult(key, false, mapOf("message" to (e.message ?: e.toString()))) }
        }
    }

    /** A check that builds its own result, with details (a custom `HealthIndicator`). */
    fun indicator(probe: () -> HealthIndicatorResult) {
        checks += { try { probe() } catch (e: Throwable) { HealthIndicatorResult("indicator", false, mapOf("message" to (e.message ?: e.toString()))) } }
    }

    /** `MemoryHealthIndicator.checkHeap`: down if the used heap exceeds [maxBytes]. */
    fun memoryHeap(maxBytes: Long, key: String = "memory_heap") {
        checks += {
            val rt = Runtime.getRuntime(); val used = rt.totalMemory() - rt.freeMemory()
            HealthIndicatorResult(key, used <= maxBytes, mapOf("usedBytes" to used, "maxBytes" to maxBytes))
        }
    }

    /** `DiskHealthIndicator.checkStorage`: down if more than [maxUsedFraction] of the disk at [path] is used. */
    fun disk(path: String = "/", maxUsedFraction: Double = 0.9, key: String = "disk") {
        checks += {
            val f = File(path); val total = f.totalSpace.toDouble(); val used = (total - f.usableSpace) / total
            HealthIndicatorResult(key, total > 0 && used <= maxUsedFraction, mapOf("usedFraction" to Math.round(used * 1000) / 1000.0))
        }
    }

    /** `HttpHealthIndicator.pingCheck`: down unless [url] answers with a status below 500 within [timeout]. */
    fun httpPing(key: String, url: String, timeout: Duration = Duration.ofSeconds(3)) {
        checks += {
            try {
                val r = HttpClient.newBuilder().connectTimeout(timeout).build()
                    .send(HttpRequest.newBuilder(URI(url)).timeout(timeout).GET().build(), java.net.http.HttpResponse.BodyHandlers.discarding())
                HealthIndicatorResult(key, r.statusCode() < 500, mapOf("status" to r.statusCode()))
            } catch (e: Exception) { HealthIndicatorResult(key, false, mapOf("message" to (e.message ?: e.toString()))) }
        }
    }
}

object HealthCheckService {
    @JvmStatic fun check(configure: HealthChecks.() -> Unit): HealthReport = HealthReport(HealthChecks().apply(configure).checks.map { it() })
}

/**
 * Serves a Terminus-style endpoint: `container.http(adapter) { useHealth("/health") { check("db") { orm.connection("main").ping() }; memoryHeap(500_000_000) } }`.
 * 200 with `{"status":"ok",...}` when everything is up, 503 otherwise. It skips the app's global guards so probes need no token.
 */
fun HttpConfig.useHealth(path: String = "/health", configure: HealthChecks.() -> Unit) {
    val checks = HealthChecks().apply(configure)
    mount(HttpMethod.GET, path) {
        val report = HealthReport(checks.checks.map { it() })
        HttpResponse(if (report.ok) 200 else 503, mapOf("content-type" to "application/json", "cache-control" to "no-store"), Json.stringify(report.toMap()).toByteArray())
    }
}

@Module
class HealthModule
