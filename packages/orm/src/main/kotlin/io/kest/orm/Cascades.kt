package io.kest.orm

/**
 * Saving and deleting along relations declared with `cascade = [...]`, and keeping junction-table links in step.
 * Recursive: a child that cascades to its own children carries them along. Everything here runs inside one transaction when the
 * entities share the parent's database (the repository opens it).
 */
internal object Cascades {
    /** Insert when new, version-checked update when the entity has a @Version, otherwise one-statement upsert. */
    fun <T : Any> saveOne(store: Datastore, meta: EntityMeta<T>, e: T): T {
        val isNew = meta.isNew(e)
        val stamped = Soft.stamp(meta, e, isNew)
        return when {
            isNew -> store.insert(meta, stamped)
            meta.versionColumn != null -> store.update(meta, stamped)
            // a child of a table inheritance never upserts over a row of another kind: that row is a key clash, not an update
            meta.discriminator != null -> if (ownsRow(store, meta, meta.idOf(e))) store.update(meta, stamped) else store.insert(meta, stamped)
            else -> store.upsert(meta, stamped)
        }
    }

    /** Whether [store] holds a row with [id] that [meta] owns (soft-deleted rows included). */
    private fun <T : Any> ownsRow(store: Datastore, meta: EntityMeta<T>, id: Any?): Boolean {
        val (q, a) = Soft.scoped(meta, Query(Cmp(meta.idColumn.property, Op.EQ, 0)), arrayOf(id), live = false)
        return store.count(meta, q, a) > 0
    }

    /** The entities in a relation property, whether it holds a list, a set or one entity; null when the property is not loaded. */
    private fun valuesOf(v: Any?): List<Any>? = when (v) { null -> null; is Collection<*> -> v.filterNotNull(); else -> listOf(v) }

    @Suppress("UNCHECKED_CAST")
    fun <T : Any> save(store: Datastore, meta: EntityMeta<T>, entity: T, storeFor: (String) -> Datastore): T {
        var current = entity
        // 1. a parent that this entity points to must exist first, and its key goes into our foreign key
        for (rel in meta.relations.values) {
            if (!rel.ownsKey || rel.junction != null || Cascade.PERSIST !in rel.cascade) continue
            val parent = rel.get(current) ?: continue
            val target = rel.target as EntityMeta<Any>
            val saved = save(storeFor(rel.connection).also { it.register(target) }, target, parent, storeFor)
            current = rel.set(meta.with(current, rel.key, target.idOf(saved)), saved)
        }
        var saved = saveOne(store, meta, current)
        val parentId = meta.idOf(saved)!!
        for (rel in meta.relations.values) {
            if (Cascade.PERSIST !in rel.cascade) continue
            val values = valuesOf(rel.get(entity)) ?: continue                // not loaded: nothing to persist
            val target = rel.target as EntityMeta<Any>
            val targetStore = storeFor(rel.connection).also { it.register(target) }
            val j = rel.junction
            when {
                j != null -> {
                    val children = values.map { save(targetStore, target, it, storeFor) }
                    syncLinks(storeFor, meta, rel, j, parentId, children.map { target.idOf(it)!! })
                    saved = rel.set(saved, if (rel.single) children.firstOrNull() else children)
                }
                rel.inverse -> {
                    val children = values.map { c -> save(targetStore, target, target.with(c, rel.key, parentId), storeFor) }
                    if (rel.orphanRemoval) {
                        val keep = children.map { target.idOf(it)!! }
                        targetStore.delete(target, Query(And(listOf(Cmp(rel.key, Op.EQ, 0), Cmp(target.idColumn.property, Op.NOT_IN, 1)))), arrayOf(parentId, keep))
                    }
                    saved = rel.set(saved, if (rel.single) children.firstOrNull() else children)
                }
                else -> {}
            }
        }
        return saved
    }

    @Suppress("UNCHECKED_CAST")
    fun <T : Any> delete(store: Datastore, meta: EntityMeta<T>, id: Any, storeFor: (String) -> Datastore): Boolean {
        for (rel in meta.relations.values) {
            val target = rel.target as EntityMeta<Any>
            val j = rel.junction
            if (j != null) {
                val lm = j.meta(meta, target) as EntityMeta<Any>
                val linkStore = storeFor(j.connection).also { it.register(lm) }
                if (Cascade.REMOVE in rel.cascade) {
                    val targetStore = storeFor(rel.connection).also { it.register(target) }
                    (linkStore.find(lm, Query(Cmp("parent", Op.EQ, 0)), arrayOf(id)) as List<JunctionRow>).forEach { delete(targetStore, target, it.child, storeFor) }
                }
                linkStore.delete(lm, Query(Cmp("parent", Op.EQ, 0)), arrayOf(id))      // the links of a deleted entity always go
                continue
            }
            if (Cascade.REMOVE !in rel.cascade || !rel.inverse) continue
            val targetStore = storeFor(rel.connection).also { it.register(target) }
            val byParent = Query(Cmp(rel.key, Op.EQ, 0))
            if (target.relations.values.none { Cascade.REMOVE in it.cascade || it.junction != null }) targetStore.delete(target, byParent, arrayOf(id))     // leaf: one statement
            else targetStore.find(target, byParent, arrayOf(id)).forEach { delete(targetStore, target, target.idOf(it)!!, storeFor) }
        }
        return Soft.scoped(meta, Query(Cmp(meta.idColumn.property, Op.EQ, 0)), arrayOf(id), live = false).let { (q, a) -> store.delete(meta, q, a) } > 0
    }

