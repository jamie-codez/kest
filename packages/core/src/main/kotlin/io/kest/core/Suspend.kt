package io.kest.core

import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine

/** Runs a suspend block to completion on the calling thread. Handler code runs on virtual threads, where blocking here is cheap. */
fun <T> runSuspend(block: suspend () -> T): T {
    val done = CompletableFuture<T>()
    block.startCoroutine(object : Continuation<T> {
        override val context = EmptyCoroutineContext
        override fun resumeWith(result: Result<T>) { result.fold({ done.complete(it) }, { done.completeExceptionally(it) }) }
    })
    try { return done.get() } catch (e: ExecutionException) { throw e.cause ?: e }
}
