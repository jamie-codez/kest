package io.kest.reflect

import io.kest.core.*
import io.kest.http.*
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.Optional
import kotlin.reflect.KClass

/**
 * Builds module descriptors from annotations at start-up, for classes the Kest processor never saw (Scala, Groovy, Java without KSP). It produces the same
 * `ModuleDescriptor` / `ProviderDef` / `HttpController` objects the processor generates, so everything after start-up behaves the same. Registered with
 * `META-INF/services/io.kest.core.DescriptorResolver`, so `Kest.run(AppModule.class)` finds it by itself.
 */
class ReflectiveDescriptors : DescriptorResolver {
    override fun resolve(module: Class<*>): ModuleDescriptor? = ModuleReader.read(module)
}

internal object ModuleReader {
    private val reading = ThreadLocal.withInitial { ArrayDeque<Class<*>>() }

    fun read(cls: Class<*>): ModuleDescriptor? {
        val m = cls.getAnnotation(io.kest.core.Module::class.java) ?: return null
        val stack = reading.get()
        if (cls in stack) throw KestException("Circular module import: ${(stack + cls).joinToString(" -> ") { it.simpleName }}. Break it with @Module(forwardImports = ...) on one side.")
        stack.addLast(cls)
        try {
            val imports = m.imports.map { Kest.descriptorOf(it) }
            val providers = m.providers.map { ProviderReader.provider(cls, "providers", it.java) }
            val controllers = m.controllers.map { ProviderReader.provider(cls, "controllers", it.java) }
            val forward = m.forwardImports.toList()
            return object : ModuleDescriptor(
                type = cls.kotlin, imports = imports, providers = providers, controllers = controllers,
                exports = m.exports.filter { it.java.getAnnotation(io.kest.core.Module::class.java) == null }, global = m.global,
            ) {
                // read lazily, so two modules can refer to each other
                override val forwardImports: List<ModuleDescriptor> get() = forward.map { Kest.descriptorOf(it) }
            }
        } finally { stack.removeLast() }
    }
}

internal object ProviderReader {
    fun provider(owner: Class<*>, list: String, cls: Class<*>): ProviderDef {
        val injectable = cls.getAnnotation(Injectable::class.java)
        val controller = cls.getAnnotation(Controller::class.java)
        val stereotype = cls.annotations.any { it.annotationClass.java.isAnnotationPresent(Injectable::class.java) }
        if (injectable == null && controller == null && !stereotype)
            throw KestException("${owner.simpleName}: '${cls.name}' is listed in '$list' but is not annotated with @Injectable, @Controller or @Repository")
        if (cls.isInterface || Modifier.isAbstract(cls.modifiers)) throw KestException("${cls.name} (in ${owner.simpleName}) must be a concrete class to be a provider")
        val attachments = listOfNotNull(controller?.let { ControllerReader.read(cls, it) })
        return ProviderDef(type = cls.kotlin, binds = injectable?.binds?.toList() ?: emptyList(), scope = injectable?.scope ?: Scope.SINGLETON, attachments = attachments, factory = factory(cls))
    }

    /** `@Value("key", default = "...")`: read from the `ConfigService` the application imported. */
    private fun valueDep(annotation: Annotation, type: kotlin.reflect.KType, optional: Boolean): (Resolver) -> Any? {
        val a = annotation as io.kest.config.Value
        val dflt = a.default.takeIf { it != io.kest.config.Value.NONE }
        return { r -> r.get(io.kest.config.ConfigService::class).injected(a.value, type, dflt, optional) }
    }

