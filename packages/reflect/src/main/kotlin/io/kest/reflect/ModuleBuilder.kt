package io.kest.reflect

import io.kest.core.*
import io.kest.http.*
import java.util.function.BiFunction
import java.util.function.Function

/**
 * Builds a module from plain functions, for languages where annotations are awkward (Clojure) or when you want to assemble a module in code. It makes the same
 * descriptors the processor and the annotation reader make, so a module built here can be imported by, or can import, any other.
 *
 * ```
 * ModuleBuilder(AppModule.class)
 *     .imports(JacksonJsonModule.class)
 *     .provide(Greeter.class, r -> new Greeter())
 *     .controller(GreetController.class, "/greet", r -> new GreetController(),
 *         ModuleBuilder.route(HttpMethod.GET, "/{name}", (self, ctx) -> Map.of("hello", ctx.getPathParams().get("name"))))
 *     .build()
 * ```
 * [id] is any class, used only as the module's name and identity (a Clojure `definterface` is enough).
 */
class ModuleBuilder(private val id: Class<*>) {
    private val imports = mutableListOf<Class<*>>()
    private val importDescriptors = mutableListOf<ModuleDescriptor>()
    private val providers = mutableListOf<ProviderDef>()
    private val controllers = mutableListOf<ProviderDef>()
    private val exports = mutableListOf<Class<*>>()
    private var global = false

    fun imports(vararg modules: Class<*>) = apply { imports += modules }
    fun importing(vararg modules: ModuleDescriptor) = apply { importDescriptors += modules }
    fun global(value: Boolean = true) = apply { global = value }
    fun exports(vararg types: Class<*>) = apply { exports += types }

    fun provide(type: Class<*>, factory: Function<Resolver, Any>) = apply { providers += ProviderDef(type = type.kotlin, factory = { factory.apply(it) }) }
    fun provide(type: Class<*>, scope: Scope, factory: Function<Resolver, Any>) = apply { providers += ProviderDef(type = type.kotlin, scope = scope, factory = { factory.apply(it) }) }

    /** [type] names the controller (and is what `Resolver.get(type)` returns); each route handler is given that instance and the request context. */
    fun controller(type: Class<*>, basePath: String, factory: Function<Resolver, Any>, vararg routes: RouteDef) = apply {
        controllers += ProviderDef(type = type.kotlin, attachments = listOf(HttpController(basePath = basePath, routes = routes.toList())), factory = { factory.apply(it) })
    }

    fun build(): ModuleDescriptor {
        val resolved = imports.map { Kest.descriptorOf(it.kotlin) } + importDescriptors
        return object : ModuleDescriptor(type = id.kotlin, imports = resolved, providers = providers.toList(), controllers = controllers.toList(), exports = exports.map { it.kotlin }, global = global) {}
    }

    companion object {
        /** A route whose handler is a function of (controller, context). */
        @JvmStatic @JvmOverloads fun route(method: HttpMethod, path: String, handler: BiFunction<Any, HttpContext, Any?>, httpCode: Int = 0, name: String = "") =
            RouteDef(method = method, path = path, name = name.ifEmpty { "${method.name} $path" }, httpCode = httpCode) { self, ctx -> val r = handler.apply(self, ctx); if (r is java.util.concurrent.CompletionStage<*>) r.toCompletableFuture().get() else r }
    }
}
