package io.kest.core

import kotlin.properties.ReadOnlyProperty
import kotlin.reflect.KClass
import kotlin.reflect.KProperty
import kotlin.coroutines.startCoroutine

/**
 * Property-injection: `private val tokens: TokenService by inject()`.
 *
 * The delegate captures the container that is constructing the owner object, so several
 * containers (e.g. in tests) can coexist. The processor still validates this dependency at
 * compile time, because it sees the delegated property's declared type.
 */
class InjectDelegate<T : Any>(private val type: KClass<T>) : ReadOnlyProperty<Any?, T> {
    private val resolver: Resolver? = Construction.get()
    private var value: T? = null

    override fun getValue(thisRef: Any?, property: KProperty<*>): T {
        value?.let { return it }
        val r = resolver ?: throw KestException(
            "inject<${type.simpleName}>() was used on an object that was not created by the Kest container"
        )
        return r.get(type).also { value = it }
    }
}

inline fun <reified T : Any> inject(): InjectDelegate<T> = InjectDelegate(T::class)

/** Startup-time configuration: replacements, custom providers and dynamic modules. */
class Overrides {
    @PublishedApi internal val defs = LinkedHashMap<Any, ProviderDef>()
    @PublishedApi internal val dynamic = ArrayList<DynamicModule>()

    /** Replaces a provider (or supplies one): NestJS `useValue`. `override<UserRepository>(InMemoryUserRepository())`. */
    inline fun <reified T : Any> override(instance: T) {
        defs[T::class] = ProviderDef(type = T::class, factory = { instance })
    }

    /** Replaces the provider of [type] with [replacement], which need not be of that type (a fake guard for a real guard class). Used by the testing helpers. */
    fun overrideWith(type: KClass<*>, replacement: Any) { defs[type] = ProviderDef(type = type, factory = { replacement }) }

    /** Replaces or supplies the provider registered under a [Token]. */
    fun <T : Any> override(token: Token<T>, instance: T) { defs[token] = ProviderDef(type = Any::class, token = token, factory = { instance }) }

    /** Adds a provider under a [Token], built by a function: `provide(Token<String>("db.url")) { r -> r.get(Config::class).dbUrl }`. */
    fun <T : Any> provide(token: Token<T>, factory: (Resolver) -> T) {
        dynamic += DynamicModule(Any::class, listOf(ProviderDef(type = Any::class, token = token, factory = factory)))
    }

    /** Java-friendly form of [override]. */
    fun <T : Any> override(type: Class<T>, instance: T) {
        defs[type.kotlin] = ProviderDef(type = type.kotlin, factory = { instance })
    }

    /** Adds a provider built by a function, NestJS `useFactory`: `provide<Mailer> { r -> Mailer(r.get(Config::class).smtpHost) }`. */
    inline fun <reified T : Any> provide(noinline factory: (Resolver) -> T) {
        dynamic += DynamicModule(T::class, listOf(ProviderDef(type = T::class, factory = factory)))
    }

    /** Java-friendly form of [provide]. */
    fun <T : Any> provide(type: Class<T>, factory: java.util.function.Function<Resolver, T>) {
        dynamic += DynamicModule(type.kotlin, listOf(ProviderDef(type = type.kotlin, factory = { r -> factory.apply(r) })))
    }

    /**
     * NestJS async provider (`useFactory: async () => ...`): the factory returns a future (or [provideSuspend] a suspend block).
     * The container waits for it while the application starts, so dependants always receive the finished value and a failure
     * stops startup with the original cause. Waits at most [timeout].
     * `provideAsync<Database> { r -> Database.connectAsync(r.get(Config::class).url) }`
     */
    inline fun <reified T : Any> provideAsync(timeout: java.time.Duration = java.time.Duration.ofSeconds(60), noinline factory: (Resolver) -> java.util.concurrent.CompletionStage<T>) {
        dynamic += DynamicModule(T::class, listOf(ProviderDef(type = T::class, factory = { r -> awaitProvider(T::class.qualifiedName, timeout, factory(r)) })))
    }

