package tutorials.eventdriven

import io.kest.core.Kest
import io.kest.http.jdk.JdkHttpAdapter
import io.kest.ktorm.KtormModule
import io.kest.microservices.redis.RedisOptions
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The order flow of ShopTest, with the inventory service writing each reservation to Postgres. Run once with the ORM (a TypeORM-style
 * entity and repository) and once with Ktorm. The API publishes one `order.placed`; both reactions land in their own table.
 */
class ShopPersistenceTest {
    private fun up(port: Int) = try { Socket().use { it.connect(InetSocketAddress("localhost", port), 500); true } } catch (e: Exception) { false }

    private fun placeOrder(port: Int, orderId: String, quantity: Int) {
        val conn = URI("http://127.0.0.1:$port/orders").toURL().openConnection() as HttpURLConnection
        conn.requestMethod = "POST"; conn.doOutput = true; conn.setRequestProperty("content-type", "application/json")
        conn.outputStream.use { it.write("""{"orderId":"$orderId","quantity":$quantity}""".toByteArray()) }
        assertEquals(202, conn.responseCode)
    }

    private fun awaitTrue(what: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 5_000
        while (!what() && System.currentTimeMillis() < deadline) Thread.sleep(50)
    }

    @Test fun `an order is reserved in an ORM table through its repository`() {
        assumeTrue(up(56379) && up(55432), "redis or postgres is not running (tools/test-infra.sh up)")
        val redis = RedisOptions("localhost", 56379)
        val orderId = "orm-" + UUID.randomUUID()
        val inventory = Kest.create<OrmInventoryModule>()
        val notifications = Kest.create<NotificationsModule>()
        val inventoryService = inventory.serveEvents(redis)
        val notificationService = notifications.serveEvents(redis)
        val api = apiApp(redis)
        val server = api.serveApi(JdkHttpAdapter(0))
        try {
            placeOrder(server.port, orderId, quantity = 2)
            val reservations = inventory.get(ReservationRepository::class)
            awaitTrue { reservations.countByOrderId(orderId) == 1L }
            val row = reservations.findByOrderId(orderId)
            assertTrue(row != null, "the order is a row of the ORM table")
            assertEquals(2, row?.quantity)
            awaitTrue { notifications.get(Notices::class).sent.isEmpty().not() }
            assertTrue("order $orderId placed" in notifications.get(Notices::class).sent, "notifications heard the same event")
        } finally {
            server.stop(); inventoryService.close(); notificationService.close()
            api.close(); inventory.close(); notifications.close()
        }
    }

    @Test fun `an order ID longer than 80 characters is reserved in a Ktorm table`() {
        assumeTrue(up(56379) && up(55432), "redis or postgres is not running (tools/test-infra.sh up)")
        val redis = RedisOptions("localhost", 56379)
        val orderId = "ktorm-long-" + UUID.randomUUID() + "-" + "x".repeat(100)
        val inventory = Kest.create<KtormInventoryModule> {
            import(KtormModule.register { url = "jdbc:postgresql://localhost:55432/kest"; user = "kest"; password = "kest" })
        }
        val inventoryService = inventory.serveEvents(redis)
        val api = apiApp(redis)
        val server = api.serveApi(JdkHttpAdapter(0))
        try {
            placeOrder(server.port, orderId, quantity = 2)
            val ledger = inventory.get(ReservationLedger::class)
            awaitTrue { ledger.count(orderId) == 1 }
            assertEquals(1, ledger.count(orderId), "a long order ID is a row of the Ktorm table, not a rejected insert")
        } finally {
            server.stop(); inventoryService.close(); api.close(); inventory.close()
        }
    }

    @Test fun `an order is reserved in a Ktorm table`() {
        assumeTrue(up(56379) && up(55432), "redis or postgres is not running (tools/test-infra.sh up)")
        val redis = RedisOptions("localhost", 56379)
        val orderId = "ktorm-" + UUID.randomUUID()
        val inventory = Kest.create<KtormInventoryModule> {
            import(KtormModule.register { url = "jdbc:postgresql://localhost:55432/kest"; user = "kest"; password = "kest" })
        }
        val notifications = Kest.create<NotificationsModule>()
        val inventoryService = inventory.serveEvents(redis)
        val notificationService = notifications.serveEvents(redis)
        val api = apiApp(redis)
        val server = api.serveApi(JdkHttpAdapter(0))
        try {
            placeOrder(server.port, orderId, quantity = 3)
            val ledger = inventory.get(ReservationLedger::class)
            awaitTrue { ledger.count(orderId) == 1 }
            assertEquals(1, ledger.count(orderId), "the order is a row of the Ktorm table")
            awaitTrue { notifications.get(Notices::class).sent.isEmpty().not() }
            assertTrue("order $orderId placed" in notifications.get(Notices::class).sent, "notifications heard the same event")
        } finally {
            server.stop(); inventoryService.close(); notificationService.close()
            api.close(); inventory.close(); notifications.close()
        }
    }
}
