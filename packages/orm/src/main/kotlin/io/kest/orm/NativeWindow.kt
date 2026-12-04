package io.kest.orm

/**
 * Ordering and paging applied around a raw SQL statement: the statement becomes a sub-select, and the window's `ORDER BY`, `LIMIT` and `OFFSET`
 * go outside it. [order] names entity properties for entity results and output column names for maps.
 */
class NativeWindow(val order: List<Order> = emptyList(), val limit: Int? = null, val offset: Long? = null) {
    companion object {
        @JvmField val NONE = NativeWindow()
    }
}
