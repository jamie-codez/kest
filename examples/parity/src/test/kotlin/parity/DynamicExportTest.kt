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
}
