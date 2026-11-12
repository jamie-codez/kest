package io.kest.orm

/**
 * Explicit relation loading. Kest has no lazy loading and no hidden queries: you decide when related rows are fetched, and these helpers
 * fetch them for MANY parents in ONE query (no N+1). Pair them with derived queries such as `findByOwnerIdIn(ids)`:
 * ```
 * val owners = owners.findAll()
 * val pets = Relations.oneToMany(owners, { it.id!! }, { ids -> pets.findByOwnerIdIn(ids) }, { it.ownerId })   // Map<Owner, List<Pet>>
 * ```
 * Works the same on SQL and MongoDB, and across connections (the parent and child repositories may live in different databases).
 */
object Relations {
    /** One parent, many children (a foreign key on the child). Parents without children map to an empty list. */
    @JvmStatic
    fun <P : Any, C : Any, K : Any> oneToMany(parents: Collection<P>, parentKey: (P) -> K, loadChildren: (List<K>) -> List<C>, childKey: (C) -> K): Map<P, List<C>> {
        if (parents.isEmpty()) return emptyMap()
        val byKey = loadChildren(parents.map(parentKey).distinct()).groupBy(childKey)
        return parents.associateWith { byKey[parentKey(it)] ?: emptyList() }
    }

    /** Many children, one parent (a foreign key on the child). A null or dangling key maps to null. */
    @JvmStatic
    fun <C : Any, P : Any, K : Any> manyToOne(children: Collection<C>, foreignKey: (C) -> K?, loadParents: (List<K>) -> List<P>, parentKey: (P) -> K): Map<C, P?> {
        if (children.isEmpty()) return emptyMap()
        val ids = children.mapNotNull(foreignKey).distinct()
        val byKey = if (ids.isEmpty()) emptyMap() else loadParents(ids).associateBy(parentKey)
        return children.associateWith { c -> foreignKey(c)?.let { byKey[it] } }
    }

    /** Many to many through a join entity [J]: two queries (join rows, then the far side), however many parents. */
    @JvmStatic
    fun <P : Any, J : Any, C : Any, K : Any, L : Any> manyToMany(
        parents: Collection<P>, parentKey: (P) -> K,
        loadJoins: (List<K>) -> List<J>, joinParentKey: (J) -> K, joinChildKey: (J) -> L,
        loadChildren: (List<L>) -> List<C>, childKey: (C) -> L,
    ): Map<P, List<C>> {
        if (parents.isEmpty()) return emptyMap()
        val joins = loadJoins(parents.map(parentKey).distinct())
        val children = if (joins.isEmpty()) emptyMap() else loadChildren(joins.map(joinChildKey).distinct()).associateBy(childKey)
        val byParent = joins.groupBy(joinParentKey)
        return parents.associateWith { p -> byParent[parentKey(p)].orEmpty().mapNotNull { children[joinChildKey(it)] } }
    }
}
