package parity

import io.kest.core.*
import io.kest.http.*
import kotlin.test.*

// A provider class that a module exports, when the provider comes from a non-global import (a configurable module's registration).
class RxStore { fun id() = "store" }

@Module object RxStoreFeature : ConfigurableModule {
    // the registration is private to the module that imports it: visible only through what that module exports
    override fun definition() = DynamicModule.create(RxStoreFeature::class) {
        global = false
        provide(RxStore::class) { RxStore() }
        exports(RxStore::class)
    }
}

@Module(imports = [RxStoreFeature::class], exports = [RxStore::class])
class RxUploads

@Injectable class RxUploadUser(val store: RxStore) { fun who() = store.id() }

@Module(imports = [RxUploads::class], providers = [RxUploadUser::class])
class RxConsumer

@Module(imports = [RxConsumer::class])
class RxRoot

// A configurable object whose definition is the dynamic module of its own class, with a controller of its own.
@Controller("/rx-status") class RxStatusController { @Get fun status() = "ok" }

@Module(controllers = [RxStatusController::class]) object RxStatusFeature : ConfigurableModule {
    override fun definition() = DynamicModule.create(RxStatusFeature::class) { }
}

@Module(imports = [RxStatusFeature::class])
class RxStatusRoot

class ReExportTest {
    @Test fun `a class exported by a module is visible to its importers when it comes from a non-global import`() {
        Kest.create<RxRoot>().use { c ->
            assertEquals("store", c.get(RxUploadUser::class).who(), "RxUploadUser's RxStore is re-exported through RxUploads")
        }
    }

    @Test fun `a configurable object that is its own module registers its controllers once`() {
        Kest.create<RxStatusRoot>().use { c ->
            assertEquals(1, c.controllerDefs().count { it.type == RxStatusController::class }, "one controller definition, so one route")
        }
    }

    // Two modules that import each other, and each exports a class only the other provides: building one module's exports reaches the other's,
    // which reaches back. The lookup must finish (and find what it asked for), not recurse without end.
    @Test fun `modules that re-export each other through forwardRef start, and the re-export is found`() {
        val consumer = DynamicModule.create(RxCycleRoot::class) {
            provide(RxCycleUser::class) { r -> RxCycleUser(r.get(RxCycleB::class)) }
            imports(RxCycleAModule.forRoot())
        }
        Kest.create<RxCycleRoot> { import(consumer) }.use { c ->
            assertNotNull(c.get(RxCycleUser::class).b, "RxCycleB is re-exported by A, which imports B")
        }
    }
}

class RxCycleA
class RxCycleB
class RxCycleUser(val b: RxCycleB)

@Module class RxCycleAModule { companion object {
    fun forRoot(): DynamicModule = DynamicModule.create(RxCycleAModule::class) {
        global = false
        provide(RxCycleA::class) { RxCycleA() }
        exports(RxCycleA::class, RxCycleB::class)
        imports(forwardRef { RxCycleBModule.forRoot() })
    }
} }

@Module class RxCycleBModule { companion object {
    fun forRoot(): DynamicModule = DynamicModule.create(RxCycleBModule::class) {
        global = false
        provide(RxCycleB::class) { RxCycleB() }
        exports(RxCycleB::class, RxCycleA::class)
        imports(forwardRef { RxCycleAModule.forRoot() })
    }
} }

@Module class RxCycleRoot
