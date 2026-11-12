package io.kest.core

/** A page found by "what comes after this row" instead of "skip N rows": stays fast on huge tables, and does not skip or repeat rows when data changes between requests. */
class CursorPage<T>(val items: List<T>, val size: Int, val nextCursor: String?) {
    val hasNext: Boolean get() = nextCursor != null
    fun <R> map(transform: (T) -> R) = CursorPage(items.map(transform), size, nextCursor)
}

/** Which page of a cursor-paged list is wanted: the rows after [after] (null: from the start). */
class CursorRequest @JvmOverloads constructor(val after: String? = null, val size: Int = 20) {
    init { if (size < 1) throw InvalidPagingException("size must be 1 or more, was $size") }
}
