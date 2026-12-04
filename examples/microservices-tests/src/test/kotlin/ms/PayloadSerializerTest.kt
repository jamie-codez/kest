package ms

import io.kest.core.Json
import io.kest.core.Kest
import io.kest.core.Module
import io.kest.http.Codec
import io.kest.json.jackson.JacksonJsonModule
import io.kest.microservices.*
import org.junit.jupiter.api.Test
import java.time.Duration
import kotlin.reflect.KType
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** A payload serializer that wraps every value in `{"wrapped": …}` and otherwise defers to the container's codec. */
class WrappingCodec(private val inner: Codec) : Codec {
    override fun decode(bytes: ByteArray, type: KType): Any? {
        val wrapped = (Json.parseObject(String(bytes)) as Map<*, *>)["wrapped"]
        return inner.decode(Json.stringify(wrapped).toByteArray(), type)
    }
    override fun encode(value: Any, type: KType?): ByteArray = """{"wrapped":${String(inner.encode(value, type))}}""".toByteArray()
}

@Handler class WrappedGreeter { @MessagePattern("greet") fun greet(name: String): String = "hello $name" }
@Module(imports = [JacksonJsonModule::class], providers = [WrappedGreeter::class]) class WrappedGreeterModule

class PayloadSerializerTest {
    @Test fun `a service and its client use the same payload serializer, and the payloads on the wire are wrapped`() {
        val app = Kest.create<WrappedGreeterModule>()
        val wrapped = WrappingCodec(app.get(Codec::class))
        val tcp = TcpServer(0, "127.0.0.1")
        val running = app.microservice(tcp, codec = wrapped)
        val link = TcpClient("127.0.0.1", tcp.boundPort)
        val seen = mutableListOf<String>()
        val recording = object : ClientTransport by link {
            override fun request(pattern: String, id: String, dataJson: String, timeout: Duration, headers: Map<String, String>): String {
                seen += dataJson
                return link.request(pattern, id, dataJson, timeout, headers)
            }
        }
        val client = ClientProxy(recording, { wrapped }, Duration.ofSeconds(5))
        try {
            assertEquals("hello Ann", client.send<String>("greet", "Ann"))
            assertTrue(seen.single().contains("wrapped"), "the payload on the wire is the serializer's: ${seen.single()}")
        } finally { link.close(); running.close(); app.close() }
    }
}
