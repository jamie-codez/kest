package io.kest.core

import kotlin.reflect.KClass

/**
 * A provider key that is not a class, like a NestJS injection token: `Token<String>("db.url")`. Two tokens with the same name are
 * the same key. Register with `provide(Token<String>("db.url")) { "..." }`, inject with `@Inject("db.url") url: String`.
 */
class Token<T : Any>(val name: String) {
    override fun equals(other: Any?) = other is Token<*> && other.name == name
    override fun hashCode() = name.hashCode()
    override fun toString() = "Token($name)"
}

/** Looks providers up. Passed to generated factories. */
interface Resolver {
    fun <T : Any> get(type: KClass<T>): T
    fun <T : Any> getOrNull(type: KClass<T>): T?
    fun <T : Any> get(token: Token<T>): T = getOrNull(token) ?: throw KestException("No provider registered for $token")
    fun <T : Any> getOrNull(token: Token<T>): T?
}

/**
 * Lifecycle hooks, as in NestJS. Startup order: [OnModuleInit] (after every provider exists), then [OnApplicationBootstrap].
 * Shutdown order (reverse of creation): [OnModuleDestroy], [BeforeApplicationShutdown], [OnApplicationShutdown].
 * [OnInit] and [OnShutdown] are the short forms of the first and last.
 */
interface OnModuleInit { fun onModuleInit() }
interface OnApplicationBootstrap { fun onApplicationBootstrap() }
interface OnModuleDestroy { fun onModuleDestroy() }
interface BeforeApplicationShutdown { fun beforeApplicationShutdown(signal: String?) }
interface OnApplicationShutdown { fun onApplicationShutdown(signal: String?) }
interface OnInit { fun onInit() }
interface OnShutdown { fun onShutdown() }

/**
 * One provider, as emitted by the KSP processor.
 * [factory] is plain generated Kotlin that calls the constructor: no reflection.
 */
class ProviderDef(
    val type: KClass<*>,
    val binds: List<KClass<*>> = emptyList(),
    val scope: Scope = Scope.SINGLETON,
    /**
     * Transport metadata emitted by the processor, e.g. `io.kest.http.HttpController` (routes). Core never looks inside:
     * each transport package (http-server, websocket, kafka...) picks out the attachment types it understands.
     */
    val attachments: List<Any> = emptyList(),
    /** When set, this provider is registered under a [Token] instead of (as well as, for [binds]) its class. */
    val token: Token<*>? = null,
    val factory: (Resolver) -> Any,
) {
    internal val keys: List<Any> get() = listOf(token ?: type) + binds

    /**
     * The same provider as its own definition: a module configured twice gets its own instances of its static providers, so each
     * singleton is keyed and owned by the node it is registered in.
     */
    internal fun fresh(): ProviderDef = ProviderDef(type, binds, scope, attachments, token, factory)
}

/**
 * A module configured at startup, like NestJS `TypeOrmModule.forRoot(...)`: its providers are created from values only the
 * application knows (a database URL, a secret). Build it in a module's `forRoot` function and pass it to
 * `Kest.run<AppModule> { import(OrmModule.forRoot { ... }) }`. Its providers are visible everywhere.
 */
