package store

import io.kest.core.ConfigurableModule
import io.kest.core.Kest
import io.kest.core.Module
import io.kest.orm.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import kotlin.test.*

/** Several connections in one configurable module, the block form and the typed form mixed, then imported by name. */
@Module object AllDatabasesModule : ConfigurableModule {
    override fun definition() = OrmModule.forRoot {
        synchronize = true                         // create missing tables and indexes at start (development)
        postgres("main", "jdbc:postgresql://localhost:55432/kest", "kest", "kest")
        mysql("reports", "jdbc:mysql://localhost:53306/kest?allowPublicKeyRetrieval=true&useSSL=false", "root", "kest")
        mongo("events", "mongodb://localhost:57017", database = "events")
        dataSource(DataSourceOptions(DatabaseType.MYSQL, name = "audit", port = 53306, username = "root", password = "kest",
            database = "kest", url = "jdbc:mysql://localhost:53306/kest?allowPublicKeyRetrieval=true&useSSL=false"))
    }
}

@Module(imports = [AllDatabasesModule::class])
class ComposedAppModule

class ComposedConfigurationTest {
    @Test fun `one configurable module holds every connection, and importing it configures them all`() {
        assumeTrue(listOf(55432, 53306, 57017).all { port ->
            try { java.net.Socket().use { it.connect(java.net.InetSocketAddress("localhost", port), 500) }; true } catch (e: Exception) { false }
        }, "databases not reachable")
        Kest.create<ComposedAppModule>().use { c ->
            assertEquals(setOf("main", "reports", "events", "audit"), c.get(Orm::class).connections)
        }
    }
}
