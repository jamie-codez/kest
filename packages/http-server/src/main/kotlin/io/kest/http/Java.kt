package io.kest.http

import io.kest.core.Container
import io.kest.core.runSuspend
import java.util.function.Consumer
import kotlin.reflect.KClass

// Java-friendly entry points. Kotlin's `suspend` functions are awkward from Java, so Java code extends these blocking
// base classes instead. Handlers run on virtual threads, so blocking is cheap.

/** Java: `class MyGuard extends BlockingGuard { public boolean check(ExecutionContext ctx) { ... } }` */
abstract class BlockingGuard : Guard {
    abstract fun check(ctx: ExecutionContext): Boolean
    final override suspend fun canActivate(ctx: ExecutionContext): Boolean = check(ctx)
}

fun interface BlockingCall { fun proceed(): Any? }

/** Java: implement [around] and call `next.proceed()` to run the rest of the chain. */
abstract class BlockingInterceptor : Interceptor {
    abstract fun around(ctx: ExecutionContext, next: BlockingCall): Any?
    final override suspend fun intercept(ctx: ExecutionContext, next: CallHandler): Any? = around(ctx) { runSuspend { next.handle() } }
}

/** Java: implement [handle]; call `next.apply(request)` to continue. */
abstract class BlockingMiddleware : Middleware {
    abstract fun handle(request: HttpRequest, next: java.util.function.Function<HttpRequest, HttpResponse>): HttpResponse
    final override suspend fun handle(request: HttpRequest, next: suspend (HttpRequest) -> HttpResponse): HttpResponse =
        handle(request) { r -> runSuspend { next(r) } }
}

/** Java: list the exception classes in [exceptionTypes] and implement [handle]; return null to decline. */
abstract class BlockingExceptionFilter : ExceptionFilter {
    open val exceptionTypes: List<Class<out Throwable>> get() = emptyList()
    abstract fun handle(exception: Throwable, ctx: ExecutionContext): HttpResponse?
    final override val catches: List<KClass<out Throwable>> get() = exceptionTypes.map { it.kotlin }
    final override suspend fun catch(exception: Throwable, ctx: ExecutionContext): HttpResponse? = handle(exception, ctx)
}

/** Java: `KestHttp.start(container, new NettyHttpAdapter(8080), http -> { http.useGuards(AuthGuard.class); })` */
object KestHttp {
    @JvmStatic fun start(container: Container, adapter: HttpAdapter, configure: Consumer<HttpConfig>): RunningServer =
        container.http(adapter, null) { configure.accept(this) }

    @JvmStatic fun start(container: Container, adapter: HttpAdapter): RunningServer = container.http(adapter)
}
