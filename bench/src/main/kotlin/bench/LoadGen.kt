package bench

import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * A closed-loop HTTP/1.1 load generator: [connections] keep-alive sockets, each sends the next request as soon as the previous answer is read.
 * Usage: LoadGen <port> <GET|POST> <path> <connections> <warmupSeconds> <measureSeconds> [jsonBody]
 * Prints one line: rps, latency percentiles (microseconds) and error count. Build the request once, parse only what is needed.
 */
fun main(args: Array<String>) {
    val port = args[0].toInt(); val method = args[1]; val path = args[2]; val conns = args[3].toInt()
    val warm = args[4].toLong() * 1000; val measure = args[5].toLong() * 1000; val body = args.getOrNull(6)
    val request = buildString {
        append("$method $path HTTP/1.1\r\nHost: localhost\r\nConnection: keep-alive\r\n")
        if (body != null) append("Content-Type: application/json\r\nContent-Length: ${body.toByteArray().size}\r\n")
        append("\r\n"); if (body != null) append(body)
    }.toByteArray()

    val BUCKETS = 4000                       // 1 us .. ~4 ms linear, then coarser: use log-ish mapping below
    val hist = Array(conns) { LongArray(BUCKETS) }
    val errors = AtomicLong(); val total = AtomicLong()
    val measuring = AtomicBoolean(false); val stop = AtomicBoolean(false)

    fun bucket(us: Long): Int = if (us < 2000) us.toInt() else (2000 + ((us - 2000) / 100)).toInt().coerceAtMost(BUCKETS - 1)
    fun valueOf(b: Int): Long = if (b < 2000) b.toLong() else 2000 + (b - 2000) * 100L

    val reconnects = AtomicLong()
    val threads = (0 until conns).map { id ->
        platformThread(daemon = true) {
            while (!stop.get()) {
                try {
                    Socket("localhost", port).use { s ->
                        s.tcpNoDelay = true
                        val out = s.getOutputStream(); val input = s.getInputStream(); val buf = ByteArray(16384)
                        while (!stop.get()) {
                            val t0 = System.nanoTime()
                            out.write(request); out.flush()
                            var len = 0; var headEnd = -1
                            while (headEnd < 0) {
                                val n = input.read(buf, len, buf.size - len); if (n < 0) { reconnects.incrementAndGet(); return@use }
                                len += n
                                for (i in maxOf(0, len - n - 3)..len - 4) if (buf[i] == '\r'.code.toByte() && buf[i + 1] == '\n'.code.toByte() && buf[i + 2] == '\r'.code.toByte() && buf[i + 3] == '\n'.code.toByte()) { headEnd = i + 4; break }
                            }
                            val head = String(buf, 0, headEnd, Charsets.ISO_8859_1)
                            val cl = Regex("(?i)content-length:\\s*(\\d+)").find(head)?.groupValues?.get(1)?.toInt() ?: 0
                            var have = len - headEnd
                            while (have < cl) { val n = input.read(buf, 0, minOf(buf.size, cl - have)); if (n < 0) { reconnects.incrementAndGet(); return@use }; have += n }
                            val ok = head.startsWith("HTTP/1.1 200")
                            if (measuring.get()) {
                                if (ok) { hist[id][bucket((System.nanoTime() - t0) / 1000)]++; total.incrementAndGet() } else errors.incrementAndGet()
                            }
                            if (head.contains("Connection: close", ignoreCase = true)) { reconnects.incrementAndGet(); return@use }
                        }
                    }
                } catch (e: Exception) { if (!stop.get()) { reconnects.incrementAndGet(); Thread.sleep(5) } }
            }
        }
    }
    // CPU the SERVER process used during the measured window (SERVER_PID): how much work each request costs, independent of this client's own limit.
    // `ps` is the portable way to read another process's CPU time (the JVM cannot on macOS). Format: [[H:]M:]SS.cc, centisecond resolution.
    val serverPid = System.getenv("SERVER_PID")?.toLongOrNull()
    fun serverCpuNanos(): Long {
        if (serverPid == null) return 0
        val text = ProcessBuilder("ps", "-o", "time=", "-p", serverPid.toString()).redirectErrorStream(true).start().inputStream.bufferedReader().readText().trim()
        val parts = text.split(':'); if (parts.isEmpty() || text.isEmpty()) return 0
        var seconds = 0.0; for (p in parts) seconds = seconds * 60 + p.toDouble()
        return (seconds * 1e9).toLong()
    }
    Thread.sleep(warm); val cpu0 = serverCpuNanos(); measuring.set(true); val start = System.nanoTime()
    Thread.sleep(measure); measuring.set(false); val elapsed = (System.nanoTime() - start) / 1e9; val cpu1 = serverCpuNanos(); stop.set(true)

    val merged = LongArray(BUCKETS); hist.forEach { h -> for (i in h.indices) merged[i] += h[i] }
    fun pct(p: Double): Long { val target = (total.get() * p).toLong(); var seen = 0L; for (i in merged.indices) { seen += merged[i]; if (seen >= target) return valueOf(i) }; return valueOf(BUCKETS - 1) }
    val cpuPerReq = if (total.get() > 0 && cpu1 > cpu0) (cpu1 - cpu0) / 1000.0 / total.get() else 0.0
    println("rps=%.0f p50=%dus p99=%dus p999=%dus cpu=%.1fus/req errors=%d reconnects=%d".format(total.get() / elapsed, pct(0.5), pct(0.99), pct(0.999), cpuPerReq, errors.get(), reconnects.get()))
    System.exit(0)
}

/** A platform thread (not virtual), started at once. Java 11 has no Thread.ofPlatform(). */
internal fun platformThread(daemon: Boolean = false, block: () -> Unit): Thread = Thread(Runnable { block() }).apply { isDaemon = daemon; start() }
