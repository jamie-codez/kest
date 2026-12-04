package io.kest.orm

enum class RelationKind { ONE_TO_MANY, MANY_TO_ONE, MANY_TO_MANY, ONE_TO_ONE }

/**
 * One declared relation of entity [T], emitted by the processor. [set] returns a copy of the entity with the loaded value filled in
 * (a List for to-many, the entity or null for to-one).
 */
class Relation<T : Any>(
    val name: String,
    val kind: RelationKind,
    val target: EntityMeta<*>,
    /** Connection the target lives on; empty means the same as the repository that loads it. */
    val connection: String,
    /**
     * The foreign-key property: the target's for ONE_TO_MANY and ONE_TO_ONE with mappedBy; this entity's for MANY_TO_ONE and ONE_TO_ONE with
     * joinColumn. Unused for MANY_TO_MANY and for relations kept in a junction table.
     */
    val key: String,
    val through: EntityMeta<*>? = null,
    val throughConnection: String = "",
    val joinParent: String? = null,
    val joinChild: String? = null,
    val cascade: Set<Cascade> = emptySet(),
    /** Set when the links live in a junction table Kest manages (`@JoinTable`). */
    val junction: Junction? = null,
    /** Saving the parent deletes the stored children that are no longer in the loaded list. */
    val orphanRemoval: Boolean = false,
    /** True when this entity's own [key] property holds the link: MANY_TO_ONE, and ONE_TO_ONE with a joinColumn. */
    val ownsKey: Boolean = kind == RelationKind.MANY_TO_ONE,
    /** The relation's current value on an entity, or null when it has not been loaded (an uninitialised `Lazy`). */
    val get: (T) -> Any? = { null },
    /** True when the property is a `Lazy`: repositories attach a loader to every entity they read. */
    val lazy: Boolean = false,
    val setLazy: ((T, () -> Any?) -> T)? = null,
    val set: (T, Any?) -> T,
) {
    /** One value rather than a list: MANY_TO_ONE and ONE_TO_ONE. */
    val single: Boolean get() = kind == RelationKind.MANY_TO_ONE || kind == RelationKind.ONE_TO_ONE

    /** The link is a column on the target ([key] names it): ONE_TO_MANY, and ONE_TO_ONE with mappedBy. */
    val inverse: Boolean get() = !ownsKey && (kind == RelationKind.ONE_TO_MANY || kind == RelationKind.ONE_TO_ONE)
}

/**
 * Loads relations for many entities at once: ONE query per relation level, however many parents (no N+1), through the same [Datastore]
 * API on SQL and MongoDB, and across databases when a relation names another connection. `"pets.toys"` loads the pets, then their toys.
 */
internal object RelationLoader {
    private fun k(v: Any?) = v?.toString()

    @Suppress("UNCHECKED_CAST")
    fun <T : Any> load(meta: EntityMeta<T>, parents: List<T>, paths: List<String>, storeFor: (String) -> Datastore): List<T> {
        if (parents.isEmpty() || paths.isEmpty()) return parents
        var current = parents
        for ((segment, subpaths) in paths.groupBy { it.substringBefore('.') }.mapValues { (_, v) -> v.map { it.substringAfter('.', "") }.filter { it.isNotEmpty() } }) {
            val rel = meta.relations[segment] ?: throw OrmException("${meta.type.simpleName} has no relation '$segment'. Declared: ${meta.relations.keys.ifEmpty { setOf("none") }.joinToString()}")
            current = loadOne(meta, current, rel, subpaths, storeFor)
        }
        return current
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T : Any> loadOne(meta: EntityMeta<T>, parents: List<T>, rel: Relation<T>, nested: List<String>, storeFor: (String) -> Datastore): List<T> {
        val target = rel.target as EntityMeta<Any>
        val targetStore = storeFor(rel.connection).also { it.register(target) }
        val parentIds = parents.map { meta.idOf(it)!! }.distinct()
        fun loadNested(rows: List<Any>): List<Any> = load(target, rows, nested, storeFor)
        fun byIds(ids: List<Any>): List<Any> =
            if (ids.isEmpty()) emptyList() else loadNested(Soft.scoped(target, Query(Cmp(target.idColumn.property, Op.IN, 0)), arrayOf(ids)).let { (q, a) -> targetStore.find(target, q, a) })

        val j = rel.junction
        if (j != null) {
            val lm = j.meta(meta, target) as EntityMeta<Any>
            val linkStore = storeFor(j.connection).also { it.register(lm) }
            val links = linkStore.find(lm, Query(Cmp("parent", Op.IN, 0)), arrayOf(parentIds)) as List<JunctionRow>
            val far = byIds(links.map { it.child }.distinct()).associateBy { k(target.idOf(it)) }
            val byParent = links.groupBy { k(it.parent) }
            return parents.map { p ->
                val kids = byParent[k(meta.idOf(p))].orEmpty().mapNotNull { far[k(it.child)] }
                rel.set(p, if (rel.single) kids.firstOrNull() else kids)
            }
        }
        return when {
            rel.inverse -> {                  // the target holds the key: one to many, or one to one with mappedBy
                val children = loadNested(Soft.scoped(target, Query(Cmp(rel.key, Op.IN, 0)), arrayOf(parentIds)).let { (q, a) -> targetStore.find(target, q, a) })
                val byParent = children.groupBy { k(target.get(it, rel.key)) }
                parents.map { p -> val kids = byParent[k(meta.idOf(p))].orEmpty(); rel.set(p, if (rel.single) kids.firstOrNull() else kids) }
            }
            rel.kind == RelationKind.MANY_TO_MANY -> {
                val through = rel.through as EntityMeta<Any>
                val joinStore = storeFor(rel.throughConnection).also { it.register(through) }
                val joins = joinStore.find(through, Query(Cmp(rel.joinParent!!, Op.IN, 0)), arrayOf(parentIds))
                val far = byIds(joins.mapNotNull { through.get(it, rel.joinChild!!) }.distinct()).associateBy { k(target.idOf(it)) }
                val byParent = joins.groupBy { k(through.get(it, rel.joinParent)) }
                parents.map { p -> rel.set(p, byParent[k(meta.idOf(p))].orEmpty().mapNotNull { j -> far[k(through.get(j, rel.joinChild!!))] }) }
            }
            else -> {                         // this entity holds the key: many to one, or one to one with a joinColumn
                val found = byIds(parents.mapNotNull { meta.get(it, rel.key) }.distinct()).associateBy { k(target.idOf(it)) }
                parents.map { p -> rel.set(p, meta.get(p, rel.key)?.let { found[k(it)] }) }
            }
        }
    }
}
