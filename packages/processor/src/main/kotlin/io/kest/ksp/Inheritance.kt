package io.kest.ksp

import com.google.devtools.ksp.symbol.KSClassDeclaration
import com.google.devtools.ksp.symbol.Modifier

// Single-table inheritance. A @TableInheritance base and its @ChildEntity classes share one table and one column that names
// the class of each row. The base's metadata reads and writes whichever child a row is; each child reads and writes its own
// properties at their positions in the shared columns, and writes NULL to the columns that belong to the other children.

const val ORM_INHERITANCE = "io.kest.orm.TableInheritance"
const val ORM_CHILD = "io.kest.orm.ChildEntity"

/** The @Entity that sets a class's table and connection: its own, or for a child the one of its base. */
internal fun KSClassDeclaration.entityAnn() = annotation(ORM_ENTITY)
    ?: directSupers().firstOrNull { it.annotation(ORM_INHERITANCE) != null }?.annotation(ORM_ENTITY)

/** The classes this class extends directly. */
internal fun KSClassDeclaration.directSupers(): List<KSClassDeclaration> =
    superTypes.mapNotNull { it.resolve().declaration as? KSClassDeclaration }.toList()

/** One @ChildEntity: the kind it stores in the column, and its own metadata model. */
internal class Kid(val decl: KSClassDeclaration, val value: String, val model: EntityModel)

