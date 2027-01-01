package io.kest.orm

import kotlin.test.*

class QueryCacheLayoutTest {
    /** Two fields of the same type: moving one of them to another position must not let a cached row decode into the wrong field. */
    class Both(val a: String, val b: String)

    private class LayoutMeta(override val columns: List<ColumnMeta>) : EntityMeta<Both> {
        override val type = Both::class
        override val name = "both"
        override val idColumn = ColumnMeta("id", "id", ColumnType.STRING, nullable = false, id = true)
        override val idStrategy: IdStrategy? = null
        override val versionColumn: ColumnMeta? = null
        override fun read(r: RowReader): Both = error("not read by this test")
        override fun write(e: Both, w: RowWriter) = error("not written by this test")
        override fun idOf(e: Both): Any? = null
        override fun withId(e: Both, id: Any): Both = error("not used by this test")
        override fun versionOf(e: Both): Long = 0L
        override fun withVersion(e: Both, v: Long): Both = error("not used by this test")
    }

    private fun column(name: String) = ColumnMeta(name, name, ColumnType.STRING, nullable = false)
    private val abOrder = LayoutMeta(listOf(column("a"), column("b")))
    private val baOrder = LayoutMeta(listOf(column("b"), column("a")))

    private fun cache() = QueryResultCache("test", QueryCacheOptions().apply { alwaysEnabled = true })

    @Test fun `the same layout shares a cached result`() {
        val cache = cache()
        var loads = 0
        cache.read<String>(null, { shapeOf(abOrder, Query.ALL) }, arrayOf(), false, { it.toByteArray() }, { String(it) }) { loads++; "first" }
        val again = cache.read<String>(null, { shapeOf(abOrder, Query.ALL) }, arrayOf(), false, { it.toByteArray() }, { String(it) }) { loads++; "second" }
        assertEquals(1, loads, "the second read is a hit")
        assertEquals("first", again)
    }

    @Test fun `a reordered layout misses the cache and reads the datastore instead of decoding the old positions`() {
        val cache = cache()
        var loads = 0
        cache.read<String>(null, { shapeOf(abOrder, Query.ALL) }, arrayOf(), false, { it.toByteArray() }, { String(it) }) { loads++; "a-then-b" }
        val after = cache.read<String>(null, { shapeOf(baOrder, Query.ALL) }, arrayOf(), false, { it.toByteArray() }, { String(it) }) { loads++; "b-then-a" }
        assertEquals(2, loads, "the reordered entity must not be served the entry written for the old order")
        assertEquals("b-then-a", after)
    }

    @Test fun `a whole-table, by-id or count read with a reordered layout misses a shared entry of the old layout`() {
        for (read in listOf("byId", "all", "count")) {
            val cache = cache()
            var loads = 0
            cache.read<String>(null, { builtInShape(abOrder, read) }, arrayOf(), false, { it.toByteArray() }, { String(it) }) { loads++; "old" }
            val after = cache.read<String>(null, { builtInShape(baOrder, read) }, arrayOf(), false, { it.toByteArray() }, { String(it) }) { loads++; "new" }
            assertEquals(2, loads, "$read: the reordered layout must not reuse the old entry")
            assertEquals("new", after)
        }
    }

    @Test fun `the layout names the column name, property and type in position order`() {
        assertEquals("a:a:STRING;b:b:STRING", layoutOf(abOrder))
        assertEquals("b:b:STRING;a:a:STRING", layoutOf(baOrder))
    }
}
