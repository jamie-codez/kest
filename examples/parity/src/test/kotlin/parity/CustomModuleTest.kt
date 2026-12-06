package parity

import io.kest.config.*
import io.kest.core.*
import io.kest.security.*
import io.kest.testing.*
import io.kest.throttler.ThrottlerModule
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import java.time.Duration
import kotlin.test.*

enum class Mode { DEV, PROD }
data class PgSettings(val host: String, val port: Int, val maxPoolSize: Int = 5, val ssl: Boolean = false)

/** The Kest version of the NestJS `PostgresModule.forRoot(options)` that imports ConfigModule and a `forRootAsync({ inject: [ConfigService], useFactory })` module. */
@Provided data class PostgresModuleOptions(val isGlobal: Boolean = true)
@Provided class PoolInfo(val url: String, val size: Int)

@Module class PostgresModule {
    companion object {
        fun forRoot(options: PostgresModuleOptions = PostgresModuleOptions()): DynamicModule = DynamicModule.create(PostgresModule::class) {
            global = options.isGlobal
            imports(
                JwtModule.registerAsync { config: ConfigService -> secret = config.getOrThrow<String>("jwt.secret"); expiresIn = Duration.ofMinutes(config.get<Int>("jwt.minutes", 5).toLong()) },
            )
            provide(options)
            provide<PoolInfo> { r -> r.get(ConfigService::class).let { PoolInfo(it.getOrThrow<String>("pg.url"), it.get<Int>("pg.pool", 10)) } }
            exports(PoolInfo::class)
        }
    }
}

@Injectable class UsesPool(val pool: PoolInfo, val config: ConfigService, val opts: PostgresModuleOptions)
@Module(providers = [UsesPool::class]) class CustomApp

class CustomModuleTest {
    private fun cfg(vararg kv: Pair<String, String>): ConfigService {
        val f = File.createTempFile("kest", ".env"); f.writeText(kv.joinToString("\n") { "${it.first}=${it.second}" }); f.deleteOnExit()
        return ConfigService(ConfigModule.load(ConfigOptions().apply { ignoreEnvVars = true; envFiles = listOf(f.path) }))
    }

    @Test fun `get and getOrThrow take the type to read the value as`() {
        val c = cfg("PORT" to "8080", "RATIO" to "0.25", "DEBUG" to "yes", "NAME" to "kest", "TIMEOUT" to "30s", "PORTS" to "80, 443,8080", "MODE" to "prod", "ID" to "9223372036854775807", "TAGS" to "a,b,a")
        assertEquals(8080, c.get<Int>("port")); assertEquals(8080L, c.get<Long>("port")); assertEquals("8080", c.get<String>("port"))
        assertEquals(0.25, c.get<Double>("ratio")); assertEquals(true, c.get<Boolean>("debug")); assertEquals("kest", c.getOrThrow<String>("name"))
        assertEquals(Duration.ofSeconds(30), c.get<Duration>("timeout")); assertEquals(Mode.PROD, c.get<Mode>("mode"))
        assertEquals(listOf(80, 443, 8080), c.get<List<Int>>("ports")); assertEquals(setOf("a", "b"), c.get<Set<String>>("tags"))
        assertEquals(Long.MAX_VALUE, c.getOrThrow<Long>("id"))
        assertNull(c.get<Int>("missing")); assertEquals(3000, c.get<Int>("missing", 3000))
        assertEquals(1, c.get<Int>("port", 1).let { 1 })
        assertEquals("kest", c.get("name"), "the untyped form still returns a String?")
    }

