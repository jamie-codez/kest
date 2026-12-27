package io.kest.apidocs

import kotlin.test.*

/** An `@Sse` route is documented as a text/event-stream, not as JSON, in the OpenAPI document and the reference spec. */
class SseSpecTest {
    private fun spec(response: ResponseDoc): ApiSpec {
        val op = ApiSpec.Op("feed", OperationDoc("GET", "/feed", "feed", responses = listOf(response)), "/events/feed")
        return ApiSpec("Kest", "1.0", "", emptyList(), listOf(ApiSpec.TagSpec("Events", "", listOf(op))), emptyMap())
    }

    @Suppress("UNCHECKED_CAST")
    private fun responseOf(doc: Map<String, Any?>): Map<String, Any?> {
        val paths = doc["paths"] as Map<String, Any?>
        val get = (paths["/events/feed"] as Map<String, Any?>)["get"] as Map<String, Any?>
        return (get["responses"] as Map<String, Any?>)["200"] as Map<String, Any?>
    }

    @Test fun `a stream of events is documented under text event-stream, with its data as a string`() {
        val response = responseOf(spec(ResponseDoc(200, "Success", T.string(nullable = false), "text/event-stream")).toOpenApi())
        @Suppress("UNCHECKED_CAST")
        val content = response["content"] as Map<String, Any?>
        assertEquals(setOf("text/event-stream"), content.keys)
        assertEquals(mapOf("type" to "string"), (content["text/event-stream"] as Map<String, Any?>)["schema"])
    }

    @Test fun `a plain JSON response keeps application json`() {
        val response = responseOf(spec(ResponseDoc(200, "Success", T.string(nullable = false))).toOpenApi())
        @Suppress("UNCHECKED_CAST")
        val content = response["content"] as Map<String, Any?>
        assertEquals(setOf("application/json"), content.keys)
    }

    @Test fun `the reference spec names the media type of each response`() {
        val json = spec(ResponseDoc(200, "Success", null, "text/event-stream")).toMap()["tags"].toString()
        assertTrue(json.contains("mediaType=text/event-stream"), json)
    }
}
