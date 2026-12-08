package io.kest.orm

/**
 * Turns conditions on a related entity (`findByPlayersName`, `findByTeamLeagueName`) into conditions on this entity's own columns, by looking up the
 * matching related rows first. Used where the datastore cannot join by itself: another database, more than one hop, MongoDB.
 * One extra query per relation hop, each answered by the related entity's own datastore.
 */
internal object RelationFilters {
    fun hasPaths(q: Query): Boolean = q.cached("relation-paths") { containsPath(q.where) }

    private fun containsPath(c: Condition?): Boolean = when (c) {
        null -> false
        is Cmp -> '.' in c.property
        is And -> c.parts.any(::containsPath)
        is Or -> c.parts.any(::containsPath)
        is Not -> containsPath(c.inner)
        is Match -> true
    }

    /** The query and arguments to run on [store] for [query]: unchanged when nothing needs resolving. */
    fun <T : Any> resolve(meta: EntityMeta<T>, store: Datastore, query: Query, args: Array<Any?>, storeFor: (String) -> Datastore): Pair<Query, Array<Any?>> {
        if (!hasPaths(query)) return query to args
        val extra = ArrayList<Any?>(args.toList())
        val where = query.where?.let { rewrite(it, meta, store, args, extra, storeFor) }
        return Query(where, query.order, query.limit, query.offset, lock = query.lock, select = query.select) to extra.toTypedArray()
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T : Any> rewrite(c: Condition, meta: EntityMeta<T>, store: Datastore, args: Array<Any?>, extra: MutableList<Any?>, storeFor: (String) -> Datastore): Condition = when (c) {
        is And -> And(c.parts.map { rewrite(it, meta, store, args, extra, storeFor) })
        is Or -> Or(c.parts.map { rewrite(it, meta, store, args, extra, storeFor) })
        is Not -> Not(rewrite(c.inner, meta, store, args, extra, storeFor))
        is Cmp -> if ('.' !in c.property) c else {
            val (relName, rest) = c.property.split('.', limit = 2)
            val rel = meta.relations[relName] as? Relation<T> ?: throw OrmException("${meta.type.simpleName} has no relation '$relName'")
            val native = '.' !in rest && store.supportsRelationFilter(meta, rel)
            if (native) c else relatedIds(meta, rel, Cmp(rest, c.op, c.arg), args, extra, storeFor)
        }
        is Match -> {
            val rel = meta.relations[c.relation] as? Relation<T> ?: throw OrmException("${meta.type.simpleName} has no relation '${c.relation}'")
            if (store.supportsRelationFilter(meta, rel)) c else relatedIds(meta, rel, c.inner, args, extra, storeFor)
        }
    }

    /** The owners that have a related row satisfying [inner], as an IN condition on this entity's own property. */
    private fun <T : Any> relatedIds(meta: EntityMeta<T>, rel: Relation<T>, inner: Condition, args: Array<Any?>, extra: MutableList<Any?>, storeFor: (String) -> Datastore): Condition {
        val target = rel.target as EntityMeta<Any>
        val targetStore = storeFor(rel.connection).also { it.register(target) }
        // rows of the related entity that satisfy the condition (which may itself cross another relation)
        val (tq, targs) = resolve(target, targetStore, Query(inner), args, storeFor)
        val matches = targetStore.find(target, tq, targs)
        val ids = ownerIds(meta, rel, matches, storeFor)
        extra.add(ids)
        return Cmp(ownerProperty(meta, rel), Op.IN, extra.lastIndex)
    }

    /** Which property of the owner the ids found through the relation are compared with. */
    private fun ownerProperty(meta: EntityMeta<*>, rel: Relation<*>): String =
        if (rel.ownsKey && rel.junction == null) rel.key else meta.idColumn.property

    @Suppress("UNCHECKED_CAST")
    private fun <T : Any> ownerIds(meta: EntityMeta<T>, rel: Relation<T>, matches: List<Any>, storeFor: (String) -> Datastore): List<Any> {
        val target = rel.target as EntityMeta<Any>
        if (matches.isEmpty()) return emptyList()
        val matchIds = matches.map { target.idOf(it)!! }
        rel.junction?.let { j ->
            val lm = j.meta(meta, target) as EntityMeta<Any>
            val ls = storeFor(j.connection).also { it.register(lm) }
            return (ls.find(lm, Query(Cmp("child", Op.IN, 0)), arrayOf(matchIds)) as List<JunctionRow>).map { it.parent }.distinct()
        }
        return when {
            rel.inverse -> matches.mapNotNull { target.get(it, rel.key) }.distinct()      // the target holds the key
            rel.kind == RelationKind.MANY_TO_MANY -> {
                val through = rel.through as EntityMeta<Any>
                val ts = storeFor(rel.throughConnection).also { it.register(through) }
                ts.find(through, Query(Cmp(rel.joinChild!!, Op.IN, 0)), arrayOf(matchIds)).mapNotNull { through.get(it, rel.joinParent!!) }.distinct()
            }
            else -> matchIds                                                             // this entity holds the key
        }
    }
}
