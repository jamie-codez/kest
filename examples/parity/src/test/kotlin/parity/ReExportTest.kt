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
}
