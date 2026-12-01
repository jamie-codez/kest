package io.kest.http.client

import kotlin.test.*

class ClientResponseTest {
    private fun response(status: Int, body: String = "") =
        ClientResponse(status, mapOf("Content-Type" to listOf("application/json")), body.toByteArray()) { null }

    @Test fun `header lookup ignores case`() {
        assertEquals("application/json", response(200).header("content-type"))
        assertNull(response(200).header("x-missing"))
    }

    @Test fun `a success status passes ensureOk, and an error status throws with its body`() {
        assertEquals(200, response(200).ensureOk().status)
        val error = assertFailsWith<HttpStatusException> { response(404, "missing").ensureOk() }
        assertEquals(404, error.status)
        assertTrue("missing" in error.body)
    }

    @Test fun `a request keeps the method, URL and headers it was built with`() {
        val request = ClientRequest("POST", "http://localhost/orders", mapOf("X-Trace" to "1"), null)
        assertEquals("POST", request.method)
        assertEquals("http://localhost/orders", request.url)
        assertEquals("1", request.headers["X-Trace"])
    }
}