class DynamicModule @JvmOverloads constructor(
    val module: KClass<*>,
    val providers: List<ProviderDef> = emptyList(),
    /** Other dynamic modules this one is built from, NestJS `imports: [ConfigModule, TypeOrmModule.forRootAsync(...)]`. They are registered with it. */
    val imports: List<DynamicModule> = emptyList(),
    /** NestJS `exports`. Informational: every provider is already visible everywhere, so nothing is hidden by leaving it out. */
    val exports: List<KClass<*>> = emptyList(),
    /** NestJS `global`. Informational, as above. */
    val global: Boolean = true,
    /** Imports written with [forwardRef], NestJS `imports: [forwardRef(() => X)]`: built when they are first needed, so two dynamic modules can import each other. */
    val forwardImports: List<ForwardRef<DynamicModule>> = emptyList(),
    /** Tokens this module exports, NestJS `exports: [getRepositoryToken(User)]`: the providers registered under them are visible to the modules that import it. */
    val exportTokens: List<Token<*>> = emptyList(),
    /**
     * A disabled module, as `ConditionalModule.registerWhen` returns when its condition is false: it registers nothing, so the
     * `@Module` metadata of [module] is not merged in (its providers, controllers and imports stay out of the application).
     */
    val inactive: Boolean = false,
) {
    /**
     * This module followed by everything it imports, depth first, each once. A forward import whose module class is already in [seen] is not added again,
     * which is what stops two dynamic modules that import each other from building one another forever.
     */
    internal fun flatten(seen: MutableSet<DynamicModule> = java.util.Collections.newSetFromMap(java.util.IdentityHashMap())): List<DynamicModule> {
        if (!seen.add(this)) return emptyList()
        val out = ArrayList<DynamicModule>().apply { add(this@DynamicModule) }
        imports.forEach { out += it.flatten(seen) }
        for (ref in forwardImports) { val m = ref.get(); if (seen.none { it.module == m.module }) out += m.flatten(seen) }
        return out
    }

    /** Builder for your own configurable modules (NestJS `static forRoot(options): DynamicModule { module, imports, providers, exports, global }`). */
    class Builder(private val module: KClass<*>) {
        private val imports = ArrayList<DynamicModule>(); private val providers = ArrayList<ProviderDef>(); private val exports = ArrayList<KClass<*>>()
        private val forwardImports = ArrayList<ForwardRef<DynamicModule>>()
        private val exportTokens = ArrayList<Token<*>>()
        var global: Boolean = true
        fun imports(vararg modules: DynamicModule) { imports += modules }
        /**
         * NestJS `imports: [forwardRef(() => OtherModule)]`, for two dynamic modules that import each other:
         * `imports(forwardRef { OtherModule.forRoot() })`. The module is built the first time it is needed, once.
         */
        fun imports(vararg modules: ForwardRef<DynamicModule>) { forwardImports += modules }
        /** NestJS `exports: [token]`: a provider registered under [tokens] is visible to the modules that import this one. */
        fun exportTokens(vararg tokens: Token<*>) { exportTokens += tokens }
        fun exports(vararg types: KClass<*>) { exports += types }
        /** A ready value: `provide(PostgresOptions::class, options)`. */
        fun <T : Any> provide(type: KClass<T>, value: T) { providers += ProviderDef(type = type, factory = { value }) }
        /** NestJS `useFactory`, with the container to inject from: `provide(Pool::class) { r -> Pool(r.get(ConfigService::class).getOrThrow<String>("db.url")) }`. */
        fun <T : Any> provide(type: KClass<T>, factory: (Resolver) -> T) { providers += ProviderDef(type = type, factory = factory) }
        /** Registered under a token. */
        fun <T : Any> provide(token: Token<T>, factory: (Resolver) -> T) { providers += ProviderDef(type = Any::class, token = token, factory = factory) }

        /** NestJS `{ provide: 'CONNECTION', useFactory: async () => ... }`: a factory that may suspend (connect, read a secret). Startup waits for it. */
        fun <T : Any> provideAsync(token: Token<T>, factory: suspend (Resolver) -> T) { providers += ProviderDef(type = Any::class, token = token, factory = { r -> runSuspend { factory(r) } }) }
        fun <T : Any> provideAsync(type: KClass<T>, factory: suspend (Resolver) -> T) { providers += ProviderDef(type = type, factory = { r -> runSuspend { factory(r) } }) }
        inline fun <reified T : Any> provide(value: T) = provide(T::class, value)
        inline fun <reified T : Any> provide(noinline factory: (Resolver) -> T) = provide(T::class, factory)
        internal fun build() = DynamicModule(module, providers.toList(), imports.toList(), exports.toList(), global, forwardImports.toList(), exportTokens.toList())
    }

    companion object {
        /**
         * A module you write yourself, NestJS-style:
         * ```
         * @Module class PostgresModule { companion object {
         *     fun forRoot(options: PostgresOptions = PostgresOptions()) = DynamicModule.create(PostgresModule::class) {
         *         global = options.isGlobal
         *         imports(ConfigModule.forRoot(), OrmModule.forRootAsync { config: ConfigService -> buildPostgresOptions(config) })
         *         provide(options)
         *     }
         * } }
         * ```
         */
        @JvmStatic fun create(module: KClass<*>, configure: Builder.() -> Unit): DynamicModule = Builder(module).apply(configure).build()
        @JvmStatic fun create(module: Class<*>, configure: java.util.function.Consumer<Builder>): DynamicModule = create(module.kotlin) { configure.accept(this) }

        /**
         * A dynamic module whose settings come from other providers, NestJS `forRootAsync({ inject: [ConfigService], useFactory })`. The module is built the first time one of
         * its [provides] is needed, from the container, so [build] can read the `ConfigService` (or anything else registered): `async(JwtModule::class, listOf(JwtService::class)) { r -> JwtModule.register { secret = r.get(ConfigService::class).getOrThrow("jwt.secret") } }`.
         * [provides] must list every type the built module registers.
         */
        @JvmStatic fun async(module: KClass<*>, provides: List<KClass<*>>, build: (Resolver) -> DynamicModule): DynamicModule {
            val built = java.util.concurrent.atomic.AtomicReference<DynamicModule?>()
            fun module(r: Resolver): DynamicModule = built.get() ?: synchronized(built) { built.get() ?: build(r).also { built.set(it) } }
            return DynamicModule(module, provides.map { type ->
                ProviderDef(type = type, factory = { r ->
                    val def = module(r).providers.firstOrNull { it.type == type } ?: throw KestException("The async module ${module.simpleName} did not register ${type.qualifiedName}")
                    def.factory(r)
                })
            })
        }

        /** For Java: `DynamicModule.of(OrmModule.class, providers)`. */
        @JvmStatic fun of(module: Class<*>, providers: List<ProviderDef>) = DynamicModule(module.kotlin, providers)
    }
}

/**
 * A module that is configured at compile time and so can be named in `@Module(imports = [...])`: annotations cannot hold a runtime
 * `ClientsModule.register(...)` call, so write the configuration as an object that implements this, and import the object:
 * ```
 * @Module object MathClients : ConfigurableModule {
 *     override fun definition() = ClientsModule.register { client("MATH_SERVICE", TcpOptions(port = 4000)) }
 * }
 * @Module(imports = [MathClients::class]) class AppModule
 * ```
 * Its [definition] is registered with the container, once, as if it had been passed to `Kest.import`.
 */