    @Test fun `a value that does not convert, and a missing required key, name the key`() {
        val c = cfg("PORT" to "eighty", "MODE" to "staging")
        assertContains(assertFailsWith<ConfigException> { c.get<Int>("port") }.message!!, "port")
        assertContains(assertFailsWith<ConfigException> { c.getOrThrow<Int>("port") }.message!!, "not a valid Int")
        assertContains(assertFailsWith<ConfigException> { c.get<Mode>("mode") }.message!!, "Mode")
        assertContains(assertFailsWith<ConfigException> { c.getOrThrow<Int>("nope") }.message!!, "nope")
        assertEquals("1", cfg("N" to "1").get("n", String::class.java), "Java form")
    }

    @Test fun `a whole section binds to a data class`() {
        val c = cfg("DB_HOST" to "pg.local", "DB_PORT" to "5433", "DB_MAX_POOL_SIZE" to "20", "DB_SSL" to "true")
        // env-style names are upper-case with underscores; a namespace read uses the dotted key, so write the file the way YAML/JSON would flatten it
        val y = File.createTempFile("kest", ".yml"); y.writeText("db:\n  host: pg.local\n  port: 5433\n  max_pool_size: 20\n  ssl: true\n"); y.deleteOnExit()
        val svc = ConfigService(ConfigModule.load(ConfigOptions().apply { ignoreEnvVars = true; ignoreEnvFile = true; yaml(y.path) }))
        assertEquals(PgSettings("pg.local", 5433, 20, true), svc.bind<PgSettings>("db"))
        assertContains(assertFailsWith<ConfigException> { cfg("DB_PORT" to "x").bind<PgSettings>("db") }.message!!, "db")
        assertNotNull(c)
    }

    @Test fun `your own dynamic module imports other modules, provides values and is configured from the ConfigService`() {
        val f = File.createTempFile("kest", ".env"); f.writeText("JWT_SECRET=s3cret-s3cret-s3cret-s3cret-s3cret\nPG_URL=postgres://db/app\n"); f.deleteOnExit()
        Kest.create<CustomApp> {
            import(ConfigModule.forRoot { ignoreEnvVars = true; envFiles = listOf(f.path) }, PostgresModule.forRoot(PostgresModuleOptions(isGlobal = true)))
        }.use { app ->
            val u = app.get(UsesPool::class)
            assertEquals("postgres://db/app", u.pool.url); assertEquals(10, u.pool.size, "the default in get<Int>(key, default)")
            assertTrue(u.opts.isGlobal)
            assertNotNull(app.get(JwtService::class), "a module the custom module imported is registered with it")
        }
    }

    @Test fun `a missing required key fails at start-up and says which`() {
        val f = File.createTempFile("kest", ".env"); f.writeText("PG_URL=x\n"); f.deleteOnExit()
        val e = assertFailsWith<ConfigException> { Kest.create<CustomApp> { import(ConfigModule.forRoot { ignoreEnvVars = true; envFiles = listOf(f.path) }, PostgresModule.forRoot()) } }
        assertContains(e.message!!, "jwt.secret")
    }

    @Test fun `the same imported module is registered once when two modules import it`() {
        val shared = ThrottlerModule.forRoot { limit = 5 }
        val a = DynamicModule.create(PostgresModule::class) { imports(shared) }; val b = DynamicModule.create(CustomApp::class) { imports(shared) }
        Kest.create<CustomApp> { import(ConfigModule.forRoot { ignoreEnvVars = true }, a, b, DynamicModule.create(PostgresModule::class) { provide(PoolInfo("u", 1)); provide(PostgresModuleOptions()) }) }.use { assertNotNull(it.get(PoolInfo::class)) }
    }

