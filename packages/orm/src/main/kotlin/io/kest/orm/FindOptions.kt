package io.kest.orm

import io.kest.core.SortDirection

/**
 * What a read returns and how: the rows to match, their order, the paging and the relations to join (TypeORM's `FindManyOptions`). The TypeORM-style
 * reads (`find`, `findAll`, `findAndCount`, `findAllAndCount`, `findPage`) take one; with `columns` they return Projections.
 * ```
 * users.find(FindOptions(where = mapOf("active" to true), order = mapOf("name" to SortDirection.ASC), take = 20, skip = 40))
 * shelves.find(FindOptions(where = mapOf("name" to "Main"), relations = listOf(Join("boxes", JoinType.LEFT))), columns = listOf("name", "boxes.label"))
 * ```
 */
data class FindOptions(
    /** Rows matching any of these maps (TypeORM `where: [...]`): the entries of one map are ANDed, the maps are ORed. Empty means every row. */
    val where: List<Map<String, Any?>> = listOf(emptyMap()),
    /** Property name to its [SortDirection], in the order given. */
    val order: Map<String, SortDirection> = emptyMap(),
    /** The most rows to return (the page size). */
    val take: Int? = null,
    /** Rows to skip (the page offset). */
    val skip: Int? = null,
    /** The relations to join, each with its [JoinType] and an optional filter on the related rows. Only Projections join them: see the read methods with `columns`. */
    val relations: List<Join> = emptyList(),
) {
    /** One where map: the rows matching every entry of [where]. */
    constructor(
        where: Map<String, Any?>,
        order: Map<String, SortDirection> = emptyMap(),
        take: Int? = null,
        skip: Int? = null,
        relations: List<Join> = emptyList(),
    ) : this(listOf(where), order, take, skip, relations)
}