interface ConfigurableModule {
    fun definition(): DynamicModule
}

/** The single instance of a Kotlin `object` (its static INSTANCE field), or null for a class. No kotlin-reflect needed. */
internal fun instanceOf(type: KClass<*>): Any? = try { type.java.getField("INSTANCE").get(null) } catch (_: Exception) { null }

/** Generated, one per @Module class, named `<Module>_Kest`. */
abstract class ModuleDescriptor(
    val type: KClass<*>,
    val imports: List<ModuleDescriptor> = emptyList(),
    val providers: List<ProviderDef> = emptyList(),
    val controllers: List<ProviderDef> = emptyList(),
    val exports: List<KClass<*>> = emptyList(),
    val global: Boolean = false,
) {
    /** Imports that may be circular, read lazily so two generated descriptors can refer to each other (see `@Module(forwardImports)`). */
    open val forwardImports: List<ModuleDescriptor> get() = emptyList()
}

open class KestException(message: String) : RuntimeException(message)
class ProviderNotFoundException(type: KClass<*>) :
    KestException("No provider registered for ${type.qualifiedName}. If it is configured at startup (a database, a secret), " +
        "import its module with `Kest.run<AppModule> { import(TheModule.forRoot { ... }) }`.")
class DuplicateProviderException(type: KClass<*>) :
    KestException("More than one provider registered for ${type.qualifiedName}")
/** A request-scoped provider was asked for outside a request. The container uses it to find which providers must be request-scoped too. */
class RequestScopeRequired(type: KClass<*>) : KestException("${type.qualifiedName} is request-scoped, so it can only be used while a request is being handled")
class CircularDependencyException(path: List<String>) :
    KestException("Circular constructor dependency: ${path.joinToString(" -> ")}")

/** Holds the resolver that is currently constructing an object, so `by inject()` can capture it. */
internal object Construction {
    private val current = ThreadLocal<Resolver?>()
    fun get(): Resolver? = current.get()
    fun <R> with(resolver: Resolver, block: () -> R): R {
        val previous = current.get()
        current.set(resolver)
        try { return block() } finally { current.set(previous) }
    }
}

/**
 * A module as the container sees it: a static `@Module` or a dynamic module. Its providers are built in its own scope, and what it
 * exports is what the modules that import it can inject. The same class provided by two modules is two providers, as in NestJS.
 */
internal class Node(
    val module: KClass<*>,
    val providers: List<ProviderDef>,
    val exports: List<KClass<*>>,
    val global: Boolean,
    val dynamic: Boolean,
    val exportTokens: List<Token<*>> = emptyList(),
) {
    val imports = ArrayList<Node>()
}

