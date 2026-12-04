package io.kest.orm.jdbc

/**
 * A raw SQL statement for a repository method, run straight through JDBC with no query translation. Like JPA's `@Query` with `nativeQuery = true`,
 * but the only form: the SQL is sent as written. SQL datastores only; a MongoDB repository throws [io.kest.orm.OrmException] when the method runs.
 *
 * Parameters are bound in two ways, and both can be mixed in one statement:
 *  - `:name` binds the parameter called `name` (or the one whose [Param] names it).
 *  - `?1`, `?2`, ... bind the parameters in declaration order, counting from 1 (Spring's positional form).
 *
 * A collection parameter expands to one placeholder per element, so `in (:ids)` works. An empty collection matches nothing.
 *
 * What the method may return:
 *  - `List<Entity>`, `Entity?`, `Entity` (throws when no row), `Optional<Entity>`: the rows as the entity. The columns are matched by name.
 *  - `List<Map<String, Any?>>`: each row as a map from column label to value, for any shape of result.
 *  - `Page<Entity>` and `Slice<Entity>`: take a [io.kest.core.Pageable] parameter. A page is counted with [countQuery], or with
 *    `SELECT COUNT(*) FROM (value)` when none is given.
 *  - `Long`, `Int`, `Double`, `String`, `Boolean` (nullable or not): the first column of the first row.
 *  - Any of the list types also takes a [io.kest.core.Pageable] or [io.kest.core.Sort]: the statement is wrapped in a sub-select and paged or ordered.
 *    Sort names are entity property names for entity results and output column names for maps.
 *
 * With [Modifying], the statement is an update or delete and the method returns the count of changed rows (`Int`, `Long` or `Unit`).
 * ```
 * @SqlQuery("select * from items where category = :category order by name")
 * fun byCategory(category: String): List<Item>
 *
 * @SqlQuery("select * from items where price >= ?1", countQuery = "select count(*) from items where price >= ?1")
 * fun atLeast(min: Long, pageable: Pageable): Page<Item>
 *
 * @Modifying @SqlQuery("update items set price = price + :amount where category = :category")
 * fun raise(category: String, @Param("amount") by: Long): Int
 * ```
 */
@Target(AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class SqlQuery(val value: String, val countQuery: String = "")

/** The method of a [Query] is an update or delete: it returns the number of changed rows (`Int`, `Long` or `Unit`). */
@Target(AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class Modifying

/** The name a parameter has in a [Query] statement, when it is not the Kotlin parameter name: `@Param("amount") by: Long` binds `:amount`. */
@Target(AnnotationTarget.VALUE_PARAMETER) @Retention(AnnotationRetention.RUNTIME)
annotation class Param(val value: String)
