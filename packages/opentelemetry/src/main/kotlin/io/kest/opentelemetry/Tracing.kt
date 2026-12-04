package io.kest.opentelemetry

import io.kest.core.AspectWrapper
import io.kest.core.DynamicModule
import io.kest.core.MethodAspect
import io.kest.core.MethodCall
import io.kest.core.Module
import io.kest.core.ProviderDef
import io.kest.http.HttpConfig
import io.kest.http.HttpRequest
import io.kest.http.HttpResponse
import io.kest.http.Middleware
import io.kest.http.client.ClientInterceptor
import io.kest.http.client.ClientRequest
import io.kest.http.client.ClientResponse
import io.opentelemetry.api.OpenTelemetry
import io.opentelemetry.api.common.AttributeKey
import io.opentelemetry.api.common.Attributes
import io.opentelemetry.api.trace.SpanKind
import io.opentelemetry.api.trace.StatusCode
import io.opentelemetry.api.trace.Tracer
import io.opentelemetry.api.trace.propagation.W3CTraceContextPropagator
import io.opentelemetry.context.Context
import io.opentelemetry.context.propagation.ContextPropagators
import io.opentelemetry.context.propagation.TextMapGetter
import io.opentelemetry.context.propagation.TextMapSetter
import io.opentelemetry.exporter.otlp.trace.OtlpGrpcSpanExporter
import io.opentelemetry.sdk.OpenTelemetrySdk
import io.opentelemetry.sdk.resources.Resource
import io.opentelemetry.sdk.trace.SdkTracerProvider
import io.opentelemetry.sdk.trace.export.BatchSpanProcessor
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor
import io.opentelemetry.sdk.trace.export.SpanExporter
import io.opentelemetry.sdk.trace.samplers.Sampler

class TracingOptions {
    var serviceName = "kest-app"
    var serviceVersion = ""
    /** Where to send spans over OTLP/gRPC, e.g. `http://localhost:4317`. Leave empty and set [exporter] to export somewhere else. */
    var otlpEndpoint = ""
    /** Any span exporter (console, Jaeger, an in-memory one for tests). Takes the place of [otlpEndpoint]. */
    var exporter: SpanExporter? = null
    /** Export each span as it ends instead of in batches (tests, debugging). */
    var immediate = false
    /** Fraction of new traces kept, 0 to 1. A request that arrives with a sampled trace context is always kept. */
    var sampleRatio = 1.0
}

/** The tracing setup: [openTelemetry] and the [tracer] for your own spans. */
@io.kest.core.Provided
class Tracing(val openTelemetry: OpenTelemetry, val tracer: Tracer, private val provider: SdkTracerProvider?) : AutoCloseable {
    /** Runs [block] in a span named [name]; an exception marks the span as failed and is rethrown. */
    inline fun <R> span(name: String, kind: SpanKind = SpanKind.INTERNAL, block: () -> R): R {
        val span = tracer.spanBuilder(name).setSpanKind(kind).startSpan()
        val scope = span.makeCurrent()
        try { return block() } catch (e: Throwable) { span.recordException(e); span.setStatus(StatusCode.ERROR, e.message ?: e.javaClass.simpleName); throw e }
        finally { scope.close(); span.end() }
    }
    /** The id of the trace the calling thread is in, or null: put it in log lines so a log can be found from its trace. */
    fun currentTraceId(): String? = io.opentelemetry.api.trace.Span.current().spanContext.takeIf { it.isValid }?.traceId
    override fun close() { provider?.close() }

    companion object {
        fun create(configure: TracingOptions.() -> Unit): Tracing {
            val o = TracingOptions().apply(configure)
            val exporter = o.exporter ?: if (o.otlpEndpoint.isNotEmpty()) OtlpGrpcSpanExporter.builder().setEndpoint(o.otlpEndpoint).build() else null
            val resource = Resource.getDefault().merge(Resource.create(Attributes.builder().put(AttributeKey.stringKey("service.name"), o.serviceName).also { if (o.serviceVersion.isNotEmpty()) it.put(AttributeKey.stringKey("service.version"), o.serviceVersion) }.build()))
            val builder = SdkTracerProvider.builder().setResource(resource).setSampler(Sampler.parentBased(Sampler.traceIdRatioBased(o.sampleRatio)))
            if (exporter != null) builder.addSpanProcessor(if (o.immediate) SimpleSpanProcessor.create(exporter) else BatchSpanProcessor.builder(exporter).build())
            val provider = builder.build()
            val sdk = OpenTelemetrySdk.builder().setTracerProvider(provider).setPropagators(ContextPropagators.create(W3CTraceContextPropagator.getInstance())).build()
            return Tracing(sdk, sdk.getTracer("io.kest"), provider)
        }
    }
}

private val headerGetter = object : TextMapGetter<HttpRequest> {
    override fun keys(c: HttpRequest) = c.headers.keys
    override fun get(c: HttpRequest?, key: String) = c?.header(key)
}

/**
 * A server span for every request: named `GET /users/{id}`-style (ids folded), with the HTTP method, path, status, and errors recorded.
 * A `traceparent` header from the caller continues its trace; the handler's own spans and outgoing calls become children, and the response carries `traceparent`.
 */
