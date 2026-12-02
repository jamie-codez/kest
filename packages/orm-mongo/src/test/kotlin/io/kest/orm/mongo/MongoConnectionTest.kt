package io.kest.orm.mongo

import io.kest.orm.Orm
import org.junit.jupiter.api.Assumptions.assumeTrue
import java.net.InetSocketAddress
import java.net.Socket
import kotlin.test.*

/** Runs against the MongoDB from tools/test-infra.sh (localhost:57017) and skips itself when none is listening. */
class MongoConnectionTest {
    private fun reachable(port: Int) = try { Socket().use { it.connect(InetSocketAddress("localhost", port), 300) }; true } catch (_: Exception) { false }

    @Test fun `a MongoDB connection is registered under its name`() {
        assumeTrue(reachable(57017), "MongoDB is not running on localhost:57017 (tools/test-infra.sh up db)")
        val orm = Orm {
            mongo("main", "mongodb://localhost:57017", "kest_test", transactions = false)
        }
        try {
            assertNotNull(orm.connection("main"))
        } finally {
            orm.close()
        }
    }
}
