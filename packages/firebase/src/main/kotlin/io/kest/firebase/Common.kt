package io.kest.firebase

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Instant
import java.util.concurrent.ExecutionException
import java.util.concurrent.Future

/** The Firebase Admin SDK blocks. Every call runs on the IO pool, so the request coroutine stays free. */
internal suspend fun <T> blocking(block: () -> T): T = withContext(Dispatchers.IO) { block() }

/** Waits for a Firebase future and throws the real cause, not Java's ExecutionException wrapper. */
internal fun <T> Future<T>.resolve(): T = try { get() } catch (e: ExecutionException) { throw e.cause ?: e }

internal suspend fun <T> Future<T>.await(): T = blocking { resolve() }

/** Epoch milliseconds as an ISO-8601 string, or null when the SDK has no value (it reports 0). */
internal fun Long?.isoTime(): String? = this?.takeIf { it > 0 }?.let { Instant.ofEpochMilli(it).toString() }
