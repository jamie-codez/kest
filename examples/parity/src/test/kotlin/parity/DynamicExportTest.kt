package parity

import io.kest.core.*
import kotlin.test.*

// A dynamic module exports a provider that comes from its own @Module metadata, not from its forRoot providers.
@Injectable class DeSvc { fun id() = "svc" }

@Module(providers = [DeSvc::class]) class DeFeature { companion object {
    fun forRoot(): DynamicModule = DynamicModule.create(DeFeature::class) { exports(DeSvc::class) }
} }

// A dynamic module re-exports a module that only a dynamic import reaches (its class is not in the static module graph).
class DeInner

@Module class DeInnerModule { companion object {
    fun forRoot(): DynamicModule = DynamicModule.create(DeInnerModule::class) {
        global = false
        provide(DeInner::class) { DeInner() }
        exports(DeInner::class)
    }
} }

@Module class DeOuter { companion object {
    fun forRoot(): DynamicModule = DynamicModule.create(DeOuter::class) {
        imports(DeInnerModule.forRoot())
        exports(DeInnerModule::class)
    }
} }

@Module class DeRoot

class DynamicExportTest {
    @Test fun `a dynamic module exports a provider its own static module declares`() {
        Kest.create<DeRoot> { import(DeFeature.forRoot()) }.use { c ->
            assertEquals("svc", c.get(DeSvc::class).id())
        }
    }

    @Test fun `a dynamic module re-exports a module that only its dynamic import reaches`() {
        Kest.create<DeRoot> { import(DeOuter.forRoot()) }.use { c ->
            assertNotNull(c.get(DeInner::class))
        }
    }

    @Test fun `a dynamic module re-exports a configurable module whose exports are in its definition`() {
        // the consumer resolves DeStore through its own imports. Note: the application-level lookup can still find DeStore in any module,
        // so this test does not tell a missing re-export apart from that fallback.
        val consumer = DynamicModule.create(DeConsumerModule::class) {
            provide(DeConsumer::class) { r -> DeConsumer(r.get(DeStore::class)) }
            imports(DeWrapper.forRoot())
        }
        Kest.create<DeRoot> { import(consumer) }.use { c ->
            assertEquals("store", c.get(DeConsumer::class).id())
        }
    }
}

// A configurable object whose exports are declared in definition(), re-exported by a dynamic wrapper.
class DeStore { fun id() = "store" }

@Module object DeStoreFeature : ConfigurableModule {
    override fun definition() = DynamicModule.create(DeStoreFeature::class) {
        global = false
        provide(DeStore::class) { DeStore() }
        exports(DeStore::class)
    }
}

@Module(imports = [DeStoreFeature::class]) class DeWrapper { companion object {
    fun forRoot(): DynamicModule = DynamicModule.create(DeWrapper::class) { exports(DeStoreFeature::class) }
} }

class DeConsumer(val store: DeStore) { fun id() = store.id() }

@Module class DeConsumerModule
