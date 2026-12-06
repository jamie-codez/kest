package tutorials.eventdriven

import io.kest.http.jdk.JdkHttpAdapter
import io.kest.microservices.redis.RedisOptions
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** One order placed over HTTP reaches inventory and notifications, each through its own subscription. */
class ShopTest {
    private fun up(port: Int) = try { Socket().use { it.connect(InetSocketAddress("localhost", port), 500); true } } catch (e: Exception) { false }

    @Test fun `an order event reaches every service that listens for it`() {
        assumeTrue(up(56379), "redis is not running (tools/test-infra.sh up brokers)")
        val redis = RedisOptions("localhost", 56379)
        val inventory = io.kest.core.Kest.create<InventoryModule>()
        val notifications = io.kest.core.Kest.create<NotificationsModule>()
        val inventoryService = inventory.serveEvents(redis)
        val notificationService = notifications.serveEvents(redis)
        val api = apiApp(redis)
        val server = api.serveApi(JdkHttpAdapter(0))
        try {
            val conn = URI("http://127.0.0.1:${server.port}/orders").toURL().openConnection() as HttpURLConnection
            conn.requestMethod = "POST"; conn.doOutput = true; conn.setRequestProperty("content-type", "application/json")
            conn.outputStream.use { it.write("""{"orderId":"o-1","quantity":2}""".toByteArray()) }
            assertEquals(202, conn.responseCode)

            val stock = inventory.get(Stock::class)
            val notices = notifications.get(Notices::class)
            val deadline = System.currentTimeMillis() + 5_000
            while ((stock.reserved.isEmpty() || notices.sent.isEmpty()) && System.currentTimeMillis() < deadline) Thread.sleep(50)
            assertTrue("o-1" in stock.reserved, "inventory reserved the stock")
            assertEquals(listOf("order o-1 placed"), notices.sent.toList(), "notifications recorded the order")
        } finally {
            server.stop(); inventoryService.close(); notificationService.close()
            api.close(); inventory.close(); notifications.close()
        }
    }
}