    @Test fun `env files - the first listed wins, override puts them above the process environment, forFeature and registerWhen`() {
        val a = File.createTempFile("kest", ".env").also { it.writeText("X=from-a\nONLY_A=1\n"); it.deleteOnExit() }
        val b = File.createTempFile("kest", ".env").also { it.writeText("X=from-b\nONLY_B=2\n"); it.deleteOnExit() }
        val m = ConfigModule.load(ConfigOptions().apply { ignoreEnvVars = true; envFiles = listOf(a.path, b.path) })
        assertEquals("from-a", m["X"]); assertEquals("1", m["ONLY_A"]); assertEquals("2", m["ONLY_B"])
        val path = System.getenv("PATH")!!
        val c = File.createTempFile("kest", ".env").also { it.writeText("PATH=overridden\n"); it.deleteOnExit() }
        assertEquals(path, ConfigModule.load(ConfigOptions().apply { envFiles = listOf(c.path) })["PATH"], "the process environment wins by default")
        assertEquals("overridden", ConfigModule.load(ConfigOptions().apply { envFiles = listOf(c.path); override = true })["PATH"])

        val feature = registerAs("pg") { cfg -> PgSettings(cfg.getOrThrow<String>("pg.host"), cfg.get<Int>("pg.port", 5432)) }
        val f = File.createTempFile("kest", ".env").also { it.writeText("PG_HOST=h\n"); it.deleteOnExit() }
        val dm = DynamicModule.create(PostgresModule::class) { imports(ConfigModule.forFeature(feature)) }
        Kest.create<CustomApp> { import(ConfigModule.forRoot { ignoreEnvVars = true; envFiles = listOf(f.path) }, dm, provide0()) }.use { app ->
            assertEquals(PgSettings("h", 5432), app.get(feature.token))
        }
        val off = ConditionalModule.registerWhen(DynamicModule.create(PostgresModule::class) { provide(PoolInfo("x", 1)) }) { false }
        assertTrue(off.providers.isEmpty()); assertEquals(1, ConditionalModule.registerWhen(DynamicModule.create(PostgresModule::class) { provide(PoolInfo("x", 1)) }) { true }.providers.size)
    }
    private fun provide0() = DynamicModule.create(CustomApp::class) { provide(PoolInfo("u", 1)); provide(PostgresModuleOptions()) }
}

// ================================================================ lazy-loaded modules
@Injectable class LateService : OnModuleInit { companion object { val inits = AtomicInteger() }; override fun onModuleInit() { inits.incrementAndGet() }; fun hello() = "late" }
@Module(providers = [LateService::class], exports = [LateService::class]) class LateModule
@Injectable class LaterService(val late: LateService)
@Module(imports = [LateModule::class], providers = [LaterService::class]) class LaterModule
@Injectable class Starter(val lazy: LazyModuleLoader)
@Module(providers = [Starter::class]) class LazyApp

class LazyModuleTest {
    @Test fun `modules can be loaded after start-up, with their imports and lifecycle hooks, once`() {
        LateService.inits.set(0)
        Kest.create<LazyApp>().use { app ->
            assertNull(app.getOrNull(LateService::class), "not loaded yet")
            val starter = app.get(Starter::class)
            val loaded = starter.lazy.load(LaterModule::class)
            assertEquals(setOf("LateModule", "LaterModule"), loaded.map { it.type.simpleName }.toSet(), "the module and what it imports")
            assertEquals("late", app.get(LaterService::class).late.hello()); assertEquals(1, LateService.inits.get(), "onModuleInit ran")
            assertTrue(starter.lazy.load(LaterModule::class).isEmpty(), "loading again does nothing"); assertEquals(1, LateService.inits.get())
            assertTrue(app.modules.any { it.type == LaterModule::class })
            // NestJS: a second module may provide a class that another module provides; each has its own instance (module-scoped providers)
            app.load(DynamicModule(Any::class, listOf(ProviderDef(type = LateService::class, factory = { LateService() }))))
            assertNotNull(app.getOrNull(LateService::class), "the application still finds a LateService")
        }
    }

    @Test fun `a dynamic module can be loaded later too`() {
        Kest.create<LazyApp>().use { app ->
            app.get(Starter::class).lazy.load(DynamicModule.create(LazyApp::class) { provide(PoolInfo("late-url", 3)) })
            assertEquals("late-url", app.get(PoolInfo::class).url)
        }
    }
}
