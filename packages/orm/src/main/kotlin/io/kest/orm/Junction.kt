package io.kest.orm

import kotlin.reflect.KClass

/** One row of a junction table: a link between an owner's id and a target's id. */
class JunctionRow(val id: String?, val parent: Any, val child: Any)

/**
 * Which end of a junction may appear only once: one-to-many (the child), many-to-one (the owner), both for one-to-one, none for
 * many-to-many.
 */
enum class LinkLimit { NONE, PARENT, CHILD, BOTH }

/**
 * A junction table Kest manages for a relation declared with `@JoinTable`. The table is described by an entity of its own ([meta]), built when first needed from the
 * owner's and the target's id types, so the datastores store it like any other entity (SQL and MongoDB alike).
 */
class Junction(
    val table: String,
    val parentColumn: String,
    val childColumn: String,
    val unique: LinkLimit,
    /** Connection the table lives on; empty means the owner's. */
    val connection: String = "",
) {
    private var cached: JunctionMeta? = null

    @Synchronized fun meta(owner: EntityMeta<*>, target: EntityMeta<*>): JunctionMeta =
        cached ?: JunctionMeta(this, owner.idColumn.type, target.idColumn.type).also { cached = it }
}

/** The entity description of a junction table. Columns: `id` (generated), the parent id, the child id. */
class JunctionMeta internal constructor(private val j: Junction, parentType: ColumnType, childType: ColumnType) : EntityMeta<JunctionRow> {
    override val type: KClass<JunctionRow> = JunctionRow::class
    override val name: String = j.table
    override val columns: List<ColumnMeta> = listOf(
        ColumnMeta("id", "id", ColumnType.STRING, nullable = false, id = true, length = 36),
        ColumnMeta(j.parentColumn, "parent", parentType, nullable = false, unique = j.unique == LinkLimit.PARENT || j.unique == LinkLimit.BOTH, length = if (parentType == ColumnType.STRING) 64 else 0),
        ColumnMeta(j.childColumn, "child", childType, nullable = false, unique = j.unique == LinkLimit.CHILD || j.unique == LinkLimit.BOTH, length = if (childType == ColumnType.STRING) 64 else 0),
    )
    override val idColumn: ColumnMeta = columns[0]
    override val idStrategy: IdStrategy = IdStrategy.OBJECT_ID
    override val versionColumn: ColumnMeta? = null
    override val indexes: List<IndexMeta> = listOf(
        IndexMeta("uq_${j.table}_link", listOf("parent", "child"), unique = true),
        IndexMeta("idx_${j.table}_${j.childColumn}", listOf("child"), unique = false),
    )

    private fun readAny(r: RowReader, i: Int, t: ColumnType): Any = when (t) {
        ColumnType.STRING, ColumnType.ENUM -> r.string(i)
        ColumnType.INT -> r.int(i); ColumnType.LONG -> r.long(i); ColumnType.SHORT -> r.short(i)
        ColumnType.UUID -> r.uuid(i)
        else -> throw OrmException("A ${t.name} key cannot be used in a junction table")
    }
    private fun writeAny(w: RowWriter, i: Int, t: ColumnType, v: Any) = when (t) {
        ColumnType.STRING, ColumnType.ENUM -> w.string(i, v.toString())
        ColumnType.INT -> w.int(i, (v as Number).toInt()); ColumnType.LONG -> w.long(i, (v as Number).toLong()); ColumnType.SHORT -> w.short(i, (v as Number).toShort())
        ColumnType.UUID -> w.uuid(i, v as java.util.UUID)
        else -> throw OrmException("A ${t.name} key cannot be used in a junction table")
    }

    override fun read(r: RowReader) = JunctionRow(r.string(0), readAny(r, 1, columns[1].type), readAny(r, 2, columns[2].type))
    override fun write(e: JunctionRow, w: RowWriter) { w.string(0, e.id!!); writeAny(w, 1, columns[1].type, e.parent); writeAny(w, 2, columns[2].type, e.child) }
    override fun idOf(e: JunctionRow): Any? = e.id
    override fun withId(e: JunctionRow, id: Any) = JunctionRow(id.toString(), e.parent, e.child)
    override fun versionOf(e: JunctionRow) = 0L
    override fun withVersion(e: JunctionRow, v: Long) = e
    override fun get(e: JunctionRow, property: String): Any? = when (property) { "id" -> e.id; "parent" -> e.parent; "child" -> e.child; else -> throw OrmException("A junction row has no property '$property'") }
    override fun with(e: JunctionRow, property: String, value: Any?): JunctionRow = when (property) {
        "id" -> JunctionRow(value as String?, e.parent, e.child); "parent" -> JunctionRow(e.id, value!!, e.child); "child" -> JunctionRow(e.id, e.parent, value!!)
        else -> throw OrmException("A junction row has no property '$property'")
    }
}