    /** The public constructor with the most parameters, each filled from the container (or by `@Inject("name")`, or null for a `@Nullable` one that is missing). */
    private fun factory(cls: Class<*>): (Resolver) -> Any {
        val ctor = cls.constructors.filter { Modifier.isPublic(it.modifiers) }.maxByOrNull { it.parameterCount }
            ?: throw KestException("${cls.name} needs a public constructor")
        val deps: List<(Resolver) -> Any?> = ctor.parameters.map { p ->
            val token = p.getAnnotation(Inject::class.java)?.value
            val nullable = p.annotations.any { it.annotationClass.java.simpleName.equals("Nullable", true) }
            val wrapped = p.type == Optional::class.java
            val target = if (wrapped) (p.parameterizedType as? java.lang.reflect.ParameterizedType)?.actualTypeArguments?.firstOrNull()?.rawClass ?: Any::class.java else p.type
            @Suppress("UNCHECKED_CAST") val kclass = target.kotlin as KClass<Any>
            val value = p.annotations.firstOrNull { it.annotationClass.java.name == "io.kest.config.Value" }
            when {
                value != null -> valueDep(value, p.parameterizedType.toKType(), nullable || wrapped).let { dep -> if (wrapped) { r: Resolver -> Optional.ofNullable(dep(r)) } else dep }
                token != null -> { r: Resolver -> if (nullable) r.getOrNull(Token<Any>(token)) else r.get(Token<Any>(token)) }
                p.type == Resolver::class.java -> { r: Resolver -> r }
                wrapped -> { r: Resolver -> Optional.ofNullable(r.getOrNull(kclass)) }
                nullable -> { r: Resolver -> r.getOrNull(kclass) }
                else -> { r: Resolver -> r.get(kclass) }
            }
        }
        return { r -> try { ctor.newInstance(*deps.map { it(r) }.toTypedArray()) } catch (e: InvocationTargetException) { throw e.targetException } }
    }
}

internal object ControllerReader {
    private fun verb(m: Method): Pair<HttpMethod, String>? {
        m.getAnnotation(Get::class.java)?.let { return HttpMethod.GET to it.value }
        m.getAnnotation(Post::class.java)?.let { return HttpMethod.POST to it.value }
        m.getAnnotation(Put::class.java)?.let { return HttpMethod.PUT to it.value }
        m.getAnnotation(Patch::class.java)?.let { return HttpMethod.PATCH to it.value }
        m.getAnnotation(Delete::class.java)?.let { return HttpMethod.DELETE to it.value }
        m.getAnnotation(Sse::class.java)?.let { return HttpMethod.GET to it.value }
        return null
    }

    fun read(cls: Class<*>, c: Controller): HttpController? {
        val routes = cls.methods.filter { !it.isBridge && !it.isSynthetic && verb(it) != null }.sortedBy { it.name }.map { route(cls, it) }
        if (routes.isEmpty()) return null
        val d = decoratorsOf(cls)
        return HttpController(basePath = c.value, routes = routes, guards = d.guards, metadata = d.metadata, interceptors = d.interceptors, filters = d.filters,
            pipes = d.pipes, versions = d.versions, nonBlocking = cls.isAnnotationPresent(NonBlocking::class.java), host = c.host)
    }

    private fun route(cls: Class<*>, m: Method): RouteDef {
        val (http, path) = verb(m)!!
        val binders = bindersOf(m)
        val d = decoratorsOf(m)
        val redirect = m.getAnnotation(Redirect::class.java)
        val returnType = runCatching { m.genericReturnType }.getOrNull()?.takeIf { it != Void.TYPE && it != Void::class.java && it.rawClass != Any::class.java }?.let { runCatching { it.toKType() }.getOrNull() }
        m.isAccessible = true
        return RouteDef(
            method = http, path = path, returnType = returnType, name = m.name, guards = d.guards, metadata = d.metadata, interceptors = d.interceptors,
            filters = d.filters, pipes = d.pipes, versions = d.versions, httpCode = m.getAnnotation(HttpCode::class.java)?.value ?: 0,
            responseHeaders = m.getAnnotationsByType(SetHeader::class.java).map { it.name to it.value },
            redirectUrl = redirect?.url, redirectStatus = redirect?.status ?: 302, nonBlocking = m.isAnnotationPresent(NonBlocking::class.java),
            sse = m.isAnnotationPresent(Sse::class.java),
        ) { controller, ctx ->
            val args = binders.map { it(ctx) }.toTypedArray()
            val result = try { m.invoke(controller, *args) } catch (e: InvocationTargetException) { throw e.targetException }
            if (result is java.util.concurrent.CompletionStage<*>) result.toCompletableFuture().get() else result      // a CompletableFuture is awaited on the request's virtual thread
        }
    }
}
