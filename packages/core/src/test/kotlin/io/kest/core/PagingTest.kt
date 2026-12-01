package io.kest.core

import kotlin.test.*

class PagingTest {
    @Test fun `sort reads names, descending markers and ignores blanks`() {
        val sort = Sort.parse("name,-createdAt,price:desc,age:asc")
        assertEquals(listOf("name", "createdAt", "price", "age"), sort.orders.map { it.property })
        assertEquals(listOf(false, true, true, false), sort.orders.map { it.descending })
        assertEquals("name,-createdAt,-price,age", sort.toString())
        assertFalse(Sort.parse(null).isSorted)
        assertFalse(Sort.parse("   ").isSorted)
        assertEquals(listOf("id"), Sort.parse(" id , ").orders.map { it.property })
    }

    @Test fun `sort refuses anything that is not a plain property name`() {
        assertFailsWith<InvalidPagingException> { Sort.parse("name; drop table users") }
        assertFailsWith<InvalidPagingException> { Sort.parse("1abc") }
        assertFailsWith<InvalidPagingException> { Sort.parse("a.b") }
    }

    @Test fun `pages count from one, and the offset skips the pages before`() {
        assertEquals(0L, PageRequest.first(10).offset)
        assertEquals(20L, PageRequest.of(3, 10).offset)
        assertEquals(2, PageRequest.of(1, 10).next().page)
        assertEquals(1, PageRequest.of(1, 10).previous().page, "previous never goes below page 1")
        assertFailsWith<InvalidPagingException> { PageRequest.of(0, 10) }
        assertFailsWith<InvalidPagingException> { PageRequest.of(1, 0) }
    }

    @Test fun `a page knows its neighbours and the number of pages`() {
        val middle = Page(listOf(1, 2), page = 2, size = 2, total = 5)
        assertEquals(3, middle.pages)
        assertTrue(middle.hasNext)
        assertTrue(middle.hasPrevious)
        assertFalse(Page(listOf(5), page = 3, size = 2, total = 5).hasNext)

        val empty = Page<Int>(emptyList(), page = 1, size = 2, total = 0)
        assertEquals(0, empty.pages)
        assertFalse(empty.hasNext)
        assertFalse(empty.hasPrevious)
        assertTrue(empty.isEmpty)
    }

    @Test fun `mapping a page keeps its totals`() {
        val mapped = Page(listOf(1, 2), page = 1, size = 2, total = 9).map { "item $it" }
        assertEquals(listOf("item 1", "item 2"), mapped.items)
        assertEquals(5, mapped.pages)
    }

    @Test fun `a slice only says whether more rows follow`() {
        val first = Slice(listOf(1, 2), page = 1, size = 2, hasNext = true)
        assertFalse(first.hasPrevious)
        assertTrue(first.hasNext)
        assertTrue(Slice(listOf(3), page = 2, size = 2, hasNext = false).hasPrevious)
    }

    @Test fun `a cursor page has a next page only when it names a cursor`() {
        assertFalse(CursorPage(listOf(1), 10, null).hasNext)
        assertTrue(CursorPage(listOf(1), 10, "abc").hasNext)
        assertNull(CursorRequest().after)
        assertEquals(20, CursorRequest().size)
        assertFailsWith<InvalidPagingException> { CursorRequest(size = 0) }
    }
}
