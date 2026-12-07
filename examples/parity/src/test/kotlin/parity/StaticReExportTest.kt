package parity

import io.kest.core.*
import kotlin.test.*

// A dynamic registration of a wrapper re-exports a configured module's provider. A STATIC module that imports the wrapper's class must see it.
// The check asks that module's own resolver, not the application's, so a lookup that falls back to another module cannot hide a missing re-export.

class StRxStore { fun id() = "store" }

@Module object StRxStoreFeature : ConfigurableModule {
    override fun definition() = DynamicModule.create(StRxStoreFeature::class) {
        global = false
        provide(StRxStore::class) { StRxStore() }
        exports(StRxStore::class)
    }
}

@Module(imports = [StRxStoreFeature::class]) class StRxWrapper { companion object {
    fun forRoot(): DynamicModule = DynamicModule.create(StRxWrapper::class) { exports(StRxStoreFeature::class) }
} }

@Injectable class StRxSeeker

@Module(imports = [StRxWrapper::class], providers = [StRxSeeker::class]) class StRxStatic

@Module(imports = [StRxStatic::class]) class StRxRoot

class StaticReExportTest {
    @Test fun `a static module sees the provider its imported wrapper re-exports through a dynamic import`() {
        Kest.create<StRxRoot> { import(StRxWrapper.forRoot()) }.use { c ->
            val seeker = c.providers().map { it.first }.single { it.type == StRxSeeker::class }
            assertNotNull(c.resolverOf(seeker).getOrNull(StRxStore::class), "the static module's resolver finds StRxStore through StRxWrapper's re-export")
        }
    }
}