    // ---- junction links ----

    /** Makes the stored links of [parentId] exactly [childIds]: removed ones deleted first (a unique end may need the room), new ones inserted. */
    @Suppress("UNCHECKED_CAST")
    fun <T : Any> syncLinks(storeFor: (String) -> Datastore, meta: EntityMeta<T>, rel: Relation<T>, j: Junction, parentId: Any, childIds: List<Any>) {
        val target = rel.target as EntityMeta<Any>
        val lm = j.meta(meta, target) as EntityMeta<Any>
        val linkStore = storeFor(j.connection).also { it.register(lm) }
        val existing = linkStore.find(lm, Query(Cmp("parent", Op.EQ, 0)), arrayOf(parentId)) as List<JunctionRow>
        val want = childIds.map { it.toString() }.toSet()
        val have = existing.map { it.child.toString() }.toSet()
        val gone = existing.filter { it.child.toString() !in want }
        if (gone.isNotEmpty()) linkStore.delete(lm, Query(And(listOf(Cmp("parent", Op.EQ, 0), Cmp("child", Op.IN, 1)))), arrayOf(parentId, gone.map { it.child }))
        val incoming = childIds.filter { it.toString() !in have }.distinctBy { it.toString() }
        // one to one: a target linked to another owner moves to this one (its unique child column needs the room)
        if (j.unique == LinkLimit.BOTH && incoming.isNotEmpty()) linkStore.delete(lm, Query(Cmp("child", Op.IN, 0)), arrayOf(incoming))
        incoming.forEach { linkStore.insert(lm, JunctionRow(null, parentId, it)) }
    }

    @Suppress("UNCHECKED_CAST")
    fun <T : Any> link(storeFor: (String) -> Datastore, meta: EntityMeta<T>, rel: Relation<T>, parentId: Any, childIds: List<Any>) {
        val j = rel.junction ?: throw OrmException("'${rel.name}' is not a junction-table relation (@JoinTable), so there is nothing to link")
        val target = rel.target as EntityMeta<Any>
        val lm = j.meta(meta, target) as EntityMeta<Any>
        val linkStore = storeFor(j.connection).also { it.register(lm) }
        val ids = childIds.distinctBy { it.toString() }
        if (j.unique == LinkLimit.BOTH && ids.size > 1) throw OrmException("'${rel.name}' is one to one: link one id, not ${ids.size}")
        linkStore.transaction {
            when (j.unique) {
                LinkLimit.PARENT -> {                      // many to one: linking replaces the one link
                    linkStore.delete(lm, Query(Cmp("parent", Op.EQ, 0)), arrayOf(parentId))
                    ids.forEach { linkStore.insert(lm, JunctionRow(null, parentId, it)) }
                }
                LinkLimit.BOTH -> {                        // one to one: linking replaces the owner's link and takes the target from its other owner
                    linkStore.delete(lm, Query(Cmp("parent", Op.EQ, 0)), arrayOf(parentId))
                    if (ids.isNotEmpty()) linkStore.delete(lm, Query(Cmp("child", Op.IN, 0)), arrayOf(ids))
                    ids.forEach { linkStore.insert(lm, JunctionRow(null, parentId, it)) }
                }
                else -> {
                    val have = (linkStore.find(lm, Query(Cmp("parent", Op.EQ, 0)), arrayOf(parentId)) as List<JunctionRow>).map { it.child.toString() }.toSet()
                    ids.filter { it.toString() !in have }.forEach { linkStore.insert(lm, JunctionRow(null, parentId, it)) }
                }
            }
        }
    }

    @Suppress("UNCHECKED_CAST")
    fun <T : Any> unlink(storeFor: (String) -> Datastore, meta: EntityMeta<T>, rel: Relation<T>, parentId: Any, childIds: List<Any>): Long {
        val j = rel.junction ?: throw OrmException("'${rel.name}' is not a junction-table relation (@JoinTable)")
        val lm = j.meta(meta, rel.target) as EntityMeta<Any>
        val linkStore = storeFor(j.connection).also { it.register(lm) }
        return if (childIds.isEmpty()) linkStore.delete(lm, Query(Cmp("parent", Op.EQ, 0)), arrayOf(parentId))
        else linkStore.delete(lm, Query(And(listOf(Cmp("parent", Op.EQ, 0), Cmp("child", Op.IN, 1)))), arrayOf(parentId, childIds))
    }
}
