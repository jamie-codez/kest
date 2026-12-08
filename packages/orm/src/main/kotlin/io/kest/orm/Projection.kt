package io.kest.orm

import kotlin.reflect.KProperty1

/**
 * One row read with only some of its columns (see `findSelected`, `@Select`). Each value is read with the column's own type and transformer, so
 * [get] returns what the entity's property would hold. Asking for a column that was not selected throws, and [contains] says which were.
 * ```
 * val rows: List<Projection<Product>> = products.findSelected(Product::name, Product::price) { where(Product::active eq true) }
 * rows.map { it[Product::name] to it[Product::price] }
 * ```
 */
class Projection<T : Any> internal constructor(private val values: Map<String, Any?>) {
    /** The value of [column], typed as the entity property. Throws when the column was not selected. */
    @Suppress("UNCHECKED_CAST")
    operator fun <V> get(column: KProperty1<T, V>): V {
        if (!values.containsKey(column.name)) throw OrmException("'${column.name}' was not selected: name it in the columns of the query")
        return values[column.name] as V
    }

    /** True when [column] was selected. */
    operator fun contains(column: KProperty1<T, *>): Boolean = values.containsKey(column.name)

    /** The selected columns, by property name. */
    fun toMap(): Map<String, Any?> = values

    override fun equals(other: Any?): Boolean = other is Projection<*> && other.values == values
    override fun hashCode(): Int = values.hashCode()
    override fun toString(): String = "Projection$values"
}

/**
 * Names the stored properties a derived query method reads when it returns a [Projection]: `@Select("name", "price") fun findByActive(active: Boolean): List<Projection<Product>>`.
 * Only the named columns are read. A `select = false` column is read when it is named here.
 */
@Target(AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.SOURCE)
annotation class Select(vararg val columns: String)