class Container internal constructor(
    root: ModuleDescriptor,
    overrides: Map<Any, ProviderDef>,
    dynamic: List<DynamicModule> = emptyList(),
) : Resolver, AutoCloseable {

    /** Every static module reachable from the root, deduplicated, imports first. */
    var modules: List<ModuleDescriptor>; private set

    private val overrideDefs: Map<Any, ProviderDef> = overrides
    private val staticNodes = java.util.IdentityHashMap<ModuleDescriptor, Node>()
    private val dynamicNodes = java.util.IdentityHashMap<DynamicModule, Node>()
    private val dynamicByModule = HashMap<KClass<*>, Node>()
    private val allNodes = ArrayList<Node>()                     // imports before the modules that import them
    private val owner = java.util.IdentityHashMap<ProviderDef, Node>()
    private val allDefs = ArrayList<ProviderDef>()
    private val globalDefs = HashMap<Any, ProviderDef>()         // what every module can inject
    private val anyDefs = HashMap<Any, ProviderDef>()            // what the application (`get`) finds when no module has it
    private val visibleMemo = java.util.IdentityHashMap<Node, Map<Any, ProviderDef>>()
    private val exportedMemo = java.util.IdentityHashMap<Node, Map<Any, ProviderDef>>()
    // Re-exports can form a cycle (modules that import each other through forwardRef). A module whose map is still being built further up the
    // stack adds nothing when it is reached again, and no map built while such a cut happened is kept: it may lack what the cut branch held.
    private val exporting = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Node, Boolean>())
    private var exportCuts = 0
    private val instances = HashMap<ProviderDef, Any>()           // singletons, one per provider definition
    private val creationOrder = ArrayList<Any>()
    private val stopping = ArrayList<() -> Unit>()                // see onStopping
    private val closing = Any()                                    // serializes close(); not the monitor that requests resolve under
    private val creating = ArrayList<ProviderDef>()
    private val requestScoped = HashSet<ProviderDef>()
    private val definitions = java.util.IdentityHashMap<ModuleDescriptor, DynamicModule>()
    private val replacedStatic = HashSet<ProviderDef>()             // static providers and controllers superseded by their dynamic copies (see staticNode)
    private val dynamicControllers = LinkedHashSet<ProviderDef>()   // controllers of dynamic modules, and of the static modules they merge with
    private val containerDef = ProviderDef(type = Container::class, factory = { this })
    private val lazyLoaderDef = ProviderDef(type = LazyModuleLoader::class, factory = { LazyModuleLoader(this) })
    private val rootNode: Node

    init {
        rootNode = staticNode(root)
        rootNode.imports += dynamic.map { dynamicNode(it) }
        val seen = LinkedHashSet<ModuleDescriptor>()
        fun visit(m: ModuleDescriptor) { if (seen.add(m)) { m.imports.forEach(::visit); m.forwardImports.forEach(::visit) } }
        visit(root)
        modules = seen.toList()
        // NestJS `exports` of a dynamic module: each exported type must be provided by it, or by a module it imports (re-export).
        // Static @Module exports are checked at build time by the processor; a dynamic module is only known here, so it is checked here.
        // It is checked against the built graph: a provider the module's own @Module declares, and a module only a dynamic import reaches,
        // both count as provided.
        for (dm in dynamic) {
            val node = dynamicNodes[dm] ?: continue
            val reach = LinkedHashSet<Node>()
            fun walk(n: Node) { if (reach.add(n)) n.imports.forEach(::walk) }
            walk(node)
            val reachable = reach.flatMap { it.providers }.flatMap { it.keys }.toSet()
            val reachedModules = reach.map { it.module }.toSet()
            for (e in dm.exports) {
                if (e in reachable || e in reachedModules || modules.any { it.type == e }) continue
                throw KestException("${dm.module.simpleName} exports ${e.simpleName}, but does not provide it and does not import a module that does.")
            }
            for (t in dm.exportTokens) {
                if (t in reachable) continue
                throw KestException("${dm.module.simpleName} exports $t, but does not provide it and does not import a module that does.")
            }
        }
        refresh()
    }

    private fun register(node: Node) {
        allNodes += node
        for (def in node.providers) if (owner.put(def, node) == null) allDefs += def
    }

    private fun staticNode(m: ModuleDescriptor): Node {
        staticNodes[m]?.let { return it }
        // A ConfigurableModule whose definition is the dynamic module of its own class: that dynamic node carries copies of the class's
        // providers and controllers, so the static ones are not registered as well (the router would see every route twice).
        val definition = definitionOf(m)
        val merged = definition != null && definition.module == m.type
        if (merged) replacedStatic += m.providers + m.controllers
        val node = Node(m.type, if (merged) emptyList() else m.providers + m.controllers, m.exports, m.global, dynamic = false)
        staticNodes[m] = node
        for (imported in m.imports + m.forwardImports) importStatic(node, imported)
        // a configured module listed in imports (a ConfigurableModule object) contributes its definition to the module that lists it
        definition?.let { node.imports += dynamicNode(it) }
        register(node)
        return node
    }

    /**
     * Adds [imported] to the imports of [into]. A ConfigurableModule object is replaced, for its importer, by the module its definition
     * builds, so `exports = [DatabaseModule::class]` finds it (NestJS `imports: [DatabaseModule.register()], exports: [DatabaseModule]`).
     */
    private fun importStatic(into: Node, imported: ModuleDescriptor) {
        into.imports += staticNode(imported)
        definitionOf(imported)?.let { into.imports += dynamicNode(it) }
    }

    /** The definition of a ConfigurableModule object, built once: the same object imported twice is one module. */
    private fun definitionOf(m: ModuleDescriptor): DynamicModule? =
        (instanceOf(m.type) as? ConfigurableModule)?.let { definitions.getOrPut(m) { it.definition() } }

    /**
     * A dynamic module is one node, as NestJS builds it: its own metadata (`forRoot`) is merged with the `@Module` metadata of the same class.
     * The static providers, exports and imports come along, and a dynamic provider with the same key replaces the static one.
     */
    private fun dynamicNode(d: DynamicModule): Node {
        dynamicNodes[d]?.let { return it }
        if (d.inactive) {
            // a disabled module contributes nothing: no static metadata, no providers, no controllers
            val empty = Node(d.module, emptyList(), emptyList(), d.global, dynamic = true, emptyList())
            dynamicNodes[d] = empty
            register(empty)
            return empty
        }
        val static = staticOf(d.module)
        val dynamicKeys = d.providers.flatMap { it.keys }.toSet()
        // each registration gets its own copies of the static providers and controllers (see ProviderDef.fresh), so two
        // registrations of one module do not share an instance built with the other's configuration
        val copies = java.util.IdentityHashMap<ProviderDef, ProviderDef>()
        val staticProviders = static?.let { s ->
            (s.providers + s.controllers).filter { def -> def.keys.none { it in dynamicKeys } }.map { def -> def.fresh().also { copies[def] = it } }
        }.orEmpty()
        val exports = (static?.exports.orEmpty() + d.exports).distinct()
        val node = Node(d.module, d.providers + staticProviders, exports, d.global, dynamic = true, d.exportTokens)
        dynamicNodes[d] = node
        dynamicByModule.putIfAbsent(d.module, node)
        if (static != null) {
            static.controllers.forEach { c -> copies[c]?.let { dynamicControllers += it } }
            for (imported in static.imports + static.forwardImports) collectControllers(imported)
        }
        for (imported in d.imports) node.imports += dynamicNode(imported)
        static?.let { s -> for (imported in s.imports + s.forwardImports) importStatic(node, imported) }
        // a forward import is deduplicated by module class: `forRoot()` may build a new object each time, and two modules that import
        // each other must find the node already being built, not build one another forever
        for (ref in d.forwardImports) { val m = ref.get(); node.imports += dynamicByModule[m.module] ?: dynamicNode(m) }
        register(node)
        return node
    }

    /** The generated `@Module` descriptor of [module], or null when the class is not a static module. */
    private fun staticOf(module: KClass<*>): ModuleDescriptor? = try { Kest.descriptorOf(module) } catch (_: KestException) { null }

    /** Controllers of a module that is reached only through a dynamic module, which the root's descriptor graph does not list. */
    private fun collectControllers(m: ModuleDescriptor, seen: MutableSet<ModuleDescriptor> = java.util.Collections.newSetFromMap(java.util.IdentityHashMap())) {
        if (!seen.add(m)) return
        dynamicControllers += m.controllers
        for (imported in m.imports + m.forwardImports) collectControllers(imported, seen)
    }

    /** What [node] shows the modules that import it: its exports, and every provider when it is a global dynamic module. */
    private fun exported(node: Node): Map<Any, ProviderDef> {
        exportedMemo[node]?.let { return it }
        if (!exporting.add(node)) { exportCuts++; return emptyMap() }
        val cutsBefore = exportCuts
        try {
            val out = buildExports(node)
            if (exportCuts == cutsBefore) exportedMemo[node] = out
            return out
        } finally { exporting.remove(node) }
    }

    private fun buildExports(node: Node): Map<Any, ProviderDef> {
        val out = LinkedHashMap<Any, ProviderDef>()
        // framework convention: a global module with no exports (and every global dynamic module) makes all its providers global
        if (node.global && (node.dynamic || node.exports.isEmpty())) for (def in node.providers) for (key in def.keys) out.putIfAbsent(key, def)
        for (type in node.exports) {
            val own = node.providers.firstOrNull { type in it.keys }
            if (own != null) { out.putIfAbsent(type, own); continue }
            // a module class re-exports what each import of that class shows: a configurable object's static node and its configured registration
            // both count (the static node alone has no exports when they are declared in its definition())
            val reexports = node.imports.filter { it.module == type }
            if (reexports.isNotEmpty()) { for (re in reexports) for ((k, d) in exported(re)) out.putIfAbsent(k, d); continue }
            // a provider class that an import exports (a non-global import is visible here only through its exports)
            for (imported in node.imports) exported(imported)[type]?.let { out.putIfAbsent(type, it) }
        }
        for (token in node.exportTokens) {
            val own = node.providers.firstOrNull { token in it.keys }
            if (own != null) out.putIfAbsent(token, own)
            else node.imports.forEach { imported -> exported(imported)[token]?.let { out.putIfAbsent(token, it) } }
        }
        return out
    }

    /** Every provider a module can inject: its own, what the modules it imports export, and the global ones. */
    private fun visible(node: Node): Map<Any, ProviderDef> = visibleMemo.getOrPut(node) {
        val out = LinkedHashMap<Any, ProviderDef>()
        for (def in node.providers) for (key in def.keys) {
            if (out.put(key, def) != null) throw DuplicateProviderException(key as? KClass<*> ?: Any::class)
        }
        for (imported in node.imports) for ((key, def) in exported(imported)) out.putIfAbsent(key, def)
        for ((key, def) in globalDefs) out.putIfAbsent(key, def)
        out
    }

    /** Recomputes what each module can see. Called at start-up and after [load] changes the graph. */
    private fun refresh() {
        visibleMemo.clear(); exportedMemo.clear(); globalDefs.clear(); anyDefs.clear()
        for (def in allDefs) for (key in def.keys) anyDefs.putIfAbsent(key, def)
        // NestJS: a global module's providers are visible to every module, and when two globals export the same key the first one found is used
        // (its lookups are not an error). Each `forRoot` call is still its own module, with its own instances.
        for (node in allNodes) if (node.global) for ((key, def) in exported(node)) globalDefs.putIfAbsent(key, def)
        globalDefs.putIfAbsent(Container::class, containerDef)
        globalDefs.putIfAbsent(LazyModuleLoader::class, lazyLoaderDef)
    }

    /**
     * The provider a lookup from [node] gets. From inside a static `@Module` it is that module's view only (NestJS strict scoping, which the
     * processor also checks at build time). A dynamic module (`X.forRoot { ... }`) is configuration built by the application, so when its own
     * view misses it sees the whole application, as the framework always did. Without a module (`app.get`) the root module's view comes
     * first, then any module, as NestJS `get` does.
     */
    internal fun findDef(node: Node?, key: Any): ProviderDef? {
        overrideDefs[key]?.let { return it }
        if (node == null) return visible(rootNode)[key] ?: anyDefs[key]
        return visible(node)[key] ?: if (node.dynamic) anyDefs[key] else null
    }

    val providerCount: Int get() = allDefs.size

    /** The definitions that are built: every one except those whose keys are all replaced by an override. */
    private fun liveDefs(): List<ProviderDef> =
        allDefs.filter { def -> def.keys.any { it !in overrideDefs } } + overrideDefs.values.distinct()

    /**
     * Every provider (controllers included) with its attachments: packages that react to annotated methods on ANY provider
     * (@Cron, @OnEvent, @MessagePattern...) read `def.attachments` from here. A class provided by several modules appears once.
     */
    fun providers(): List<Pair<ProviderDef, Any>> =
        liveDefs().filter { it.scope == Scope.SINGLETON && it !in requestScoped }
            .distinctBy { it.token ?: it.type }
            .map { def -> def to instance(def) }

    /**
     * Every provider definition with its attachments, request-scoped ones included (they have no shared instance, see [RequestScope]).
     * Packages that route to handlers by annotation (CQRS) use this to build request-scoped handlers per request.
     */
    fun providerDefs(): List<ProviderDef> = liveDefs().distinctBy { it.token ?: it.type }

    /** Every controller instance with its definition, in module order. Transport packages read `def.attachments`. Request-scoped controllers are not here, see [controllerDefs]. */
    fun controllers(): List<Pair<ProviderDef, Any>> =
        controllerDefs().filter { !isRequestScoped(it) }.map { def -> def to instance(def) }

    /** Every controller definition, including request-scoped ones (which have no instance until a request arrives). */
    fun controllerDefs(): List<ProviderDef> = (modules.flatMap { it.controllers }.filter { it !in replacedStatic } + dynamicControllers).distinct()

    /** True for `Scope.REQUEST` providers and for singletons that depend on one (they cannot be shared between requests). */
    fun isRequestScoped(def: ProviderDef): Boolean = def.scope == Scope.REQUEST || def in requestScoped

    /** A fresh scope for one request: request-scoped providers are built once per scope and shared inside it. */
    fun newRequestScope(): RequestScope = RequestScope(this)

    /** True when the application provides [type] request-scoped, so a guard, interceptor or filter of that class is built per request. */
    fun isRequestScopedType(type: KClass<*>): Boolean = synchronized(this) { findDef(null, type)?.let { isRequestScoped(it) } ?: false }

    /**
     * True when [type], as the module that provides [provider] sees it, is request-scoped. A module with its own definition of the class
     * (two feature modules may each provide a guard of one class) is judged by its own definition, not the application's.
     */
    fun isRequestScopedFor(provider: ProviderDef, type: KClass<*>): Boolean = synchronized(this) {
        val def = findDef(owner[provider], type) ?: findDef(null, type)
        def?.let { isRequestScoped(it) } ?: false
    }

    /** The class of the module that provides [provider] (the module a controller was declared in), or null when it is not known. */
    fun moduleClassOf(provider: ProviderDef): KClass<*>? = synchronized(this) { owner[provider]?.module }

    /**
     * The instance of one provider, built in its own module's scope. Transports use it for controllers and handlers, because the
     * same class may be provided by several modules and each module has its own instance.
     */
    fun instance(def: ProviderDef): Any = synchronized(this) { instanceOf(def) }

    /**
     * The resolver of the module that provides [provider]: a lookup sees that module's providers, as the provider's own constructor does.
     * Transports use it for guards, interceptors and filters declared on a controller, so each module's own configuration is used.
     */
    fun resolverOf(provider: ProviderDef): Resolver = synchronized(this) { scopedResolver(owner[provider]) }

    internal fun nodeOf(provider: ProviderDef): Node? = owner[provider]

    internal fun start(): Container {
        // Eagerly build every singleton (Nest does the same): wiring problems surface at boot, not first request.
        // A singleton that needs a request-scoped provider is request-scoped too (NestJS "scope bubbling"): it is skipped here.
        for (def in liveDefs()) if (def.scope == Scope.SINGLETON && def !in requestScoped) {
            try { instanceOf(def) } catch (e: RequestScopeRequired) { requestScoped += def }
        }
        val created = creationOrder.toList()
        created.forEach { (it as? OnInit)?.onInit(); (it as? OnModuleInit)?.onModuleInit() }
        created.forEach { (it as? OnApplicationBootstrap)?.onApplicationBootstrap() }
        return this
    }

    /** The resolver a provider is built with: its lookups go through the scope of the module that provides it. */
    private fun scopedResolver(node: Node?): Resolver = object : Resolver {
        override fun <T : Any> get(type: KClass<T>): T = getOrNull(type) ?: throw ProviderNotFoundException(type)
        @Suppress("UNCHECKED_CAST") override fun <T : Any> getOrNull(type: KClass<T>): T? = resolveIn(node, type) as T?
        @Suppress("UNCHECKED_CAST") override fun <T : Any> getOrNull(token: Token<T>): T? = resolveIn(node, token) as T?
    }

    private fun resolveIn(node: Node?, key: Any): Any? = synchronized(this) {
        val def = findDef(node, key) ?: return@synchronized null
        instanceOf(def)
    }

    @Suppress("UNCHECKED_CAST")
    override fun <T : Any> getOrNull(type: KClass<T>): T? = resolveIn(null, type) as T?

    @Suppress("UNCHECKED_CAST")
    override fun <T : Any> getOrNull(token: Token<T>): T? = resolveIn(null, token) as T?

    override fun <T : Any> get(type: KClass<T>): T = getOrNull(type) ?: throw ProviderNotFoundException(type)

    /**
     * NestJS `moduleRef.create(Type)`: builds an instance of a class that is NOT registered, taking its constructor arguments from this container
     * (the public constructor with the most parameters). It is not kept and gets no lifecycle calls. Uses reflection, unlike generated providers.
     */
    fun <T : Any> create(type: KClass<T>): T {
        val ctor = type.java.constructors.maxByOrNull { it.parameterCount } ?: throw KestException("${type.qualifiedName} has no public constructor")
        val args = ctor.parameterTypes.map { p ->
            @Suppress("UNCHECKED_CAST") (getOrNull(p.kotlin as KClass<Any>) ?: throw ProviderNotFoundException(p.kotlin))
        }
        @Suppress("UNCHECKED_CAST") return ctor.newInstance(*args.toTypedArray()) as T
    }
    fun <T : Any> create(type: Class<T>): T = create(type.kotlin)

    /** NestJS `moduleRef.resolve(Type)`: a provider asked for by type, for transient scope a NEW instance each call, otherwise the shared one. */
    @Synchronized fun <T : Any> resolve(type: KClass<T>): T {
        val def = findDef(null, type) ?: throw ProviderNotFoundException(type)
        @Suppress("UNCHECKED_CAST")
        return instanceOf(def) as T
    }

    /** Java: `container.get(UserService.class)`. */
    fun <T : Any> get(type: Class<T>): T = get(type.kotlin)

    private fun instanceOf(def: ProviderDef): Any {
        if (def.scope == Scope.REQUEST || def in requestScoped) throw RequestScopeRequired(def.type)
        if (def.scope == Scope.SINGLETON) instances[def]?.let { return it }
        if (creating.any { it === def }) {
            throw CircularDependencyException((creating + def).map { it.type.simpleName ?: "?" })
        }
        creating += def
        try {
            val resolver = scopedResolver(owner[def])
            val created = Construction.with(resolver) { def.factory(resolver) }
            if (def.scope == Scope.SINGLETON) {
                instances[def] = created
                creationOrder += created
            }
            return created
        } catch (e: RequestScopeRequired) {
            requestScoped += def           // it depends on something request-scoped: bubble up
            throw e
        } finally {
            creating.removeAt(creating.lastIndex)
        }
    }

    /** Builds a request-scoped provider for one request: its dependencies come from [scope], which holds the request-scoped ones. */
    internal fun buildInScope(def: ProviderDef, scope: RequestScope): Any = synchronized(this) {
        val resolver = scope.resolverFor(owner[def])
        Construction.with(resolver) { def.factory(resolver) }
    }

    /**
     * NestJS `LazyModuleLoader.load(() => import('./users.module'))`: registers a module (and what it imports) after start-up, builds its singletons and runs their lifecycle hooks.
     * Loading the same module twice does nothing. A module that is already part of the application is not loaded again.
     * Providers and handlers that are read from the container when a server STARTS (controllers' routes, `@OnEvent`, `@Cron`, `@MessagePattern`) are not picked up by a module loaded later; use it for services.
     */
    @Synchronized
    fun load(vararg roots: ModuleDescriptor): List<ModuleDescriptor> {
        val known = modules.toHashSet(); val fresh = LinkedHashSet<ModuleDescriptor>()
        fun visit(m: ModuleDescriptor) { if (m !in known && fresh.add(m)) { m.imports.forEach(::visit); m.forwardImports.forEach(::visit) } }
        roots.forEach(::visit)
        if (fresh.isEmpty()) return emptyList()
        val before = allDefs.size
        roots.forEach { staticNode(it) }
        val newDefs = allDefs.subList(before, allDefs.size).toList()
        modules = modules + fresh
        refresh()
        val createdBefore = creationOrder.size
        for (def in newDefs) if (def.scope == Scope.SINGLETON && def !in requestScoped) {
            try { instanceOf(def) } catch (e: RequestScopeRequired) { requestScoped += def }
        }
        val created = creationOrder.drop(createdBefore)
        created.forEach { (it as? OnInit)?.onInit(); (it as? OnModuleInit)?.onModuleInit() }
        created.forEach { (it as? OnApplicationBootstrap)?.onApplicationBootstrap() }
        return fresh.toList()
    }

    /** Like [load] for a module class: `container.load(UsersModule::class)` finds the generated `UsersModule_Kest`. */
    fun load(vararg modules: KClass<*>): List<ModuleDescriptor> = load(*modules.map { Kest.descriptorOf(it) }.toTypedArray())

    /** Registers dynamic modules after start-up, such as `SearchModule.forRoot { ... }`, and builds their singletons. */
    @Synchronized
    fun load(vararg dynamic: DynamicModule): Container {
        val before = allDefs.size
        dynamic.forEach { dynamicNode(it) }
        val newDefs = allDefs.subList(before, allDefs.size).toList()
        refresh()
        val createdBefore = creationOrder.size
        newDefs.filter { it.scope == Scope.SINGLETON }.forEach { instanceOf(it) }
        val created = creationOrder.drop(createdBefore)
        created.forEach { (it as? OnInit)?.onInit(); (it as? OnModuleInit)?.onModuleInit() }
        created.forEach { (it as? OnApplicationBootstrap)?.onApplicationBootstrap() }
        return this
    }

    override fun close() = close(null)

    /**
     * Runs [stop] when the application shuts down: after [BeforeApplicationShutdown] and before [OnApplicationShutdown], so the providers
     * it uses are still running. `Container.http` registers its server this way, so the server stops taking requests first and in-flight ones finish.
     */
    @Synchronized
    fun onStopping(stop: () -> Unit) { stopping += stop }

    /**
     * [signal] is passed to the shutdown hooks (e.g. "SIGTERM"), as in NestJS. A hook that throws is logged and the rest still run.
     *
     * The order is OnModuleDestroy, BeforeApplicationShutdown, the [onStopping] hooks, OnApplicationShutdown, OnShutdown. The stopping hooks
     * run WITHOUT the container monitor: the HTTP server waits there for requests in flight, and those requests resolve providers, which takes
     * the same monitor. Holding it would deadlock the two until the process is halted. Providers that a request creates while the server drains
     * get the application-shutdown hooks too, since the last phase reads the creation order again.
     */
    fun close(signal: String?) {
        synchronized(closing) {                       // one close at a time, but requests never wait on this
            synchronized(this) {
                val all = creationOrder.asReversed().toList()
                all.forEach { c -> (c as? OnModuleDestroy)?.let { guarded(c, "onModuleDestroy") { it.onModuleDestroy() } } }
                all.forEach { c -> (c as? BeforeApplicationShutdown)?.let { guarded(c, "beforeApplicationShutdown") { it.beforeApplicationShutdown(signal) } } }
            }
            val hooks = synchronized(this) { stopping.asReversed().toList().also { stopping.clear() } }
            hooks.forEach { stop -> guarded(null, "onStopping") { stop() } }
            synchronized(this) {
                creationOrder.asReversed().toList().forEach { c ->
                    (c as? OnApplicationShutdown)?.let { guarded(c, "onApplicationShutdown") { it.onApplicationShutdown(signal) } }
                    (c as? OnShutdown)?.let { guarded(c, "onShutdown") { it.onShutdown() } }
                }
                creationOrder.clear()
                instances.clear()
            }
        }
    }

    private fun guarded(owner: Any?, hook: String, action: () -> Unit) {
        try { action() } catch (e: Exception) {
            Logger("KestApplication").error("${owner?.javaClass?.simpleName ?: "Application"}.$hook failed: $e", e)
        }
    }
}