    /** Async provider registered under a [Token]. */
    fun <T : Any> provideAsync(token: Token<T>, timeout: java.time.Duration = java.time.Duration.ofSeconds(60), factory: (Resolver) -> java.util.concurrent.CompletionStage<T>) {
        dynamic += DynamicModule(Any::class, listOf(ProviderDef(type = Any::class, token = token, factory = { r -> awaitProvider(token.name, timeout, factory(r)) })))
    }

    /** Kotlin form: `provideSuspend<Database> { r -> connect(r.get(Config::class).url) }`. */
    inline fun <reified T : Any> provideSuspend(timeout: java.time.Duration = java.time.Duration.ofSeconds(60), noinline factory: suspend (Resolver) -> T) {
        provideAsync<T>(timeout) { r -> java.util.concurrent.CompletableFuture<T>().also { f -> kotlin.runCatching { factory.startFuture(r, f) } } }
    }

    /** Java: `o.provideAsync(Database.class, r -> Database.connectAsync(...))`. */
    fun <T : Any> provideAsync(type: Class<T>, factory: java.util.function.Function<Resolver, java.util.concurrent.CompletionStage<T>>) {
        dynamic += DynamicModule(type.kotlin, listOf(ProviderDef(type = type.kotlin, factory = { r -> awaitProvider(type.name, java.time.Duration.ofSeconds(60), factory.apply(r)) })))
    }

    /** NestJS `useExisting`: requests for [A] get the provider registered as [B]. */
    inline fun <reified A : Any, reified B : A> alias() {
        defs[A::class] = ProviderDef(type = A::class, factory = { r -> r.get(B::class) })
    }

    /** Registers dynamic modules such as `OrmModule.forRoot { ... }`. */
    @JvmName("importModules")
    fun import(vararg modules: DynamicModule) { dynamic += modules }
}

object Kest {
    /** Zero-reflection entry point: pass the generated descriptor directly. */
    fun create(root: ModuleDescriptor, configure: Overrides.() -> Unit = {}): Container {
        val o = Overrides().apply(configure)
        return Container(root, o.defs, o.dynamic).start()
    }

    /**
     * NestJS `NestFactory.create(metadata)` for a root module that is described by its metadata instead of a class: its providers, imports,
     * exports and `global` flag, as a [DynamicModule]. A `@Module` class with the same name contributes its own metadata too (see [DynamicModule]).
     */
    fun create(root: DynamicModule, configure: Overrides.() -> Unit = {}): Container {
        val o = Overrides().apply(configure)
        val placeholder = object : ModuleDescriptor(type = root.module) {}
        return Container(placeholder, o.defs, o.dynamic + root).start()
    }

    fun run(root: ModuleDescriptor, args: Array<String> = emptyArray(), configure: Overrides.() -> Unit = {}): Container =
        launch(root.type.simpleName, args) { create(root, configure) }

    /** Starts a root described by [DynamicModule] metadata, see [create]. */
    fun run(root: DynamicModule, args: Array<String> = emptyArray(), configure: Overrides.() -> Unit = {}): Container =
        launch(root.module.simpleName, args) { create(root, configure) }

    private fun launch(name: String?, args: Array<String>, build: () -> Container): Container {
        // `--processes=N` (or env KEST_PROCESSES): this process becomes the supervisor of N copies of itself, and exits when they have all stopped.
        val processes = Cluster.processesFrom(args)
        if (processes > 1 && !Cluster.isWorker) kotlin.system.exitProcess(Cluster.supervise(processes, args))
        ProcessSafety.install()
        Shutdown.installSignals()
        val started = System.nanoTime()
        // The listener is registered before the application is built, so a signal or a failure during start-up is still logged with its reason.
        val application = java.util.concurrent.atomic.AtomicReference<Container?>(null)
        Shutdown.listen { application.get() }
        Logger("KestFactory").log("Starting Kest application...")
        val container = build()
        application.set(container)
        // like NestJS' InstanceLoader lines: one per module, in the order they were built
        container.modules.asReversed().forEach { Logger("InstanceLoader").log("${it.type.simpleName} dependencies initialized") }
        val ms = (System.nanoTime() - started) / 1_000_000
        Logger("KestApplication").log("${name ?: "Application"} started: ${container.modules.size} modules, ${container.providerCount} providers, in $ms ms")
        return container
    }

