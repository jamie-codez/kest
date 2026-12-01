package io.kest.json.kotlinx

import kotlinx.serialization.Serializable
import kotlin.reflect.typeOf
import kotlin.test.*

class KotlinxCodecTest {
    @Serializable data class Greeting(val text: String, val count: Int)

    private val codec = KotlinxCodec()

    @Test fun `a serializable value round-trips through JSON`() {
        val bytes = codec.encode(Greeting("hello", 2), null)
        assertEquals("""{"text":"hello","count":2}""", String(bytes))
        assertEquals(Greeting("hello", 2), codec.decode(bytes, typeOf<Greeting>()))
    }

    @Test fun `unknown fields in the input are ignored`() {
        val decoded = codec.decode("""{"text":"hi","count":1,"extra":true}""".toByteArray(), typeOf<Greeting>())
        assertEquals(Greeting("hi", 1), decoded)
    }
}
