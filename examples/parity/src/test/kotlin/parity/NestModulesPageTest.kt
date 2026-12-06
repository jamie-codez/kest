package parity

import io.kest.core.*
import kotlin.test.*

// The NestJS "Modules" page, one test per item: a dynamic module merges with the @Module of its class, forRoot twice gives two modules,
// ConfigurableModuleBuilder, a dynamic module re-exported by its class, a root described by metadata.

// ---- dynamic metadata merges with the static @Module of the same class (NestJS scanner: static + dynamic metadata) ----
@Injectable class NmClock { fun now() = "tick" }
class NmZone(val name: String)

@Module(providers = [NmClock::class], exports = [NmClock::class])
class NmTimeModule { companion object {
    fun forRoot(zone: String): DynamicModule = DynamicModule.create(NmTimeModule::class) {
        provide(NmZone::class) { NmZone(zone) }
        exports(NmZone::class)
    }
} }

// ---- forRoot twice creates two modules: each keeps its own instances and the first global export is the one looked up ----
class NmConn(val name: String) { companion object { val built = java.util.concurrent.atomic.AtomicInteger() } init { built.incrementAndGet() } }

@Module class NmDbModule { companion object {
    fun forRoot(name: String): DynamicModule = DynamicModule.create(NmDbModule::class) { provide(NmConn::class) { NmConn(name) } }
} }

// ---- a module class listed in exports re-exports the dynamic module it imports ----
@Module class NmSharedDbModule { companion object {
    fun forFeature(): DynamicModule = DynamicModule.create(NmDbModule::class) {
        global = false
        provide(NmConn::class) { NmConn("private") }
        exports(NmConn::class)
    }
} }

@Module object NmDbFeature : ConfigurableModule {
    override fun definition() = NmSharedDbModule.forFeature()
}

@Module(imports = [NmDbFeature::class], exports = [NmDbModule::class])
class NmReExportingModule

@Injectable class NmReader(val conn: NmConn) { fun read() = "read via ${conn.name}" }

@Module(imports = [NmReExportingModule::class], providers = [NmReader::class])
class NmConsumerModule

@Module(imports = [NmConsumerModule::class])
class NmReExportRoot

// ---- ConfigurableModuleBuilder: options token, register and registerAsync ----
data class NmMailOptions(val from: String)

@Module class NmMailModule { companion object {
    private val builder = ConfigurableModuleBuilder(NmMailModule::class, NmMailOptions::class)
    val OPTIONS = builder.optionsToken
    fun forRoot(options: NmMailOptions): DynamicModule = builder.register(options)
    fun forRootAsync(factory: suspend (Resolver) -> NmMailOptions): DynamicModule = builder.registerAsync(factory = factory)
} }

@Module class NmBuilderRoot

@Module class NmDynamicRoot

class NmMetaRoot
class NmMetaService { fun name() = "from metadata" }

class NestModulesPageTest {
    @Test fun `a dynamic module keeps the providers and exports of the @Module of its class`() {
        Kest.create<NmBuilderRoot> { import(NmTimeModule.forRoot("UTC")) }.use { c ->
            assertNotNull(c.getOrNull(NmClock::class), "NmClock is a static provider of NmTimeModule, merged into the forRoot module")
            assertEquals("UTC", c.get(NmZone::class).name, "the dynamic provider is there too")
            assertEquals("tick", c.get(NmClock::class).now())
        }
    }

    @Test fun `forRoot called twice gives two modules, and both are built`() {
        NmConn.built.set(0)
        Kest.create<NmBuilderRoot> { import(NmDbModule.forRoot("primary"), NmDbModule.forRoot("replica")) }.use { c ->
            assertEquals(2, NmConn.built.get(), "each forRoot is its own module with its own instance")
            assertEquals("primary", c.get(NmConn::class).name, "the first global export is the one an application lookup finds")
        }
    }

    @Test fun `a dynamic module re-exported by listing its module class in exports is visible to the importers`() {
        Kest.create<NmReExportRoot>().use { c ->
            assertEquals("read via private", c.get(NmReader::class).read(), "NmReader gets the NmConn that NmReExportingModule re-exports")
        }
    }

    @Test fun `ConfigurableModuleBuilder registers the options under its token`() {
        Kest.create<NmDynamicRoot> { import(NmMailModule.forRoot(NmMailOptions("a@example.com"))) }.use { c ->
            assertEquals(NmMailOptions("a@example.com"), c.get(NmMailModule.OPTIONS))
        }
    }

    @Test fun `ConfigurableModuleBuilder registerAsync builds the options from the container, suspending`() {
        Kest.create<NmDynamicRoot> {
            import(NmMailModule.forRootAsync { _ -> NmMailOptions("async@example.com") })
        }.use { c ->
            assertEquals("async@example.com", c.get(NmMailModule.OPTIONS).from)
        }
    }

    @Test fun `a module can be created from metadata with no class of its own`() {
        val root = DynamicModule.create(NmMetaRoot::class) { provide(NmMetaService::class) { NmMetaService() } }
        Kest.create(root).use { c ->
            assertEquals("from metadata", c.get(NmMetaService::class).name())
        }
    }
}
