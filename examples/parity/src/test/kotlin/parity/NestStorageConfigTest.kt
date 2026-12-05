package parity

import io.kest.config.*
import io.kest.core.*
import io.kest.http.*
import io.kest.http.netty.NettyHttpAdapter
import io.kest.json.jackson.JacksonJsonModule
import io.kest.storage.*
import io.kest.testing.Testing
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.*

// The NestJS storage example, written in Kest. Its shape:
//
//   @Module({
//     imports: [
//       ConfigModule.forRoot({ isGlobal: true, load: [configuration] }),
//       StorageModule.forRootAsync({ inject: [ConfigService], useFactory: createStorageOptions }),
//     ],
//   })
//
// plus the two things NestJS does with the same parts: a module that imports ConfigModule and injects ConfigService into its own
// providers (static @Module), and a dynamic module that imports, injects and exports the same way (DynamicModule.create).

/** NestJS `configuration.ts`: the values the storage settings are read from. */
fun storageConfiguration(driver: String = "memory", root: String = "unused"): Map<String, Any?> =
    mapOf("storage" to mapOf("driver" to driver, "root" to root, "maxBytes" to 1024))

/** NestJS `createStorageOptions(config: ConfigService)`: picks the driver from configuration. */
fun createStorageDriver(config: ConfigService): StorageDriver = when (val driver = config.getOrThrow<String>("storage.driver")) {
    "memory" -> InMemoryStorage()
    "local" -> LocalStorage(Path.of(config.getOrThrow<String>("storage.root")))
    else -> throw KestException("storage.driver must be memory or local, not '$driver'")
}

// ---- a static module that imports ConfigModule and injects ConfigService into its provider ---------------------------

@Injectable class UploadPolicy(private val config: ConfigService) {
    private val maxBytes: Long = config.getOrThrow<Long>("storage.maxBytes")
    fun accepts(size: Int): Boolean = size <= maxBytes
}

@Module(imports = [ConfigModule::class], providers = [UploadPolicy::class], exports = [UploadPolicy::class])
class UploadPolicyModule

// ---- the controller that uses both -------------------------------------------------------------------------------------

@Controller("/uploads") class UploadController(private val storage: StorageService, private val policy: UploadPolicy) {
    @Post("/{name}") fun put(@PathParam("name") name: String, @QueryParam("text") text: String): String {
        if (!policy.accepts(text.length)) throw HttpException(413, "File too large")
        storage.put(name, text.toByteArray())
        return "stored $name"
    }
    @Get("/{name}") fun get(@PathParam("name") name: String): String =
        storage.get(name)?.readBytes()?.toString(Charsets.UTF_8) ?: throw NotFoundException("No file $name")
}

// ---- the dynamic module: imports, injects and exports, built with DynamicModule.create -----------------------------

@Module class UploadsModule {
    companion object {
        /** `forRoot` returns the configured module; its imports are built with it, its exports are what the application may use. */
        fun forRoot(storageDriver: String = "memory", root: String = "unused"): DynamicModule = DynamicModule.create(UploadsModule::class) {
            imports(
                ConfigModule.forRoot { ignoreEnvFile = true; ignoreEnvVars = true; load({ storageConfiguration(storageDriver, root) }) },
                StorageModule.forRootAsync { config: ConfigService -> driver = createStorageDriver(config) },
            )
            exports(StorageService::class)
        }
    }
}

@Module(imports = [JacksonJsonModule::class, UploadPolicyModule::class], controllers = [UploadController::class])
class StorageAppModule

/** A root with nothing of its own, so a test can start a dynamic module alone. */
@Module class PlainRootModule

class NestStorageConfigTest {

    @Test fun `the root module takes ConfigService from ConfigModule forRoot, and StorageModule forRootAsync reads its driver from it`() {
        val app = Testing.createModule<StorageAppModule> {
            import(
                ConfigModule.forRoot { ignoreEnvFile = true; ignoreEnvVars = true; load({ storageConfiguration() }) },
                StorageModule.forRootAsync { config: ConfigService -> driver = createStorageDriver(config) },
            )
        }
        app.use { m ->
            val s = m.startHttp(NettyHttpAdapter(0)) { }
            assertEquals("stored a.txt", s.post("/uploads/a.txt?text=hello").text, "the static module's controller stores through StorageService")
            assertEquals("hello", s.get("/uploads/a.txt").text, "and reads it back from the driver ConfigService chose")
            assertEquals(413, s.post("/uploads/big.txt?text=" + "x".repeat(2000)).status, "UploadPolicy read storage.maxBytes from ConfigService")
        }
    }

    @Test fun `a dynamic module imports ConfigModule and StorageModule, injects ConfigService and exports StorageService`() {
        val root = Files.createTempDirectory("kest-uploads")
        val app = Testing.createModule<StorageAppModule> { import(UploadsModule.forRoot(storageDriver = "local", root = root.toString())) }
        app.use { m ->
            val s = m.startHttp(NettyHttpAdapter(0)) { }
            assertEquals("stored b.txt", s.post("/uploads/b.txt?text=on-disk").text)
            assertTrue(Files.readString(root.resolve("b.txt")) == "on-disk", "the local driver wrote under the root that configuration gave")
            assertEquals("on-disk", s.get("/uploads/b.txt").text)
        }
    }

    @Test fun `a dynamic module cannot export a type it neither provides nor imports`() {
        val broken = DynamicModule.create(UploadsModule::class) { exports(UploadPolicy::class) }
        val error = assertFailsWith<KestException> { Testing.createModule<StorageAppModule> { import(broken) } }
        assertContains(error.message!!, "exports UploadPolicy")
    }

    @Test fun `an export that a dynamic module re-exports from an import is accepted`() {
        val reexport = DynamicModule.create(UploadsModule::class) {
            imports(StorageModule.forRoot())
            exports(StorageService::class)
        }
        Testing.createModule<PlainRootModule> { import(reexport) }.use { }
    }
}
