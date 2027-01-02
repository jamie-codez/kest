package io.kest.orm

/** How a joined relation is matched to the rows of the entity: SQL's `INNER`, `LEFT`, `RIGHT` and `FULL OUTER` joins. */
enum class JoinType { INNER, LEFT, RIGHT, FULL }

/**
 * Joins a relation of the entity into a find, count or page (`find`, `findAll`, `findAllAndCount`, `findAndCount` with `columns`).
 * [where] filters the related rows and sits in the join's ON clause, so a LEFT join still keeps every parent that has no match.
 * A to-many relation gives one row per related row: the rows, the paging and the count are all over those joined rows.
 * ```
 * shelves.findAll(
 *     where = mapOf("name" to "Main"),
 *     columns = listOf("name", "boxes.label"),
 *     joins = listOf(Join("boxes", JoinType.LEFT, mapOf("label" to Like("B%")))),
 * )
 * ```
 * Joined columns are read with `relation.property` names. Sorting on a joined column and joining a many-to-many or junction-table relation are not supported.
 */
class Join(val relation: String, val type: JoinType = JoinType.LEFT, val where: Map<String, Any?> = emptyMap())

/**
 * A [Join] resolved against its entity: the relation, the join type, and [on], the condition on the related rows (null when there is none).
 * The soft-delete scope of the related table is not in [on]: the datastore adds it.
 */
class ResolvedJoin(val relation: Relation<*>, val type: JoinType, val on: Condition?)
