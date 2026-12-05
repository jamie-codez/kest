package plat.rpc

import io.kest.core.Kest
import io.kest.core.Module
import io.kest.http.*
import io.kest.http.netty.NettyHttpAdapter
import io.kest.json.jackson.JacksonJsonModule
import io.kest.rpc.Query
import io.kest.rpc.Router
import io.kest.rpc.procedures
import io.kest.rpc.useRpc
import org.junit.jupiter.api.Test
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import kotlin.test.assertEquals

// The same router name in two versions: the version is the first part of the procedure's path.
@Router("user", "v1") class UserV1Router { @Query fun byId(input: UserId): String = "v1 ${input.id}" }
@Router("user", "v2") class UserV2Router { @Query fun byId(input: UserId): String = "v2 ${input.id}" }

@Module(imports = [JacksonJsonModule::class], providers = [UserV1Router::class, UserV2Router::class])
class RpcVersionModule

class RpcVersionTest {
    @Test fun `a version is the first part of the procedure path, so two versions of one router are served side by side`() {
        val app = Kest.create<RpcVersionModule>()
        assertEquals(setOf("v1.user.byId", "v2.user.byId"), procedures(app).keys)
        val server = app.http(NettyHttpAdapter(0)) { useRpc { } }
        try {
            val res = HttpClient.newHttpClient().send(
                HttpRequest.newBuilder(URI("http://localhost:${server.port}/trpc/v2.user.byId?input=%7B%22id%22%3A%22u1%22%7D")).build(),
                HttpResponse.BodyHandlers.ofString(),
            )
            assertEquals("""{"result":{"data":"v2 u1"}}""", res.body())
        } finally { server.stop(); app.close() }
    }
}
