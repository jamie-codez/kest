package io.kest.http.netty

import io.kest.core.Module
import io.kest.core.Controller
import io.kest.http.Get
import io.kest.testing.Testing
import kotlin.test.Test
import kotlin.test.assertTrue
import java.net.Socket

@Controller("/ping") class NettyPingController {
    @Get fun ping(): String = "pong"
}

@Module(controllers = [NettyPingController::class]) class NettyPingModule

class NettyHttpAdapterTest {
    @Test fun `a route answers over Netty`() {
        Testing.createModule<NettyPingModule>().use { m ->
            m.startHttp(NettyHttpAdapter(0)).get("/ping").expectStatus(200).expectBodyContains("pong")
        }
    }

    /** `ab -k` and other HTTP/1.0 clients keep a connection only if the response says so: "Connection: keep-alive". */
    @Test fun `an HTTP-1-0 keep-alive request gets keep-alive back and the connection stays open`() {
        Testing.createModule<NettyPingModule>().use { m ->
            val server = m.startHttp(NettyHttpAdapter(0))
            Socket("127.0.0.1", server.port).use { socket ->
                socket.soTimeout = 3_000
                val out = socket.getOutputStream()
                val input = socket.getInputStream()
                repeat(2) {   // the same connection serves a second request
                    out.write("GET /ping HTTP/1.0\r\nHost: localhost\r\nConnection: Keep-Alive\r\n\r\n".toByteArray())
                    out.flush()
                    val head = readHead(input)
                    assertTrue(head.contains("200"), head)
                    assertTrue(head.lowercase().contains("connection: keep-alive"), head)
                    readBody(input, head)
                }
            }
        }
    }

    private fun readHead(input: java.io.InputStream): String {
        val sb = StringBuilder()
        while (!sb.endsWith("\r\n\r\n")) {
            val b = input.read(); if (b < 0) break; sb.append(b.toChar())
        }
        return sb.toString()
    }

    private fun readBody(input: java.io.InputStream, head: String) {
        val length = Regex("(?i)content-length: *(\\d+)").find(head)?.groupValues?.get(1)?.toInt() ?: 0
        input.readNBytes(length)
    }
}