/**
 * Providers for one request. Request-scoped providers (and singletons that depend on them) are created here once and shared by
 * everything handled in the same request; everything else comes from the container. Seed per-request values with [provide]
 * (the HTTP layer adds the request and its context). Closing the scope closes instances that implement [AutoCloseable].
 */
class RequestScope internal constructor(private val container: Container) : Resolver, AutoCloseable {
    private val instances = HashMap<ProviderDef, Any>()
    private val seeded = HashMap<Any, Any>()

    fun provide(type: KClass<*>, value: Any) { seeded[type] = value }

    /** The instance of [def] for this request: request-scoped providers are built once per scope, anything else comes from the container. */
    fun instance(def: ProviderDef): Any {
        if (!container.isRequestScoped(def)) return container.instance(def)
        synchronized(instances) {
            instances[def]?.let { return it }
            return container.buildInScope(def, this).also { instances[def] = it }
        }
    }

    /**
     * The resolver of the module that provides [provider], for this request: request-scoped providers it reaches are built in this scope.
     * Used for guards, interceptors and filters declared on a controller, so a request-scoped one is built per request from its own module.
     */
    fun resolverOf(provider: ProviderDef): Resolver = resolverFor(container.nodeOf(provider))

    /** The resolver for code that belongs to [node]: lookups see that module's providers and the request's own values. */
    internal fun resolverFor(node: Node?): Resolver = object : Resolver {
        override fun <T : Any> get(type: KClass<T>): T = getOrNull(type) ?: throw ProviderNotFoundException(type)
        @Suppress("UNCHECKED_CAST") override fun <T : Any> getOrNull(type: KClass<T>): T? = resolveIn(node, type) as T?
        @Suppress("UNCHECKED_CAST") override fun <T : Any> getOrNull(token: Token<T>): T? = resolveIn(node, token) as T?
    }

    private fun resolveIn(node: Node?, key: Any): Any? {
        seeded[key]?.let { return it }
        val def = container.findDef(node, key) ?: return null
        return instance(def)
    }

    @Suppress("UNCHECKED_CAST")
    override fun <T : Any> getOrNull(type: KClass<T>): T? = resolverFor(null).getOrNull(type)
    @Suppress("UNCHECKED_CAST")
    override fun <T : Any> getOrNull(token: Token<T>): T? = resolverFor(null).getOrNull(token)
    override fun <T : Any> get(type: KClass<T>): T = getOrNull(type) ?: throw ProviderNotFoundException(type)

    override fun close() { synchronized(instances) { instances.values.forEach { (it as? AutoCloseable)?.let { c -> runCatching { c.close() } } }; instances.clear() } }
}

/** NestJS `LazyModuleLoader`: inject it and load modules when first needed, e.g. a rarely used reporting feature. `lazy.load(ReportsModule::class)`. */
@Provided
class LazyModuleLoader(private val container: Container) {
    fun load(vararg modules: KClass<*>) = container.load(*modules)
    fun load(vararg modules: DynamicModule) = container.load(*modules)
}
