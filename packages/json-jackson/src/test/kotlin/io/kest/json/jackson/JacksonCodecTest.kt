package io.kest.json.jackson

import kotlin.reflect.typeOf
import kotlin.test.*

class JacksonCodecTest {
    data class Item(val id: Int, val name: String)

    private val codec = JacksonCodec()

    @Test fun `a value round-trips through JSON`() {
        val bytes = codec.encode(Item(1, "Ann"), null)
        assertEquals("""{"id":1,"name":"Ann"}""", String(bytes))
        assertEquals(Item(1, "Ann"), codec.decode(bytes, typeOf<Item>()))
    }

    @Test fun `a list of values decodes to a list`() {
        val bytes = codec.encode(listOf(Item(1, "a"), Item(2, "b")), null)
        assertEquals(listOf(Item(1, "a"), Item(2, "b")), codec.decode(bytes, typeOf<List<Item>>()))
    }
}
