package ms

import io.kest.core.Kest
import io.kest.core.Module
import io.kest.http.Codec
import io.kest.json.jackson.JacksonJsonModule
import io.kest.microservices.*
import org.junit.jupiter.api.Test
import java.io.IOException
import java.time.Duration
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

// Two servers of one service: they answer with their own name, so the test can tell which one a call reached.
@Handler class ClusterNodeA { @MessagePattern("who") fun who(): String = "A" }
@Handler class ClusterNodeB { @MessagePattern("who") fun who(): String = "B" }
@Module(imports = [JacksonJsonModule::class], providers = [ClusterNodeA::class]) class ClusterNodeAModule
@Module(imports = [JacksonJsonModule::class], providers = [ClusterNodeB::class]) class ClusterNodeBModule

class ClusterFailoverTest {
    @Test fun `calls move to the next server when one is down, and stay there`() {
        val appA = Kest.create<ClusterNodeAModule>()
        val serverA = TcpServer(0, "127.0.0.1")
        val runA = appA.microservice(serverA)
        val appB = Kest.create<ClusterNodeBModule>()
        val serverB = TcpServer(0, "127.0.0.1")
        val runB = appB.microservice(serverB)
        val cluster = FailoverClientTransport(listOf(TcpClient("127.0.0.1", serverA.boundPort), TcpClient("127.0.0.1", serverB.boundPort)))
        val client = ClientProxy(cluster, { appA.get(Codec::class) }, Duration.ofSeconds(3))
        try {
            assertEquals("A", client.send<String>("who"), "the first server answers while it is up")
            runA.close()
            Thread.sleep(300)                       // let the connection to A notice that it has closed
            assertEquals("B", client.send<String>("who"), "A is down: the call goes to B")
            assertEquals("B", client.send<String>("who"), "and B stays the one used")
        } finally { runB.close(); runA.close(); appA.close(); appB.close() }
    }

    @Test fun `when no server can be reached the call fails with the connection error`() {
        // Nothing listens on port 1, which is below the ephemeral range the OS hands out to servers. A port the test closed could be reused
        // by the OS (on Linux, a loopback connection to a closed ephemeral port can even connect to itself), so the refusal is not guaranteed.
        val port = 1
        val cluster = FailoverClientTransport(listOf(TcpClient("127.0.0.1", port)))
        val client = ClientProxy(cluster, { Kest.create<ClusterNodeAModule>().get(Codec::class) }, Duration.ofSeconds(3))
        assertFailsWith<IOException> { client.send<String>("who") }
    }
}
