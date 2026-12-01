package io.kest.testing

import kotlin.test.*

class TestResponseTest {
    private val response = TestResponse(200, mapOf("Content-Type" to listOf("text/plain")), "hello world".toByteArray())

    @Test fun `expectations pass when they hold`() {
        response.expectStatus(200).expectHeader("content-type", "text/plain").expectBodyContains("world")
    }

    @Test fun `an expectation that does not hold names the actual value`() {
        val error = assertFailsWith<IllegalStateException> { response.expectStatus(404) }
        assertTrue("was 200" in error.message!!, error.message)
    }
}