/** A @TableInheritance base with its children. [union] holds the shared columns in position order. */
internal class Inheritance(
    val base: KSClassDeclaration,
    val table: String,
    val kindColumn: String,
    val union: List<Col>,
    val strategy: String?,
    val kids: List<Kid>,
) {
    private val baseMeta get() = metaFqn(base)
    private val kindIndex get() = union.size

    fun generateBase(): String = buildString {
        val fqn = base.fqn
        val simple = base.simpleName.asString()
        fileHeader(base.packageName.asString())
        appendLine("object ${simple}_Entity : EntityMeta<$fqn> {")
        appendLine("    override val type = $fqn::class")
        appendLine("    override val name = ${kstr(table)}")
        appendLine("    override val columns: List<ColumnMeta> = listOf(")
        for (c in union) appendLine("        ${columnMeta(c)},")
        appendLine("        ColumnMeta(${kstr(kindColumn)}, ${kstr(kindColumn)}, ColumnType.STRING, nullable = false, update = false),")
        appendLine("    )")
        val indexed = union.filter { it.indexed && !it.unique }
        if (indexed.isNotEmpty()) {
            appendLine("    override val indexes: List<io.kest.orm.IndexMeta> = listOf(")
            for (c in indexed) appendLine("        io.kest.orm.IndexMeta(${kstr("idx_${table}_${c.column}")}, listOf(${kstr(c.property)}), false),")
            appendLine("    )")
        }
        appendLine("    override val idColumn: ColumnMeta = columns[${union.first { it.id }.index}]")
        appendLine("    override val idStrategy: IdStrategy? = ${strategy?.let { "IdStrategy.$it" } ?: "null"}")
        appendLine("    override val versionColumn: ColumnMeta? = ${union.firstOrNull { it.version }?.let { "columns[${it.index}]" } ?: "null"}")
        appendLine()
        appendLine("    override fun read(r: RowReader): $fqn = when (val kind = r.string($kindIndex)) {")
        for (k in kids) appendLine("        ${kstr(k.value)} -> ${metaFqn(k.decl)}.read(r)")
        appendLine("        else -> throw io.kest.orm.OrmException(${kstr("Unknown kind of $simple row in $table: ")} + kind)")
        appendLine("    }")
        appendLine()
        appendLine("    override fun write(e: $fqn, w: RowWriter) {")
        appendLine("        when (e) {")
        for (k in kids) appendLine("            is ${k.decl.fqn} -> ${metaFqn(k.decl)}.write(e, w)")
        appendLine("            else -> throw io.kest.orm.OrmException(${kstr("Unknown $simple class: ")} + e::class.qualifiedName)")
        appendLine("        }")
        appendLine("    }")
        appendLine()
        dispatch(simple, "with(e: $fqn, property: String, value: Any?): $fqn") { m -> "$m.with(e, property, value)" }
        dispatch(simple, "get(e: $fqn, property: String): Any?") { m -> "$m.get(e, property)" }
        dispatch(simple, "idOf(e: $fqn): Any?") { m -> "$m.idOf(e)" }
        dispatch(simple, "withId(e: $fqn, id: Any): $fqn") { m -> "$m.withId(e, id)" }
        dispatch(simple, "versionOf(e: $fqn): Long") { m -> "$m.versionOf(e)" }
        dispatch(simple, "withVersion(e: $fqn, v: Long): $fqn") { m -> "$m.withVersion(e, v)" }
        appendLine("    override val kindColumn: io.kest.orm.ColumnMeta get() = columns[$kindIndex]")
        appendLine("    override fun subtypeOf(kind: String): io.kest.orm.EntityMeta<*>? = when (kind) {")
        for (k in kids) appendLine("        ${kstr(k.value)} -> ${metaFqn(k.decl)}")
        appendLine("        else -> null")
        appendLine("    }")
        appendLine("    override fun storedOf(value: Any?, property: String): Any? = when (property) {")
        for (u in union) {
            val owners = kids.mapNotNull { k -> k.model.cols.firstOrNull { it.property == u.property && it.toDb != null }?.let { k to it } }
            if (owners.isEmpty()) continue
            // a shared column converted differently by its subtypes has no one stored form for the cursor: refused, not guessed
            if (owners.map { (_, c) -> c.toDb!!("v") }.distinct().size > 1)
                appendLine("        ${kstr(u.property)} -> throw io.kest.orm.OrmException(${kstr("cursor paging on '${u.property}': the subtypes convert it differently")})")
            else appendLine("        ${kstr(u.property)} -> ${metaFqn(owners.first().first.decl)}.storedOf(value, property)")
        }
        appendLine("        else -> value")
        appendLine("    }")
        appendLine("}")
    }

    /** One `override fun` that hands the call to the child whose class [e] is. */
    private fun StringBuilder.dispatch(simple: String, signature: String, call: (String) -> String) {
        appendLine("    override fun $signature = when (e) {")
        for (k in kids) appendLine("        is ${k.decl.fqn} -> ${call(metaFqn(k.decl))}")
        appendLine("        else -> throw io.kest.orm.OrmException(${kstr("Unknown $simple class: ")} + e::class.qualifiedName)")
        appendLine("    }")
        appendLine()
    }

    fun generateChild(k: Kid): String = k.model.generateChild(baseMeta, union, kindIndex, k.value)

    companion object {
        /**
         * The base and its children, or null after reporting why they cannot be generated. [children] are the @ChildEntity
         * classes that directly extend [base].
         */
        fun of(base: KSClassDeclaration, children: List<KSClassDeclaration>, fail: (String) -> Unit): Inheritance? {
            val entity = base.entityAnn() ?: run { fail("${base.fqn} has @TableInheritance, so it needs @Entity (its table)"); return null }
            if (Modifier.ABSTRACT !in base.modifiers && Modifier.SEALED !in base.modifiers) { fail("${base.fqn}: @TableInheritance goes on an abstract or sealed class"); return null }
            if (base.shape() != Shape.KOTLIN) { fail("${base.fqn}: @TableInheritance is supported on Kotlin classes only"); return null }
            if (children.isEmpty()) { fail("${base.fqn} has @TableInheritance, but no @ChildEntity class extends it (children must be in the same module)"); return null }
            val kindColumn = base.annotation(ORM_INHERITANCE)!!.string("column").ifBlank { "dtype" }
            val table = entity.string("value").ifBlank { snake(base.simpleName.asString()) }
            var ok = true
            val kids = ArrayList<Kid>()
            for (c in children) {
                if (c.annotation(ORM_ENTITY) != null) { fail("${c.fqn} is a @ChildEntity, so it must not also be @Entity: it shares the table of ${base.fqn}"); ok = false; continue }
                if (Modifier.DATA !in c.modifiers) { fail("${c.fqn}: a @ChildEntity must be a data class"); ok = false; continue }
                val model = EntityModel.of(c, fail) ?: run { ok = false; null } ?: continue
                if (model.rels.isNotEmpty()) { fail("${c.fqn}: relations are not supported on a @ChildEntity yet"); ok = false; continue }
                if (model.indexes.isNotEmpty()) { fail("${c.fqn}: @Index is not supported on a @ChildEntity yet (put @Column(index = true) on the column)"); ok = false; continue }
                val value = c.annotation(ORM_CHILD)!!.string("value").ifBlank { c.simpleName.asString() }
                if (kids.any { it.value == value }) { fail("Two @ChildEntity classes of ${base.fqn} store the kind '$value'"); ok = false; continue }
                kids += Kid(c, value, model)
            }
            if (!ok || kids.isEmpty()) return null

            val byProperty = LinkedHashMap<String, Col>()
            for (k in kids) for (c in k.model.cols) {
                val first = byProperty[c.property]
                if (first == null) byProperty[c.property] = c
                else if (first.column != c.column || first.type != c.type) {
                    fail("${base.fqn}: '${c.property}' is stored as ${first.column} (${first.type}) by one child and as ${c.column} (${c.type}) by another"); ok = false
                }
            }
            if (byProperty.containsKey(kindColumn) || byProperty.values.any { it.column == kindColumn }) {
                fail("${base.fqn}: the kind column '$kindColumn' clashes with a stored property of a child"); ok = false
            }
            val union = byProperty.values.mapIndexed { i, first ->
                val everywhere = kids.all { k -> k.model.cols.any { it.property == first.property } }
                val nullable = !everywhere || kids.any { k -> k.model.cols.any { it.property == first.property && it.nullable } }
                first.copy(index = i, nullable = nullable)
            }
            val idProperty = kids.first().model.idCol.property
            if (kids.any { it.model.idCol.property != idProperty }) { fail("${base.fqn}: every @ChildEntity needs the same @Id property"); ok = false }
            if (kids.any { it.model.strategy != kids.first().model.strategy }) { fail("${base.fqn}: the @ChildEntity classes must agree on @Generated"); ok = false }
            if (kids.any { it.model.versionCol?.property != kids.first().model.versionCol?.property }) { fail("${base.fqn}: the @ChildEntity classes must agree on @Version"); ok = false }
            if (!ok) return null
            return Inheritance(base, table, kindColumn, union, kids.first().model.strategy, kids)
        }
    }
}
