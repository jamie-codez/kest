package io.kest.core

import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking

/**
 * Runs a suspend block to completion on the calling thread: the bridge from blocking code (a request thread, a job, a listener) to coroutines.
 *
 * The coroutine runs on this thread's event loop, so when it suspends and resumes it is still on this thread. Thread-bound state such as the
 * [RequestContext] and open transactions therefore stays valid across `delay`, `await` and other suspension points.
 */
fun <T> runSuspend(block: suspend () -> T): T = runBlocking { block() }

/** Like [runSuspend], but cancelling [job] cancels the coroutine. The adapters use it to stop a request whose client has disconnected. */
fun <T> runSuspendCancellable(job: Job, block: suspend () -> T): T = runBlocking(job) { block() }

/** Marks an exception that retrying cannot fix (an open circuit breaker, a bad request). `@Retry` never retries it. */
interface NotRetryable

/** Marks an exception that carries the HTTP status it failed with, so `@Retry(statuses = [...])` can tell a 503 from a 404. */
interface HasStatusCode {
    val statusCode: Int
}
