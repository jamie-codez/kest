package store

import io.kest.core.Kest
import io.kest.orm.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import kotlin.test.*

/** The NestJS shape: `TypeOrmModule.forRoot({ type, host, port, username, password, database, synchronize })`, one object per datasource. */
class DataSourceConfigTest {
    private fun reachable(port: Int) = try { java.net.Socket().use { it.connect(java.net.InetSocketAddress("localhost", port), 500) }; true } catch (e: Exception) { false }

    @Test fun `typed datasource options connect the way TypeOrmModule forRoot does`() {
        assumeTrue(reachable(55432) && reachable(53306) && reachable(57017), "databases not reachable")
        val app = Kest.create<GadgetModule> {
            import(OrmModule.forRoot(
                DataSourceOptions(DatabaseType.POSTGRES, name = "main", host = "localhost", port = 55432,
                    username = "kest", password = "kest", database = "kest", synchronize = true),
                DataSourceOptions(DatabaseType.MYSQL, name = "reports", port = 53306, username = "root", password = "kest", database = "kest",
                    url = "jdbc:mysql://localhost:53306/kest?allowPublicKeyRetrieval=true&useSSL=false"),
                DataSourceOptions(DatabaseType.MONGO, name = "events", port = 57017, database = "kest_typed"),
            ))
        }
        try {
            assertEquals(setOf("main", "reports", "events"), app.get(Orm::class).connections)
            val svc = app.get(GadgetService::class)
            svc.bound.deleteAll()
            val saved = svc.bound.save(Gadget(name = "from-typed-options"))
            assertEquals("from-typed-options", svc.bound.findById(saved.id!!)!!.name, "the repository works on a connection built from DataSourceOptions")
        } finally { app.close() }
    }
}
