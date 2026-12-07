package tutorials.databases

import io.kest.core.Kest
import io.kest.orm.Orm
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.net.InetSocketAddress
import java.net.Socket
import kotlin.test.assertEquals

/** The configurations start the connections they describe. The test needs the databases of `tools/test-infra.sh up db`. */
class DatabasesTest {
    private fun up(port: Int) = try { Socket().use { it.connect(InetSocketAddress("localhost", port), 500); true } } catch (e: Exception) { false }

    @Test fun `typed datasource options start one connection`() {
        assumeTrue(up(53306), "mysql is not running (tools/test-infra.sh up db)")
        Kest.create<PrimaryDatabaseApp>().use { c -> assertEquals(setOf("default"), c.get(Orm::class).connections) }
    }

    @Test fun `one configurable module starts every connection`() {
        assumeTrue(up(55432) && up(53306) && up(57017), "databases are not running (tools/test-infra.sh up db)")
        Kest.create<AllDatabasesApp>().use { c -> assertEquals(setOf("main", "events", "reports"), c.get(Orm::class).connections) }
    }
}
