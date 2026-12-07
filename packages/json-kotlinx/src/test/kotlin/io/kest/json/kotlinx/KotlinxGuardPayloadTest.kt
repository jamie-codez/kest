package io.kest.json.kotlinx

import io.kest.http.ExecutionContext
import io.kest.http.HttpContext
import io.kest.http.HttpMethod
import io.kest.http.HttpRequest
import kotlin.test.Test
import kotlin.test.assertEquals

// A guard on a message handler reads the payload with switchToRpc().getData(). KotlinxCodec cannot decode an untyped value,
// so the payload must still come out as a plain tree, not as the raw JSON text.
class KotlinxGuardPayloadTest {
    private fun payloadOf(data: Any?): Any? {
        val http = HttpContext(HttpRequest(HttpMethod.POST, "/messages"), emptyMap(), KotlinxCodec())
        val ctx = ExecutionContext(http, Any::class, "handle", emptyList(), emptyList(), "rpc", data, null)
        return ctx.switchToRpc().getData()
    }

    @Test fun `a kotlinx codec gives a guard the JSON payload as a plain tree`() {
        val payload = payloadOf("""{"name":"Ann","tags":["a","b"]}""")
        assertEquals("Ann", (payload as Map<*, *>)["name"], "the guard reads the field, not the raw text")
        assertEquals(listOf("a", "b"), (payload as Map<*, *>)["tags"])
    }

    @Test fun `text that is not JSON reaches the guard unchanged`() {
        assertEquals("not json", payloadOf("not json"))
    }
}