class TracingMiddleware(private val tracing: Tracing, private val ignore: Set<String> = emptySet()) : Middleware {
    override suspend fun handle(request: HttpRequest, next: suspend (HttpRequest) -> HttpResponse): HttpResponse {
        if (request.path in ignore) return next(request)
        val parent = tracing.openTelemetry.propagators.textMapPropagator.extract(Context.current(), request, headerGetter)
        val route = request.path.split('/').joinToString("/") { if (Regex("^(\\d+|[0-9a-fA-F]{8}-[0-9a-fA-F-]{27}|[0-9a-fA-F]{16,})$").matches(it)) "{id}" else it }.ifEmpty { "/" }
        val span = tracing.tracer.spanBuilder("${request.method} $route").setParent(parent).setSpanKind(SpanKind.SERVER)
            .setAttribute("http.request.method", request.method.name).setAttribute("url.path", request.path).setAttribute("http.route", route).startSpan()
        val scope = span.makeCurrent()
        try {
            val r = next(request)
            span.setAttribute("http.response.status_code", r.status.toLong())
            if (r.status >= 500) span.setStatus(StatusCode.ERROR)
            val out = LinkedHashMap<String, String>()
            tracing.openTelemetry.propagators.textMapPropagator.inject(Context.current(), out, TextMapSetter { c, k, v -> c!![k] = v })
            return if (out.isEmpty()) r else r.withHeaders(out)
        } catch (e: Throwable) { span.recordException(e); span.setStatus(StatusCode.ERROR, e.message ?: e.javaClass.simpleName); throw e }
        finally { scope.close(); span.end() }
    }
}

/** `container.http(adapter) { useTracing(tracing) }`. */
fun HttpConfig.useTracing(tracing: Tracing, ignore: Set<String> = setOf("/metrics", "/health")) = useMiddleware(TracingMiddleware(tracing, ignore))

/** Outgoing calls through `HttpClientService` become client spans and carry `traceparent`: `HttpClientModule.register { interceptor(TracingClientInterceptor(tracing)) }`. */
class TracingClientInterceptor(private val tracing: Tracing) : ClientInterceptor {
    override fun intercept(request: ClientRequest, next: (ClientRequest) -> ClientResponse): ClientResponse {
        val span = tracing.tracer.spanBuilder("HTTP ${request.method}").setSpanKind(SpanKind.CLIENT).setAttribute("http.request.method", request.method).setAttribute("url.full", request.url).startSpan()
        val scope = span.makeCurrent()
        try {
            val headers = LinkedHashMap(request.headers)
            tracing.openTelemetry.propagators.textMapPropagator.inject(Context.current(), headers, TextMapSetter { c, k, v -> c!![k] = v })
            val r = next(ClientRequest(request.method, request.url, headers, request.body))
            span.setAttribute("http.response.status_code", r.status.toLong()); if (r.status >= 500) span.setStatus(StatusCode.ERROR)
            return r
        } catch (e: Throwable) { span.recordException(e); span.setStatus(StatusCode.ERROR, e.message ?: e.javaClass.simpleName); throw e }
        finally { scope.close(); span.end() }
    }
}

/** A span around the method, named [value] (default `Class.method`). Needs an `open` class and method; the method sees the span as the current one, so spans it opens nest under it. */
@MethodAspect(TracedAspect::class)
@Target(AnnotationTarget.FUNCTION, AnnotationTarget.CLASS) @Retention(AnnotationRetention.RUNTIME)
annotation class Traced(val value: String = "")

class TracedAspect(private val tracing: Tracing) : AspectWrapper {
    override fun around(annotation: Annotation, call: MethodCall): Any? =
        tracing.span((annotation as Traced).value.ifEmpty { "${call.className}.${call.method}" }) { call.proceed() }
}

/** `import(OpenTelemetryModule.forRoot { serviceName = "orders"; otlpEndpoint = "http://collector:4317" })` makes [Tracing] injectable and enables `@Traced`. */
@Module(global = true)
class OpenTelemetryModule {
    companion object {
        @JvmStatic fun register(configure: TracingOptions.() -> Unit): DynamicModule = forRoot(configure)
        @JvmStatic fun registerAsync(configure: TracingOptions.(io.kest.core.Resolver) -> Unit): DynamicModule = forRootAsync(configure)
        @JvmStatic fun forRootAsync(configure: TracingOptions.(io.kest.core.Resolver) -> Unit): DynamicModule =
            DynamicModule.async(OpenTelemetryModule::class, listOf(Tracing::class, TracedAspect::class)) { r -> forRoot { configure(r) } }
        @kotlin.jvm.JvmName("typedAsync")
        inline fun <reified A : Any> forRootAsync(crossinline configure: TracingOptions.(A) -> Unit): DynamicModule = forRootAsync { r -> configure(r.get(A::class)) }

        @JvmStatic fun forRoot(configure: TracingOptions.() -> Unit = {}): DynamicModule {
            val t = Tracing.create(configure)
            return DynamicModule(OpenTelemetryModule::class, listOf(
                ProviderDef(type = Tracing::class, factory = { t }),
                ProviderDef(type = TracedAspect::class, factory = { TracedAspect(t) }),
            ))
        }
    }
}
