package io.kest.core

/** A bad page number, page size or sort in a request for a page. The HTTP layer answers it with 400. */
class InvalidPagingException(message: String) : IllegalArgumentException(message)

/** The direction of one sort key. Pass it where a sort is named: `order = mapOf("name" to SortDirection.DESC)`, `findPage(orderBy = "name", direction = SortDirection.DESC)`. */
enum class SortDirection { ASC, DESC }

class SortOrder(val property: String, val descending: Boolean = false) {
    constructor(property: String, direction: SortDirection) : this(property, direction == SortDirection.DESC)
    val direction: SortDirection get() = if (descending) SortDirection.DESC else SortDirection.ASC
    override fun toString() = (if (descending) "-" else "") + property
}

/**
 * How to order results: `Sort.by("name")`, `Sort.by("createdAt").descending()`, `Sort.by("lastName").and(Sort.by("firstName"))`, or parsed from a query string with [parse] (`"name,-createdAt"`).
 * Properties are entity property names; the repository rejects names that are not stored properties, so a user-supplied sort cannot reach the database as text.
 */
class Sort private constructor(val orders: List<SortOrder>) {
    val isSorted get() = orders.isNotEmpty()
    fun descending() = Sort(orders.map { SortOrder(it.property, true) })
    fun ascending() = Sort(orders.map { SortOrder(it.property, false) })
    fun and(other: Sort) = Sort(orders + other.orders)
    override fun toString() = orders.joinToString(",")

    companion object {
        @JvmField val UNSORTED = Sort(emptyList())
        @JvmStatic fun by(vararg properties: String) = Sort(properties.map { SortOrder(it) })
        /** Typed: `Sort.by(Account::name, Account::createdAt)`. A renamed property does not compile. */
        @JvmStatic fun by(vararg properties: kotlin.reflect.KProperty1<*, *>) = Sort(properties.map { SortOrder(it.name) })
        @JvmStatic fun by(order: List<SortOrder>) = Sort(order)

        /** `name`, `-name`, `name:desc`, `name:asc`, several separated by commas. Blank means unsorted. */
        @JvmStatic fun parse(text: String?): Sort {
            if (text.isNullOrBlank()) return UNSORTED
            return Sort(text.split(',').map { it.trim() }.filter { it.isNotEmpty() }.map { part ->
                val desc = part.startsWith("-") || part.endsWith(":desc", ignoreCase = true)
                val name = part.removePrefix("-").removePrefix("+").substringBefore(':').trim()
                if (!Regex("[A-Za-z_][A-Za-z0-9_]*").matches(name)) throw InvalidPagingException("Invalid sort '$part'")
                SortOrder(name, desc)
            })
        }
    }
}

/** Which page of a result is wanted. **Pages count from 1**, so `?page=1` is the first page. */
interface Pageable {
    val page: Int
    val size: Int
    val sort: Sort
    /** Rows to skip. */
    val offset: Long get() = (page - 1L) * size
}

class PageRequest @JvmOverloads constructor(override val page: Int = 1, override val size: Int = 20, override val sort: Sort = Sort.UNSORTED) : Pageable {
    init {
        if (page < 1) throw InvalidPagingException("page must be 1 or more, was $page")
        if (size < 1) throw InvalidPagingException("size must be 1 or more, was $size")
    }
    fun next() = PageRequest(page + 1, size, sort)
    fun previous() = PageRequest(maxOf(1, page - 1), size, sort)
    fun withSort(sort: Sort) = PageRequest(page, size, sort)
    override fun toString() = "page $page, size $size" + if (sort.isSorted) ", sort $sort" else ""

    companion object {
        @JvmStatic @JvmOverloads fun of(page: Int, size: Int, sort: Sort = Sort.UNSORTED) = PageRequest(page, size, sort)
        @JvmStatic fun first(size: Int = 20) = PageRequest(1, size)
    }
}

/** One page of results with the totals, ready to serialise as `{ items, page, size, total, pages, hasNext, hasPrevious }`. */
class Page<T>(val items: List<T>, override val page: Int, override val size: Int, val total: Long, override val sort: Sort = Sort.UNSORTED) : Pageable {
    val pages: Int get() = if (total == 0L) 0 else ((total + size - 1) / size).toInt()
    val hasNext: Boolean get() = page < pages
    val hasPrevious: Boolean get() = page > 1 && total > 0
    val isEmpty: Boolean get() = items.isEmpty()
    fun <R> map(transform: (T) -> R) = Page(items.map(transform), page, size, total, sort)
    fun next(): PageRequest = PageRequest(page + 1, size, sort)
    override fun toString() = "Page $page of $pages ($total in all)"
}

/** A page without a total: cheaper (no COUNT) and enough for "load more" lists. [hasNext] is true when at least one more row exists. */
class Slice<T>(val items: List<T>, override val page: Int, override val size: Int, val hasNext: Boolean, override val sort: Sort = Sort.UNSORTED) : Pageable {
    val hasPrevious: Boolean get() = page > 1
    fun <R> map(transform: (T) -> R) = Slice(items.map(transform), page, size, hasNext, sort)
}
