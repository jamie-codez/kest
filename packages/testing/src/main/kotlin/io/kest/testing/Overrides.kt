package io.kest.testing

import io.kest.core.Overrides
import io.kest.http.ExceptionFilter
import io.kest.http.ExecutionContext
import io.kest.http.Guard
import io.kest.http.Interceptor
import io.kest.http.Middleware
import io.kest.http.Pipe
import kotlin.reflect.KClass

// NestJS: `Test.createTestingModule(...).overrideGuard(AuthGuard).useValue(fake).overrideProvider(Mailer).useValue(fake)`.
// Here, inside `Testing.createModule<AppModule> { ... }`:

/** Replaces the guard class [type] wherever it is used (`@UseGuards`, a decorator, a global guard) with [replacement]. */
fun Overrides.overrideGuard(type: KClass<out Guard>, replacement: Guard) = overrideWith(type, replacement)

/** A guard that decides with a function: `overrideGuard(JwtAuthGuard::class) { ctx -> true }`. */
fun Overrides.overrideGuard(type: KClass<out Guard>, decide: suspend (ExecutionContext) -> Boolean) = overrideWith(type, Guard { decide(it) })

/** Lets every request through the guard [type]: `overrideGuard(JwtAuthGuard::class)` is the usual "turn auth off" for a test. */
fun Overrides.overrideGuard(type: KClass<out Guard>) = overrideWith(type, Guard { true })

fun Overrides.overrideInterceptor(type: KClass<out Interceptor>, replacement: Interceptor) = overrideWith(type, replacement)
fun Overrides.overridePipe(type: KClass<out Pipe>, replacement: Pipe) = overrideWith(type, replacement)
fun Overrides.overrideFilter(type: KClass<out ExceptionFilter>, replacement: ExceptionFilter) = overrideWith(type, replacement)
fun Overrides.overrideMiddleware(type: KClass<out Middleware>, replacement: Middleware) = overrideWith(type, replacement)

/** `overrideProvider(Mailer::class, FakeMailer())`: the replacement may be any object (a hand-written fake, a Mockito mock). */
fun Overrides.overrideProvider(type: KClass<*>, replacement: Any) = overrideWith(type, replacement)

/** `overrideProvider(Mailer::class) { FakeMailer() }`: built when the application starts. */
fun Overrides.overrideProvider(type: KClass<*>, factory: () -> Any) = overrideWith(type, factory())

/** Java: `overrides.overrideProvider(Mailer.class, fake)`. */
fun Overrides.overrideProvider(type: Class<*>, replacement: Any) = overrideWith(type.kotlin, replacement)