    /**
     * Convenience: `Kest.run<AppModule>()`. Does ONE class lookup by name to find the generated
     * `<Module>_Kest` object; there is no classpath scanning. Use [run] with the descriptor to avoid even that.
     */
    inline fun <reified T : Any> run(args: Array<String> = emptyArray(), noinline configure: Overrides.() -> Unit = {}): Container =
        run(descriptorOf(T::class), args, configure)

    inline fun <reified T : Any> create(noinline configure: Overrides.() -> Unit = {}): Container =
        create(descriptorOf(T::class), configure)

    /** Java and Clojure: start from a descriptor built by hand (`ModuleBuilder`). */
    @JvmStatic fun run(root: ModuleDescriptor): Container = run(root, emptyArray(), {})

    /** Java: `Kest.run(AppModule.class)`. */
    @JvmStatic fun run(module: Class<*>): Container = run(descriptorOf(module.kotlin))

    /** Java: `Kest.run(AppModule.class, o -> o.import(...))`. */
    @JvmStatic fun run(module: Class<*>, configure: java.util.function.Consumer<Overrides>): Container =
        run(descriptorOf(module.kotlin), emptyArray(), { configure.accept(this) })

    /** Java: `Kest.create(AppModule.class, o -> ...)` for tests. */
    @JvmStatic fun create(module: Class<*>, configure: java.util.function.Consumer<Overrides>): Container =
        create(descriptorOf(module.kotlin)) { configure.accept(this) }

    /**
     * The descriptor of [module]: the one the processor generated at build time (Kotlin and Java with KSP), or, for a module the processor never saw
     * (Scala, Groovy, or Java built without KSP), one built at start-up by a [DescriptorResolver] such as the `reflect` package.
     */
    fun descriptorOf(module: KClass<*>): ModuleDescriptor {
        val name = module.java.name + "_Kest"
        val cls = try { Class.forName(name) } catch (e: ClassNotFoundException) {
            synchronized(cache) {                                       // re-entrant: a module's imports are resolved while it is being resolved
                cache[module.java]?.let { return it }
                val built = java.util.ServiceLoader.load(DescriptorResolver::class.java).firstNotNullOfOrNull { it.resolve(module.java) }
                    ?: throw KestException("No generated descriptor $name. Is ${module.simpleName} annotated with @Module and is the kest-processor applied (ksp)? " +
                        "For Scala, Groovy and other languages add the `reflect` package, which reads the annotations at start-up instead.")
                cache[module.java] = built
                return built
            }
        }
        return cls.getField("INSTANCE").get(null) as ModuleDescriptor
    }
    private val cache = HashMap<Class<*>, ModuleDescriptor>()
}

/** Waits for an async provider; the original failure is rethrown so startup errors read like any other. */
@PublishedApi internal fun <T : Any> awaitProvider(name: String?, timeout: java.time.Duration, stage: java.util.concurrent.CompletionStage<T>): T =
    try { stage.toCompletableFuture().get(timeout.toMillis(), java.util.concurrent.TimeUnit.MILLISECONDS) }
    catch (e: java.util.concurrent.ExecutionException) { throw e.cause ?: e }
    catch (e: java.util.concurrent.TimeoutException) { throw KestException("Async provider $name did not finish within $timeout") }

@PublishedApi internal fun <T> (suspend (Resolver) -> T).startFuture(r: Resolver, into: java.util.concurrent.CompletableFuture<T>) {
    val block: suspend () -> T = { this(r) }
    block.startCoroutine(object : kotlin.coroutines.Continuation<T> {
        override val context = kotlin.coroutines.EmptyCoroutineContext
        override fun resumeWith(result: Result<T>) { result.fold({ into.complete(it) }, { into.completeExceptionally(it) }) }
    })
}
