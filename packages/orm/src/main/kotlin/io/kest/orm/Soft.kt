package io.kest.orm

import java.time.Instant
import java.time.LocalDateTime
import java.time.temporal.ChronoUnit

/** Created/updated stamps and the soft-delete filter, shared by repositories, cascades and relation loading. */
internal object Soft {
    private fun now(c: ColumnMeta): Any = if (c.type == ColumnType.LOCAL_DATE_TIME) LocalDateTime.now().truncatedTo(ChronoUnit.MILLIS) else Instant.now().truncatedTo(ChronoUnit.MILLIS)

    /** [e] with its create (when [isNew]) and update stamps set to now. */
    fun <T : Any> stamp(meta: EntityMeta<T>, e: T, isNew: Boolean): T {
        var out = e
        for (c in meta.columns) if (c.updateDate || (c.createDate && isNew)) out = meta.with(out, c.property, now(c))
        return out
    }

    fun <T : Any> deleted(meta: EntityMeta<T>, e: T, restore: Boolean): T = meta.deleteColumn?.let { c -> meta.with(e, c.property, if (restore) null else now(c)) } ?: e

    /** [q] restricted to rows that are not soft-deleted (unchanged for entities without a `@DeleteDate`). */
    fun scope(meta: EntityMeta<*>, q: Query): Query {
        val d = meta.deleteColumn ?: return q
        return q.cached("soft-scope") {
            val alive = Cmp(d.property, Op.IS_NULL)
            Query(if (q.where == null) alive else And(listOf(q.where, alive)), q.order, q.limit, q.offset)
        }
    }
}
