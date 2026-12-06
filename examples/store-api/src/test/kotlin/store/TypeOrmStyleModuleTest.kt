package store

import io.kest.core.ConfigurableModule
import io.kest.core.Kest
import io.kest.core.Module
import io.kest.orm.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import kotlin.test.*

/**
 * The NestJS `@Module({ imports: [TypeOrmModule.forRoot({ ... })] })` shape. An annotation cannot call a function, so the call sits in
 * a `ConfigurableModule` object, and the `@Module` names that object as an import.
 */
@Module object AppDatabase : ConfigurableModule {
    override fun definition() = OrmModule.forRoot(
        DataSourceOptions(DatabaseType.MYSQL, host = "localhost", port = 53306, username = "root", password = "kest",
            database = "kest", synchronize = true, url = "jdbc:mysql://localhost:53306/kest?allowPublicKeyRetrieval=true&useSSL=false"),
    )
}

@Module(imports = [AppDatabase::class])
class TypeOrmStyleAppModule

class TypeOrmStyleModuleTest {
    @Test fun `a module imports its datasource by naming a ConfigurableModule object`() {
        assumeTrue(try { java.net.Socket().use { it.connect(java.net.InetSocketAddress("localhost", 53306), 500) }; true } catch (e: Exception) { false }, "databases not reachable")
        Kest.create<TypeOrmStyleAppModule>().use { c ->
            assertEquals(setOf("default"), c.get(Orm::class).connections, "the datasource from forRoot is configured")
        }
    }
}
