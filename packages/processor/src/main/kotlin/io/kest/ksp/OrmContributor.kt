package io.kest.ksp

import com.google.devtools.ksp.getAllSuperTypes
import com.google.devtools.ksp.getDeclaredFunctions
import com.google.devtools.ksp.getDeclaredProperties
import com.google.devtools.ksp.processing.Dependencies
import com.google.devtools.ksp.processing.Resolver
import com.google.devtools.ksp.symbol.ClassKind
import com.google.devtools.ksp.symbol.KSClassDeclaration
import com.google.devtools.ksp.symbol.KSFunctionDeclaration
import com.google.devtools.ksp.symbol.KSType

const val ORM_ENTITY = "io.kest.orm.Entity"
const val ORM_REPOSITORY = "io.kest.orm.Repository"
private const val ORM_ID = "io.kest.orm.Id"
private const val ORM_COLUMN = "io.kest.orm.Column"
private const val ORM_GENERATED = "io.kest.orm.Generated"
private const val ORM_VERSION = "io.kest.orm.Version"
private const val ORM_UNIQUE = "io.kest.orm.Unique"
private const val ORM_INDEX = "io.kest.orm.Index"
private const val ORM_CREATE_DATE = "io.kest.orm.CreateDate"
private const val ORM_UPDATE_DATE = "io.kest.orm.UpdateDate"
private const val ORM_DELETE_DATE = "io.kest.orm.DeleteDate"
private const val ORM_JOIN_TABLE = "io.kest.orm.JoinTable"
private const val ORM_ONE_TO_MANY = "io.kest.orm.OneToMany"
private const val ORM_MANY_TO_ONE = "io.kest.orm.ManyToOne"
private const val ORM_MANY_TO_MANY = "io.kest.orm.ManyToMany"
private const val ORM_ONE_TO_ONE = "io.kest.orm.OneToOne"
private const val ORM_NATIVE = "io.kest.orm.NativeQuery"
private const val ORM_SQL_QUERY = "io.kest.orm.jdbc.SqlQuery"
private const val ORM_MODIFYING = "io.kest.orm.jdbc.Modifying"
internal const val ORM_PARAM = "io.kest.orm.jdbc.Param"
private const val ORM_QUERY_CACHE = "io.kest.orm.QueryCache"
private const val ORM_SELECT = "io.kest.orm.Select"
private const val CRUD = "io.kest.orm.CrudRepository"

/**
 * io.kest.orm: for every `@Entity` data class emits `<Name>_Entity` (column metadata plus reflection-free row read/write),
 * and for every `@Repository` interface emits `<Name>_Impl` with derived queries (`findByEmailAndActive`) translated now,
 * not at runtime.
 */
class OrmContributor : Contributor {
    private val done = HashSet<String>()

    override fun process(resolver: Resolver, env: Env) {
        val entities = resolver.getSymbolsWithAnnotation(ORM_ENTITY).filterIsInstance<KSClassDeclaration>().filter { it.fqn !in done && it.annotation(ORM_INHERITANCE) == null }.toList()
        val repos = resolver.getSymbolsWithAnnotation(ORM_REPOSITORY).filterIsInstance<KSClassDeclaration>().filter { it.fqn !in done && it.classKind == com.google.devtools.ksp.symbol.ClassKind.INTERFACE }.toList()
        for (e in entities) {
            done += e.fqn
            val model = EntityModel.of(e) { env.logger.error(it, e) } ?: continue
            write(env, e, "${e.simpleName.asString()}_Entity", model.generate())
        }
        val children = resolver.getSymbolsWithAnnotation(ORM_CHILD).filterIsInstance<KSClassDeclaration>().toList()
        for (c in children) if (c.directSupers().none { it.annotation(ORM_INHERITANCE) != null }) env.logger.error("@ChildEntity ${c.fqn} must extend a @TableInheritance class", c)
        for (b in resolver.getSymbolsWithAnnotation(ORM_INHERITANCE).filterIsInstance<KSClassDeclaration>().filter { it.fqn !in done }.toList()) {
            done += b.fqn
            val kids = children.filter { c -> c.directSupers().any { it.fqn == b.fqn } }
            val group = Inheritance.of(b, kids) { env.logger.error(it, b) } ?: continue
            write(env, b, "${b.simpleName.asString()}_Entity", group.generateBase())
            for (k in group.kids) { done += k.decl.fqn; write(env, k.decl, "${k.decl.simpleName.asString()}_Entity", group.generateChild(k)) }
        }
        for (r in repos) {
            done += r.fqn
            val code = generateRepository(r, children) { env.logger.error(it, r) } ?: continue
            write(env, r, "${r.simpleName.asString()}_Impl", code)
        }
    }

    private fun write(env: Env, source: KSClassDeclaration, name: String, code: String) {
        val file = source.containingFile
        val deps = if (file != null) Dependencies(false, file) else Dependencies(false)
        val pkg = source.packageName.asString()
        if (name.endsWith("_Entity")) env.generatedLookups += (if (pkg.isEmpty()) "" else "$pkg.") + name
        env.codegen.createNewFile(deps, pkg, name).bufferedWriter().use { it.write(code) }
    }
}

// ---------------------------------------------------------------- entity

internal data class Col(
    val index: Int, val property: String, val column: String, val type: String, val nullable: Boolean,
    val kt: KSType, val id: Boolean, val version: Boolean, val enumFqn: String?, val unique: Boolean = false,
    /** Java classes: accessor method names (`getX`/`isX`, `setX`); null means the field is public. */
    val getter: String? = null, val setter: String? = null,
    /** `@Column` options, written into the generated [io.kest.orm.ColumnMeta]. */
    val sqlType: String = "", val length: Int = 0, val precision: Int = 0, val scale: Int = 0, val default: String = "", val comment: String = "", val indexed: Boolean = false,
    val createDate: Boolean = false, val updateDate: Boolean = false, val deleteDate: Boolean = false,
    /** `@Column(select/insert/update)`, how the SQL layer binds it ("json", "wkt"), and the conversion between the property and the stored value (null: none). */
    val select: Boolean = true, val insert: Boolean = true, val update: Boolean = true, val sqlKind: String = "",
    val toDb: ((String) -> String)? = null, val fromDb: ((String) -> String)? = null,
    /** Declarations the generated object needs for the conversion (a transformer instance). */
    val helper: String? = null,
    /** Declared by a `@MappedSuperclass` base, not the entity's constructor: read and set after construction, and carried across copies. */
    val inherited: Boolean = false,
)

/** An `@Index` on the entity class. */
internal class OrmIndexDecl(val properties: List<String>, val unique: Boolean, val name: String)

/** A relation declared on a non-stored property. */
internal class Rel(
    val name: String, val kind: String, val targetMeta: String, val targetFqn: String, val connection: String, val key: String,
    val throughMeta: String?, val throughConnection: String, val joinParent: String?, val joinChild: String?,
    val collection: String,        // "List", "Set" or "one"
    val setter: String?,
    val cascade: List<String> = emptyList(),
    val lazy: Boolean = false,
    val getter: String? = null,
    /** Kotlin expression building the [io.kest.orm.Junction], when the links live in a junction table. */
    val junction: String? = null,
    val orphanRemoval: Boolean = false,
    /** A one-to-one whose own property holds the key (its joinColumn). */
    val ownsKey: Boolean = false,
)

internal fun metaFqn(d: KSClassDeclaration) = (d.packageName.asString().let { if (it.isEmpty()) "" else "$it." }) + d.simpleName.asString() + "_Entity"

internal class EntityModel(val decl: KSClassDeclaration, val table: String, val cols: List<Col>, val strategy: String?, val shape: Shape, val rels: List<Rel> = emptyList(), val indexes: List<OrmIndexDecl> = emptyList()) {
    val idCol get() = cols.first { it.id }
    val versionCol get() = cols.firstOrNull { it.version }

    /** Reading a property: Java records expose `x()`, everything else `x`. */
    private fun get(c: Col, target: String = "e") = when {
        shape == Shape.JAVA_RECORD -> "$target.${c.property}()"
        c.getter != null -> "$target.${c.getter}()"
        else -> "$target.${c.property}"
    }
    private fun set(c: Col, target: String, value: String) = if (c.setter != null) "$target.${c.setter}($value)" else "$target.${c.property} = $value"

    /** A copy of [e] with one column replaced, built the way this class allows. */
    private fun replaced(c: Col, value: String): String = when (shape) {
        Shape.KOTLIN -> kotlinCopy(c.property, value, c.inherited)
        Shape.JAVA_RECORD -> "${decl.fqn}(" + cols.joinToString(", ") { if (it === c) value else get(it) } + ")"
        Shape.JAVA_POJO -> "e.also { ${set(c, "it", value)} }"
    }

    /**
     * A copy of [e] with one Kotlin property replaced. `copy()` only carries constructor properties, so when the entity extends a
     * `@MappedSuperclass` its inherited properties are carried across explicitly, and [property] is set on the copy.
     */
    private fun kotlinCopy(property: String, value: String, inherited: Boolean): String {
        val base = cols.filter { it.inherited }
        if (base.isEmpty()) return "e.copy($property = $value)"
        val ctorArg = if (inherited) "" else "$property = $value"
        val carried = base.joinToString("") { b -> "__c.${b.property} = " + (if (inherited && b.property == property) value else "e.${b.property}") + "; " }
        return "e.copy($ctorArg).also { __c -> $carried}"
    }

    fun generate(): String {
        val fqn = decl.fqn
        val pkg = decl.packageName.asString()
        val name = decl.simpleName.asString() + "_Entity"
        return buildString {
            fileHeader(pkg)
            appendLine("object $name : EntityMeta<$fqn> {")
            appendLine("    override val type = $fqn::class")
            appendLine("    override val name = ${kstr(table)}")
            for (c in cols) c.helper?.let { appendLine("    $it") }
            appendLine("    override val columns: List<ColumnMeta> = listOf(")
            for (c in cols) appendLine("        ${columnMeta(c)},")
            appendLine("    )")
            val all = indexes + cols.filter { it.indexed && !it.unique }.map { OrmIndexDecl(listOf(it.property), false, "") }
            if (all.isNotEmpty()) {
                appendLine("    override val indexes: List<io.kest.orm.IndexMeta> = listOf(")
                for (x in all) {
                    val n = x.name.ifEmpty { (if (x.unique) "uq_" else "idx_") + table + "_" + x.properties.joinToString("_") { p -> cols.first { it.property == p }.column } }
                    appendLine("        io.kest.orm.IndexMeta(${kstr(n)}, listOf(${x.properties.joinToString { kstr(it) }}), ${x.unique}),")
                }
                appendLine("    )")
            }
            appendLine("    override val idColumn: ColumnMeta = columns[${idCol.index}]")
            appendLine("    override val idStrategy: IdStrategy? = ${strategy?.let { "IdStrategy.$it" } ?: "null"}")
            appendLine("    override val versionColumn: ColumnMeta? = ${versionCol?.let { "columns[${it.index}]" } ?: "null"}")
            appendLine()
            if (rels.isNotEmpty()) {
                appendLine("    override val relations: Map<String, io.kest.orm.Relation<$fqn>> = mapOf(")
                for (r in rels) {
                    fun valueOf(x: String) = when (r.collection) { "one" -> "$x as ${r.targetFqn}?"; "Set" -> "($x as kotlin.collections.List<${r.targetFqn}>).toSet()"; else -> "$x as kotlin.collections.List<${r.targetFqn}>" }
                    fun assignTo(expr: String) = when (shape) {
                        Shape.JAVA_POJO -> "e.also { ${if (r.setter != null) "it.${r.setter}($expr)" else "it.${r.name} = $expr"} }"
                        else -> kotlinCopy(r.name, expr, false)
                    }
                    val assign = if (r.lazy) assignTo("lazyOf(${valueOf("v")})") else assignTo(valueOf("v"))
                    val ref = if (shape == Shape.JAVA_POJO && r.getter != null) "e.${r.getter}()" else "e.${r.name}"
                    val read = when { r.lazy -> "{ e -> $ref?.let { l -> if (l.isInitialized()) l.value else null } }"; r.getter != null -> "{ e -> e.${r.getter}() }"; else -> "{ e -> e.${r.name} }" }
                    val extras = (if (r.cascade.isEmpty()) "" else ", cascade = setOf(${r.cascade.joinToString { "io.kest.orm.Cascade.$it" }})") + ", get = $read" +
                        (if (r.junction != null) ", junction = ${r.junction}" else "") + (if (r.orphanRemoval) ", orphanRemoval = true" else "") + (if (r.ownsKey) ", ownsKey = true" else "") +
                        (if (r.lazy) ", lazy = true, setLazy = { e, f -> ${assignTo("lazy { ${valueOf("f()")} }")} }" else "")
                    appendLine("        ${kstr(r.name)} to io.kest.orm.Relation<$fqn>(${kstr(r.name)}, io.kest.orm.RelationKind.${r.kind}, ${r.targetMeta}, ${kstr(r.connection)}, ${kstr(r.key)}, " +
                        "${r.throughMeta ?: "null"}, ${kstr(r.throughConnection)}, ${r.joinParent?.let { kstr(it) } ?: "null"}, ${r.joinChild?.let { kstr(it) } ?: "null"}$extras) { e, v -> $assign },")
                }
                appendLine("    )")
                appendLine()
            }
            appendLine("    override fun with(e: $fqn, property: String, value: Any?): $fqn = when (property) {")
            for (c in cols) { val t = c.kt.makeNotNullable().render() + if (c.nullable) "?" else ""; appendLine("        ${kstr(c.property)} -> ${replaced(c, "(value as $t)")}") }
            appendLine("        else -> throw io.kest.orm.OrmException(\"$fqn has no stored property '\$property'\")")
            appendLine("    }")
            appendLine()
            storedOfFn(cols)
            appendLine("    override fun get(e: $fqn, property: String): Any? = when (property) {")
            for (c in cols) appendLine("        ${kstr(c.property)} -> ${get(c)}")
            appendLine("        else -> throw io.kest.orm.OrmException(\"$fqn has no stored property '\$property'\")")
            appendLine("    }")
            appendLine()
            when (shape) {
                Shape.KOTLIN -> {
                    // Inherited (@MappedSuperclass) properties are not constructor arguments: they are set on the new entity.
                    val base = cols.filter { it.inherited }
                    appendLine("    override fun read(r: RowReader): $fqn = $fqn(")
                    for (c in cols) if (!c.inherited) appendLine("        ${c.property} = ${readExpr(c)},")
                    if (base.isEmpty()) appendLine("    )")
                    else {
                        appendLine("    ).also { __e ->")
                        for (c in base) appendLine("        __e.${c.property} = ${readExpr(c)}")
                        appendLine("    }")
                    }
                }
                Shape.JAVA_RECORD -> {
                    appendLine("    override fun read(r: RowReader): $fqn = $fqn(")
                    for (c in cols) appendLine("        ${readExpr(c)},")
                    appendLine("    )")
                }
                Shape.JAVA_POJO -> {
                    appendLine("    override fun read(r: RowReader): $fqn {")
                    appendLine("        val v = $fqn()")
                    for (c in cols) appendLine("        ${set(c, "v", readExpr(c))}")
                    appendLine("        return v")
                    appendLine("    }")
                }
            }
            appendLine()
            appendLine("    override fun readProperty(r: RowReader, property: String, at: Int): Any? = when (property) {")
            for (c in cols) appendLine("        ${kstr(c.property)} -> ${readExpr(c, "at")}")
            appendLine("        else -> throw io.kest.orm.OrmException(\"$fqn has no stored property '\$property'\")")
            appendLine("    }")
            appendLine("    override fun readStored(r: RowReader, property: String, at: Int): Any? = when (property) {")
            for (c in cols) appendLine("        ${kstr(c.property)} -> ${readExpr(c, "at", applyConversion = false)}")
            appendLine("        else -> throw io.kest.orm.OrmException(\"$fqn has no stored property '\$property'\")")
            appendLine("    }")
            appendLine()
            appendLine("    override fun write(e: $fqn, w: RowWriter) {")
            for (c in cols) appendLine("        ${writeStmt(c)}")
            appendLine("    }")
            appendLine()
            append(keyAccessors(fqn))
            appendLine("}")
        }
    }

    /** The key and version accessors every entity object has. */
    private fun keyAccessors(fqn: String): String = buildString {
        appendLine("    override fun idOf(e: $fqn): Any? = ${get(idCol)}")
        appendLine("    override fun withId(e: $fqn, id: Any): $fqn = ${replaced(idCol, "(id as ${idCol.kt.makeNotNullable().render()})")}")
        appendLine("    override fun versionOf(e: $fqn): Long = ${versionCol?.let { get(it) + if (it.nullable) " ?: 0L" else "" } ?: "0L"}")
        appendLine("    override fun withVersion(e: $fqn, v: Long): $fqn = ${versionCol?.let { replaced(it, "v") } ?: "e"}")
    }

    /**
     * A child of a table inheritance: it reads and writes its own properties at their positions in the shared [union] columns, and
     * shares the base's metadata for everything else. Writing sets the kind column to [kind] and the other children's columns to NULL.
     */
    fun generateChild(baseMeta: String, union: List<Col>, kindIndex: Int, kind: String): String {
        val fqn = decl.fqn
        val name = decl.simpleName.asString() + "_Entity"
        val own = cols.map { c -> c.copy(index = union.first { it.property == c.property }.index) }
        val ownProps = own.map { it.property }.toSet()
        return buildString {
            fileHeader(decl.packageName.asString())
            appendLine("object $name : EntityMeta<$fqn> {")
            appendLine("    override val type = $fqn::class")
            appendLine("    override val name = $baseMeta.name")
            appendLine("    override val columns: List<ColumnMeta> = $baseMeta.columns")
            appendLine("    override val idColumn: ColumnMeta = $baseMeta.idColumn")
            appendLine("    override val idStrategy: IdStrategy? = $baseMeta.idStrategy")
            appendLine("    override val versionColumn: ColumnMeta? = $baseMeta.versionColumn")
            appendLine("    override val indexes: List<io.kest.orm.IndexMeta> = $baseMeta.indexes")
            appendLine("    override val discriminator: io.kest.orm.Discriminator? = io.kest.orm.Discriminator($baseMeta.columns[$kindIndex], ${kstr(kind)})")
            for (c in own) c.helper?.let { appendLine("    $it") }
            appendLine("    override fun with(e: $fqn, property: String, value: Any?): $fqn = when (property) {")
            for (c in own) { val t = c.kt.makeNotNullable().render() + if (c.nullable) "?" else ""; appendLine("        ${kstr(c.property)} -> ${replaced(c, "(value as $t)")}") }
            // a column of another child: the soft-delete and date stamps touch every entity, so they are ignored here
            for (u in union) if (u.property !in ownProps) appendLine("        ${kstr(u.property)} -> e")
            appendLine("        else -> throw io.kest.orm.OrmException(\"$fqn has no stored property '\$property'\")")
            appendLine("    }")
            storedOfFn(own)
            appendLine("    override fun get(e: $fqn, property: String): Any? = when (property) {")
            for (c in own) appendLine("        ${kstr(c.property)} -> ${get(c)}")
            for (u in union) if (u.property !in ownProps) appendLine("        ${kstr(u.property)} -> null")
            appendLine("        else -> throw io.kest.orm.OrmException(\"$fqn has no stored property '\$property'\")")
            appendLine("    }")
            appendLine("    override fun read(r: RowReader): $fqn = $fqn(")
            for (c in own) appendLine("        ${c.property} = ${readExpr(c)},")
            appendLine("    )")
            appendLine("    override fun readProperty(r: RowReader, property: String, at: Int): Any? = when (property) {")
            for (c in own) appendLine("        ${kstr(c.property)} -> ${readExpr(c, "at")}")
            appendLine("        else -> throw io.kest.orm.OrmException(\"$fqn has no stored property '\$property'\")")
            appendLine("    }")
            appendLine("    override fun readStored(r: RowReader, property: String, at: Int): Any? = when (property) {")
            for (c in own) appendLine("        ${kstr(c.property)} -> ${readExpr(c, "at", applyConversion = false)}")
            appendLine("        else -> throw io.kest.orm.OrmException(\"$fqn has no stored property '\$property'\")")
            appendLine("    }")
            appendLine("    override fun storesOwn(property: String): Boolean = when (property) {")
            for (c in own) appendLine("        ${kstr(c.property)} -> true")
            appendLine("        else -> false")
            appendLine("    }")
            appendLine("    override fun write(e: $fqn, w: RowWriter) {")
            for (u in union) appendLine("        " + (own.firstOrNull { it.property == u.property }?.let { writeStmt(it) } ?: "w.setNull(${u.index})"))
            appendLine("        w.string($kindIndex, ${kstr(kind)})")
            appendLine("    }")
            append(keyAccessors(fqn))
            appendLine("}")
        }
    }

    /** `storedOf`: the stored form of each property that has a transformer (its write conversion); the others are kept as they are. */
    private fun StringBuilder.storedOfFn(list: List<Col>) {
        appendLine("    override fun storedOf(value: Any?, property: String): Any? = when (property) {")
        for (c in list) {
            val toDb = c.toDb ?: continue
            val t = c.kt.makeNotNullable().render()
            val expr = toDb("v")
            appendLine("        ${kstr(c.property)} -> " + if (c.nullable) "(value as $t?)?.let { v -> $expr }" else "(value as $t).let { v -> $expr }")
        }
        appendLine("        else -> value")
        appendLine("    }")
    }

    private fun readExpr(c: Col, at: String = c.index.toString(), applyConversion: Boolean = true): String {
        val i = at
        val value = when (c.type) {
            "STRING" -> "r.string($i)"
            "ENUM" -> "${c.enumFqn}.valueOf(r.string($i))"
            "INT" -> "r.int($i)"; "LONG" -> "r.long($i)"; "SHORT" -> "r.short($i)"; "BOOLEAN" -> "r.bool($i)"
            "DOUBLE" -> "r.double($i)"; "FLOAT" -> "r.float($i)"; "DECIMAL" -> "r.decimal($i)"; "UUID" -> "r.uuid($i)"
            "INSTANT" -> "r.instant($i)"; "LOCAL_DATE" -> "r.localDate($i)"; "LOCAL_DATE_TIME" -> "r.localDateTime($i)"
            else -> "r.bytes($i)"
        }
        val converted = if (applyConversion) c.fromDb?.invoke(value) ?: value else value
        return if (c.nullable) "if (r.isNull($i)) null else $converted" else converted
    }

    private fun writeCall(c: Col, value: String): String {
        val i = c.index
        val v = c.toDb?.invoke(value) ?: value
        return when (c.type) {
            "STRING" -> "w.string($i, $v)"
            "ENUM" -> "w.string($i, $v.name)"
            "INT" -> "w.int($i, $v)"; "LONG" -> "w.long($i, $v)"; "SHORT" -> "w.short($i, $v)"; "BOOLEAN" -> "w.bool($i, $v)"
            "DOUBLE" -> "w.double($i, $v)"; "FLOAT" -> "w.float($i, $v)"; "DECIMAL" -> "w.decimal($i, $v)"; "UUID" -> "w.uuid($i, $v)"
            "INSTANT" -> "w.instant($i, $v)"; "LOCAL_DATE" -> "w.localDate($i, $v)"; "LOCAL_DATE_TIME" -> "w.localDateTime($i, $v)"
            else -> "w.bytes($i, $v)"
        }
    }

    private fun writeStmt(c: Col): String =
        if (c.nullable) "${get(c)}.let { v -> if (v == null) w.setNull(${c.index}) else ${writeCall(c, "v")} }"
        else writeCall(c, get(c))

    companion object {
        fun of(decl: KSClassDeclaration, fail: (String) -> Unit): EntityModel? {
            val ann = decl.entityAnn()!!
            val shape = decl.shape()
            if (shape == Shape.KOTLIN && Modifier.DATA !in decl.modifiers) { fail("@Entity ${decl.fqn} must be a data class (the generated mapper uses its constructor and copy()), or a Java record / class"); return null }
            val all = membersOf(decl)
            val relNames = setOf(ORM_ONE_TO_MANY, ORM_MANY_TO_ONE, ORM_ONE_TO_ONE, ORM_MANY_TO_MANY)
            val relMembers = all.filter { m -> relNames.any { m.annotation(it) != null } }
            val members = all - relMembers.toSet()
            if (members.isEmpty()) { fail("@Entity ${decl.fqn} has no persistent properties"); return null }
            if (shape != Shape.KOTLIN && decl.mappedSuperclasses().isNotEmpty()) { fail("@Entity ${decl.fqn}: a @MappedSuperclass base is supported on Kotlin entities only"); return null }
            if (relMembers.any { it.inherited }) { fail("@Entity ${decl.fqn}: relations on a @MappedSuperclass base are not supported yet: declare them on the entity"); return null }
            val cols = ArrayList<Col>()
            var ok = true
            val methods = decl.declarations.filterIsInstance<com.google.devtools.ksp.symbol.KSFunctionDeclaration>().map { it.simpleName.asString() }.toSet()
            for ((i, m) in members.withIndex()) {
                val t = m.type
                val td = t.declaration as? KSClassDeclaration
                val q = td?.qualifiedName?.asString()
                val baseType = when {
                    q == "kotlin.String" -> "STRING"; q == "kotlin.Int" -> "INT"; q == "kotlin.Long" -> "LONG"; q == "kotlin.Short" -> "SHORT"
                    q == "kotlin.Boolean" -> "BOOLEAN"; q == "kotlin.Double" -> "DOUBLE"; q == "kotlin.Float" -> "FLOAT"
                    q == "java.math.BigDecimal" -> "DECIMAL"; q == "java.util.UUID" -> "UUID"; q == "java.time.Instant" -> "INSTANT"
                    q == "java.time.LocalDate" -> "LOCAL_DATE"; q == "java.time.LocalDateTime" -> "LOCAL_DATE_TIME"; q == "kotlin.ByteArray" -> "BYTES"
                    td?.classKind == ClassKind.ENUM_CLASS -> "ENUM"
                    else -> "UNSUPPORTED"
                }
                val column = m.annotation(ORM_COLUMN)
                val colName = column?.string("name")?.ifBlank { null } ?: snake(m.name)
                var type = baseType
                var sqlTypeOut = column?.string("type") ?: ""
                var sqlKind = ""; var toDb: ((String) -> String)? = null; var fromDb: ((String) -> String)? = null; var helper: String? = null
                val declared = sqlTypeOut.lowercase()
                val tfm = (column?.arg("transformer") as? KSType)?.declaration as? KSClassDeclaration
                val elemType = t.arguments.firstOrNull()?.type?.resolve()
                val plain = t.makeNotNullable().render()
                if (tfm != null && tfm.qualifiedName?.asString() != "io.kest.orm.ColumnTransformer") {
                    val sup = tfm.getAllSuperTypes().firstOrNull { it.declaration.qualifiedName?.asString() == "io.kest.orm.ColumnTransformer" }
                    val dq = sup?.arguments?.getOrNull(1)?.type?.resolve()?.declaration?.qualifiedName?.asString()
                    val dbType = when (dq) { "kotlin.String" -> "STRING"; "kotlin.Int" -> "INT"; "kotlin.Long" -> "LONG"; "kotlin.Short" -> "SHORT"; "kotlin.Boolean" -> "BOOLEAN"; "kotlin.Double" -> "DOUBLE"; "kotlin.Float" -> "FLOAT"
                        "java.math.BigDecimal" -> "DECIMAL"; "java.util.UUID" -> "UUID"; "java.time.Instant" -> "INSTANT"; "java.time.LocalDate" -> "LOCAL_DATE"; "java.time.LocalDateTime" -> "LOCAL_DATE_TIME"; "kotlin.ByteArray" -> "BYTES"; else -> null }
                    if (dbType == null) { fail("@Entity ${decl.fqn}: the transformer of '${m.name}' must be a ColumnTransformer<Property, Stored> with a Stored type of String, Int, Long, Short, Boolean, Double, Float, BigDecimal, UUID, Instant, LocalDate, LocalDateTime or ByteArray"); ok = false }
                    else {
                        type = dbType; val h = "__tf_${m.name}"; val storedKt = dq!!
                        helper = "private val $h = ${tfm.fqn}() as io.kest.orm.ColumnTransformer<Any?, Any?>"
                        toDb = { v -> "($h.to($v) as $storedKt)" }; fromDb = { x -> "($h.from($x) as $plain)" }
                    }
                } else if (declared == "simple-array") {
                    val ef = elemType?.declaration?.qualifiedName?.asString(); val isSet = td?.qualifiedName?.asString() == "kotlin.collections.Set"
                    val conv = when { ef == "kotlin.String" -> "it"; ef == "kotlin.Int" -> "it.toInt()"; ef == "kotlin.Long" -> "it.toLong()"; ef == "kotlin.Double" -> "it.toDouble()"; ef == "kotlin.Boolean" -> "it.toBoolean()"
                        ef == "java.util.UUID" -> "java.util.UUID.fromString(it)"; (elemType?.declaration as? KSClassDeclaration)?.classKind == ClassKind.ENUM_CLASS -> "$ef.valueOf(it)"; else -> null }
                    if (td?.qualifiedName?.asString() !in setOf("kotlin.collections.List", "kotlin.collections.Set") || conv == null) { fail("@Entity ${decl.fqn}: simple-array on '${m.name}' needs a List or Set of String, Int, Long, Double, Boolean, UUID or an enum"); ok = false }
                    else { type = "STRING"; sqlTypeOut = "text"; toDb = { v -> "io.kest.orm.SimpleArrays.write($v)" }; fromDb = { x -> "io.kest.orm.SimpleArrays.read($x).map { $conv }" + if (isSet) ".toSet()" else "" } }
                } else if (declared == "simple-json" || ((declared == "json" || declared == "jsonb") && q != "kotlin.String")) {
                    type = "STRING"; if (declared == "simple-json") sqlTypeOut = "text" else sqlKind = "json"
                    toDb = { v -> "io.kest.orm.JsonColumns.write($v)" }; fromDb = { x -> "io.kest.orm.JsonColumns.read<$plain>($x)" }
                } else if (declared == "json" || declared == "jsonb") sqlKind = "json"
                else if (q == "io.kest.orm.Point") { type = "STRING"; sqlKind = "wkt"; if (sqlTypeOut.isEmpty()) sqlTypeOut = "POINT"; toDb = { v -> "io.kest.orm.Spatial.write($v)" }; fromDb = { x -> "io.kest.orm.Spatial.point($x)" } }
                else if (q == "io.kest.orm.Geometry") { type = "STRING"; sqlKind = "wkt"; if (sqlTypeOut.isEmpty()) sqlTypeOut = "GEOMETRY"; toDb = { v -> "io.kest.orm.Spatial.write($v)" }; fromDb = { x -> "io.kest.orm.Spatial.geometry($x)" } }
                if (type == "UNSUPPORTED") { fail("@Entity ${decl.fqn}: property '${m.name}' has type ${t.render()}, which is not a supported column type " +
                    "(String, Int, Long, Short, Boolean, Double, Float, BigDecimal, UUID, Instant, LocalDate, LocalDateTime, ByteArray, enums, Point, Geometry; or use @Column(type = \"simple-json\"), \"simple-array\" or a transformer)"); ok = false; type = "STRING" }
                val selectFlag = column?.arg("select") as? Boolean ?: true; val insertFlag = column?.arg("insert") as? Boolean ?: true; val updateFlag = column?.arg("update") as? Boolean ?: true
                if (!selectFlag && !m.nullable && !decl.isJava) { fail("@Entity ${decl.fqn}: '${m.name}' has select = false, so it reads as null: make it nullable"); ok = false }
                // Java reference types may be null unless the column says otherwise; Kotlin follows the declared type.
                val nullable = if (decl.isJava) m.nullable && (column?.arg("nullable") as? Boolean ?: true) else m.nullable
                val version = m.annotation(ORM_VERSION) != null
                if (version && q != "kotlin.Long") { fail("@Entity ${decl.fqn}: @Version property '${m.name}' must be a Long"); ok = false }
                val cap = m.name.replaceFirstChar { it.uppercase() }
                val getter = if (shape == Shape.JAVA_POJO) listOf("get$cap", "is$cap").firstOrNull { it in methods } else null
                val setter = if (shape == Shape.JAVA_POJO) "set$cap".takeIf { it in methods } else null
                cols += Col(i, m.name, colName, type, nullable, t, m.annotation(ORM_ID) != null, version, if (type == "ENUM") td?.qualifiedName?.asString() else null,
                    m.annotation(ORM_UNIQUE) != null || column?.bool("unique") == true, getter, setter,
                    sqlType = sqlTypeOut, length = column?.int("length", 0) ?: 0, precision = column?.int("precision", 0) ?: 0, scale = column?.int("scale", 0) ?: 0,
                    default = column?.string("default") ?: "", comment = column?.string("comment") ?: "", indexed = column?.bool("index") == true,
                    createDate = m.annotation(ORM_CREATE_DATE) != null, updateDate = m.annotation(ORM_UPDATE_DATE) != null, deleteDate = m.annotation(ORM_DELETE_DATE) != null,
                    select = selectFlag, insert = insertFlag, update = updateFlag, sqlKind = sqlKind, toDb = toDb, fromDb = fromDb, helper = helper, inherited = m.inherited)
                val dated = m.annotation(ORM_CREATE_DATE) != null || m.annotation(ORM_UPDATE_DATE) != null || m.annotation(ORM_DELETE_DATE) != null
                if (dated && type != "INSTANT" && type != "LOCAL_DATE_TIME") { fail("@Entity ${decl.fqn}: @CreateDate, @UpdateDate and @DeleteDate need an Instant or LocalDateTime property (${m.name})"); ok = false }
                if (m.inherited && !m.mutable) { fail("@Entity ${decl.fqn}: '${m.name}' comes from a @MappedSuperclass and must be a var"); ok = false }
                if (m.annotation(ORM_DELETE_DATE) != null && !nullable) { fail("@Entity ${decl.fqn}: the @DeleteDate property ${m.name} must be nullable"); ok = false }
            }
            val storedNames = members.map { it.name }.toSet()
            val methods2 = methods
            val rels = ArrayList<Rel>()
            for (m in relMembers) {
                fun entityOf(a: Ann, arg: String): KSClassDeclaration? =
                    ((a.arg(arg) as? KSType)?.declaration as? KSClassDeclaration)?.takeIf { it.entityAnn() != null }
                        ?: run { fail("@Entity ${decl.fqn}: relation '${m.name}' names a $arg that is not an @Entity"); ok = false; null }
                fun isUnique(d: KSClassDeclaration, prop: String): Boolean =
                    membersOf(d).firstOrNull { it.name == prop }?.let { p -> p.annotation(ORM_UNIQUE) != null || p.annotation(ORM_COLUMN)?.bool("unique") == true } == true
                fun hasProp(d: KSClassDeclaration, prop: String, what: String): Boolean =
                    membersOf(d).any { it.name == prop }.also { if (!it) { fail("@Entity ${decl.fqn}: relation '${m.name}' uses $what '$prop', which is not a stored property of ${d.fqn}"); ok = false } }
                if (shape == Shape.JAVA_RECORD) { fail("@Entity ${decl.fqn}: relations are not supported on Java records (a record cannot be copied with a loaded relation). Use a Java class with setters or a Kotlin data class"); ok = false; continue }
                if (shape == Shape.KOTLIN && !m.hasDefault) { fail("@Entity ${decl.fqn}: relation property '${m.name}' needs a default value (emptyList() or null): it is not stored, so rows are read without it"); ok = false }
                val isLazy = m.lazyWritten || m.type.isLazyType() || (decl.isJava && JavaSource.declaresLazy(decl, m.name))
                val innerType = if (isLazy) m.type.arguments.firstOrNull()?.type?.resolve() ?: m.type else m.type
                val typeName = innerType.declaration.qualifiedName?.asString()
                val cap = m.name.replaceFirstChar { it.uppercase() }
                val setter = if (shape == Shape.JAVA_POJO) "set$cap".takeIf { it in methods2 } else null
                val getter = "get$cap".takeIf { it in methods2 }
                val one = m.annotation(ORM_MANY_TO_ONE); val many = m.annotation(ORM_ONE_TO_MANY); val oneOne = m.annotation(ORM_ONE_TO_ONE); val mm = m.annotation(ORM_MANY_TO_MANY)
                val jt = m.annotation(ORM_JOIN_TABLE)
                val isSet = typeName == "kotlin.collections.Set" || typeName == "kotlin.collections.MutableSet" || typeName == "java.util.Set"
                val ownRel = many ?: one ?: oneOne ?: mm ?: continue
                fun cascadeOf(a: Ann) = (a.arg("cascade") as? List<*>).orEmpty().map { when (it) { is KSType -> it.declaration.simpleName.asString(); is KSClassDeclaration -> it.simpleName.asString(); is SrcRef -> it.name.substringAfterLast('.'); else -> it.toString().substringAfterLast('.') } }
                val cascade = cascadeOf(ownRel)
                val orphan = many?.bool("orphanRemoval") == true
                val target = entityOf(ownRel, "target") ?: continue
                val targetTable = target.entityAnn()!!.string("value").ifBlank { snake(target.simpleName.asString()) }
                val ownerTable = ann.string("value").ifBlank { snake(decl.simpleName.asString()) }
                // a relation uses the connection its target entity is bound to, unless it names another
                val targetConn = target.entityAnn()!!.string("connection")
                fun conn(a: Ann) = a.string("connection").ifBlank { targetConn }
                // a junction table: the links live in a table Kest manages
                val junction = jt?.let { j ->
                    val self = ownerTable == targetTable
                    val parentCol = j.string("joinColumn").ifBlank { if (self) "owner_id" else "${ownerTable}_id" }
                    val childCol = j.string("inverseJoinColumn").ifBlank { if (self) "target_id" else "${targetTable}_id" }
                    val limit = when { many != null -> "CHILD"; one != null -> "PARENT"; oneOne != null -> "BOTH"; else -> "NONE" }
                    "io.kest.orm.Junction(${kstr(j.string("name").ifBlank { "${ownerTable}_${snake(m.name)}" })}, ${kstr(parentCol)}, ${kstr(childCol)}, io.kest.orm.LinkLimit.$limit, ${kstr(j.string("connection"))})"
                }
                // the side that holds a foreign key saves its parent first (PERSIST); removing the parent is the other side's job
                val holdsKey = one != null || (oneOne != null && oneOne.string("joinColumn").isNotEmpty())
                if (cascade.isNotEmpty() && holdsKey && cascade.any { it != "PERSIST" }) { fail("@Entity ${decl.fqn}: relation '${m.name}': a relation that holds the foreign key can cascade PERSIST only"); ok = false; continue }
                if ((junction != null || orphan) && cascade.contains("PERSIST") && !m.nullable && !isLazy) {
                    fail("@Entity ${decl.fqn}: relation '${m.name}' cascades PERSIST ${if (orphan) "with orphanRemoval" else "into a junction table"}, so the property must be nullable (`List<X>? = null`): null means \"not loaded, leave the stored links alone\" and an empty list means \"remove them all\""); ok = false; continue
                }
                if (orphan && !cascade.contains("PERSIST")) { fail("@Entity ${decl.fqn}: relation '${m.name}' has orphanRemoval, which needs cascade = [PERSIST]"); ok = false; continue }
                // A data class's equals ignores inherited properties, so a Set would merge children whose constructor values match and
                // then delete the rows it dropped. A List keeps every row.
                if (isSet && target.mappedSuperclasses().isNotEmpty()) { fail("@Entity ${decl.fqn}: relation '${m.name}' is a Set of ${target.fqn}, whose @MappedSuperclass base is not part of its equals: use a List"); ok = false; continue }
                if (junction == null && mm != null && cascade.isNotEmpty()) { fail("@Entity ${decl.fqn}: relation '${m.name}': cascade on a many-to-many works with a @JoinTable only (with a join entity, save the join rows yourself)"); ok = false; continue }
                val lazyFlag = isLazy
                when {
                    many != null -> {
                        if (junction != null) rels += Rel(m.name, "ONE_TO_MANY", metaFqn(target), target.fqn, conn(many), "", null, "", null, null, if (isSet) "Set" else "List", setter, cascade, lazyFlag, getter, junction, orphan)
                        else if (many.string("mappedBy").isEmpty()) { fail("@Entity ${decl.fqn}: relation '${m.name}' needs mappedBy (the child's foreign-key property), or @JoinTable to keep the links in a junction table"); ok = false }
                        else if (hasProp(target, many.string("mappedBy"), "mappedBy")) rels += Rel(m.name, "ONE_TO_MANY", metaFqn(target), target.fqn, conn(many), many.string("mappedBy"), null, "", null, null, if (isSet) "Set" else "List", setter, cascade, lazyFlag, getter, null, orphan)
                    }
                    one != null -> {
                        if (junction != null) rels += Rel(m.name, "MANY_TO_ONE", metaFqn(target), target.fqn, conn(one), "", null, "", null, null, "one", setter, cascade, lazyFlag, getter, junction)
                        else if (one.string("joinColumn").isEmpty()) { fail("@Entity ${decl.fqn}: relation '${m.name}' needs joinColumn (this entity's foreign-key property), or @JoinTable to keep the link in a junction table"); ok = false }
                        else if (one.string("joinColumn") !in storedNames) { fail("@Entity ${decl.fqn}: relation '${m.name}' uses joinColumn '${one.string("joinColumn")}', which is not a stored property of ${decl.fqn}"); ok = false }
                        else rels += Rel(m.name, "MANY_TO_ONE", metaFqn(target), target.fqn, conn(one), one.string("joinColumn"), null, "", null, null, "one", setter, cascade, lazyFlag, getter)
                    }
                    oneOne != null -> {
                        val fk = oneOne.string("joinColumn"); val back = oneOne.string("mappedBy")
                        when {
                            junction != null -> rels += Rel(m.name, "ONE_TO_ONE", metaFqn(target), target.fqn, conn(oneOne), "", null, "", null, null, "one", setter, cascade, lazyFlag, getter, junction)
                            fk.isNotEmpty() && back.isNotEmpty() -> { fail("@Entity ${decl.fqn}: relation '${m.name}' sets both joinColumn and mappedBy: the side that holds the key sets joinColumn, the other side sets mappedBy"); ok = false }
                            fk.isNotEmpty() -> when {
                                fk !in storedNames -> { fail("@Entity ${decl.fqn}: relation '${m.name}' uses joinColumn '$fk', which is not a stored property of ${decl.fqn}"); ok = false }
                                !isUnique(decl, fk) -> { fail("@Entity ${decl.fqn}: relation '${m.name}' is one to one, so its joinColumn '$fk' must be @Unique"); ok = false }
                                else -> rels += Rel(m.name, "ONE_TO_ONE", metaFqn(target), target.fqn, conn(oneOne), fk, null, "", null, null, "one", setter, cascade, lazyFlag, getter, ownsKey = true)
                            }
                            back.isEmpty() -> { fail("@Entity ${decl.fqn}: relation '${m.name}' needs joinColumn (this entity's foreign-key property, which is @Unique) or mappedBy (the target's foreign-key property), or @JoinTable"); ok = false }
                            !hasProp(target, back, "mappedBy") -> ok = false
                            !isUnique(target, back) -> { fail("@Entity ${decl.fqn}: relation '${m.name}' is one to one, so the mappedBy property '$back' of ${target.fqn} must be @Unique"); ok = false }
                            else -> rels += Rel(m.name, "ONE_TO_ONE", metaFqn(target), target.fqn, conn(oneOne), back, null, "", null, null, "one", setter, cascade, lazyFlag, getter)
                        }
                    }
                    mm != null -> {
                        if (junction != null) rels += Rel(m.name, "MANY_TO_MANY", metaFqn(target), target.fqn, conn(mm), "", null, "", null, null, if (isSet) "Set" else "List", setter, cascade, lazyFlag, getter, junction)
                        else {
                            val j = entityOf(mm, "through")
                            if (j == null || mm.string("joinParent").isEmpty() || mm.string("joinChild").isEmpty()) {
                                if (j != null) { fail("@Entity ${decl.fqn}: relation '${m.name}' needs through, joinParent and joinChild, or @JoinTable"); ok = false }
                            } else if (hasProp(j, mm.string("joinParent"), "joinParent") && hasProp(j, mm.string("joinChild"), "joinChild"))
                                rels += Rel(m.name, "MANY_TO_MANY", metaFqn(target), target.fqn, conn(mm), "", metaFqn(j), mm.string("throughConnection"), mm.string("joinParent"), mm.string("joinChild"), if (isSet) "Set" else "List", setter, emptyList(), lazyFlag, getter)
                        }
                    }
                }
            }
            val ids = cols.filter { it.id }
            if (ids.size != 1) { fail("@Entity ${decl.fqn} needs exactly one @Id property (found ${ids.size})"); return null }
            if (cols.count { it.version } > 1) { fail("@Entity ${decl.fqn} has more than one @Version"); return null }
            val id = ids.single()
            val gen = members[id.index].annotation(ORM_GENERATED)
            val strategy = gen?.let {
                when (val s = it.enumName("strategy", "AUTO")) {
                    "AUTO" -> when (id.type) { "INT", "LONG" -> "IDENTITY"; "UUID" -> "UUID"; "STRING" -> "OBJECT_ID"
                        else -> { fail("@Entity ${decl.fqn}: @Generated is not supported on a ${id.type} key"); ok = false; null } }
                    else -> s
                }
            }
            if (!ok) return null
            val table = ann.string("value").ifBlank { snake(decl.simpleName.asString()) }
            val indexes = decl.annotations.filter { it.annotationType.resolve().declaration.qualifiedName?.asString() == ORM_INDEX }.map { it.ann() }.map { a ->
                val props = a.strings("value")
                props.filter { p -> cols.none { it.property == p } }.forEach { fail("@Index on ${decl.fqn} names '$it', which is not a stored property"); ok = false }
                OrmIndexDecl(props, a.bool("unique"), a.string("name"))
            }.toList()
            if (!ok) return null
            return EntityModel(decl, table, cols, strategy, shape, rels, indexes)
        }
    }
}

private typealias Modifier = com.google.devtools.ksp.symbol.Modifier

internal fun snake(s: String) = s.replace(Regex("([a-z0-9])([A-Z])"), "$1_$2").lowercase()

// ---------------------------------------------------------------- repository

private class RelNode(val props: List<String>, val rels: Map<String, RelNode>)

private class Derived(val verb: String, val query: String, val argCount: Int)

private fun generateRepository(decl: KSClassDeclaration, children: List<KSClassDeclaration>, fail: (String) -> Unit): String? {
    if (decl.classKind != ClassKind.INTERFACE) { fail("@Repository ${decl.fqn} must be an interface"); return null }
    val crud = decl.getAllSuperTypes().map { it }.firstOrNull { it.declaration.qualifiedName?.asString() == CRUD }
    if (crud == null) { fail("@Repository ${decl.fqn} must extend io.kest.orm.CrudRepository<Entity, Id>"); return null }
    val entity = crud.arguments[0].type?.resolve()?.declaration as? KSClassDeclaration
    val idType = crud.arguments[1].type?.resolve()
    if (entity == null || idType == null) { fail("${decl.fqn}: cannot resolve the entity and id types of CrudRepository"); return null }
    if (entity.entityAnn() == null) { fail("${decl.fqn}: ${entity.fqn} is not annotated with @Entity"); return null }
    val connection = decl.annotation(ORM_REPOSITORY)!!.string("value").ifBlank { entity.entityAnn()!!.string("connection") }.ifBlank { "default" }
    val relAnns = listOf(ORM_ONE_TO_MANY, ORM_MANY_TO_ONE, ORM_ONE_TO_ONE, ORM_MANY_TO_MANY)
    // a table-inheritance base has no properties of its own: its derived methods see the properties of all its children
    val entityMembers = if (entity.annotation(ORM_INHERITANCE) != null) children.filter { c -> c.directSupers().any { it.fqn == entity.fqn } }.flatMap { membersOf(it) }.distinctBy { it.name }
        else membersOf(entity)
    val props = entityMembers.filter { m -> relAnns.none { m.annotation(it) != null } }.map { it.name }
    // relation name -> the related entity's stored properties and its own relations, so findByPlayersName and findByOrderCustomerName can become filters on players.name / order.customer.name
    fun node(d: KSClassDeclaration, depth: Int): RelNode {
        val ms = membersOf(d)
        val stored = ms.filter { m -> relAnns.none { m.annotation(it) != null } }.map { it.name }
        if (depth >= 3) return RelNode(stored, emptyMap())
        val rels = ms.mapNotNull { m ->
            val a = relAnns.firstNotNullOfOrNull { m.annotation(it) } ?: return@mapNotNull null
            val target = (a.arg("target") as? KSType)?.declaration as? KSClassDeclaration ?: return@mapNotNull null
            m.name to node(target, depth + 1)
        }.toMap()
        return RelNode(stored, rels)
    }
    val relationProps: Map<String, RelNode> = node(entity, 0).rels

    var ok = true
    val queries = ArrayList<String>()
    val methods = ArrayList<String>()
    // Query methods may also come from shared parent interfaces (everything except CrudRepository itself).
    val sources = listOf(decl) + decl.getAllSuperTypes().mapNotNull { it.declaration as? KSClassDeclaration }
        .filter { it.classKind == ClassKind.INTERFACE && it.qualifiedName?.asString() != CRUD && it.qualifiedName?.asString() != "kotlin.Any" }
    val seen = HashSet<String>()
    for (fn in sources.flatMap { it.getDeclaredFunctions().filter { f -> f.isAbstract }.toList() }.filter { seen.add(it.simpleName.asString() + it.parameters.joinToString { p -> p.type.resolve().render() }) }) {
        val m = try { method(fn, entity, props, relationProps, queries) } catch (e: IllegalArgumentException) {
            fail("${decl.fqn}.${fn.simpleName.asString()}: ${e.message}"); ok = false; null
        }
        if (m != null) methods += m
    }
    if (!ok) return null

    val pkg = decl.packageName.asString()
    val impl = decl.simpleName.asString() + "_Impl"
    val entityMeta = (if (entity.packageName.asString().isEmpty()) "" else entity.packageName.asString() + ".") + entity.simpleName.asString() + "_Entity"
    return buildString {
        appendLine("// Generated by kest-processor. Do not edit.")
        appendLine("@file:Suppress(\"ClassName\")")
        if (pkg.isNotEmpty()) appendLine("package $pkg")
        appendLine()
        appendLine("class $impl(orm: io.kest.orm.Orm) :")
        appendLine("    io.kest.orm.BaseRepository<${entity.fqn}, ${idType.makeNotNullable().render()}>(orm.connection(${kstr(connection)}), $entityMeta, orm),")
        appendLine("    ${decl.fqn} {")
        methods.forEach { appendLine("    $it") }
        if (queries.isNotEmpty()) {
            appendLine()
            appendLine("    private companion object {")
            queries.forEachIndexed { i, q -> appendLine("        val Q$i = $q") }
            appendLine("    }")
        }
        appendLine("}")
    }
}

private fun method(fn: KSFunctionDeclaration, entity: KSClassDeclaration, props: List<String>, relationProps: Map<String, RelNode>, queries: MutableList<String>): String {
    val name = fn.simpleName.asString()
    val params = fn.parameters.map { it.name!!.asString() to it.type.resolve() }
    val sig = params.joinToString(", ") { (n, t) -> "$n: ${t.render()}" }
    val ret = fn.returnType?.resolve()
    val retText = ret?.render() ?: "kotlin.Unit"
    val head = "override ${if (fn.modifiers.contains(Modifier.SUSPEND)) "suspend " else ""}fun $name($sig): $retText"
    val retQ0 = ret?.declaration?.qualifiedName?.asString() ?: "kotlin.Unit"
    val javaFn = fn.origin == com.google.devtools.ksp.symbol.Origin.JAVA || fn.origin == com.google.devtools.ksp.symbol.Origin.JAVA_LIB
    val mutableList = retQ0 == "kotlin.collections.MutableList" || retQ0 == "java.util.List" || retQ0 == "kotlin.collections.MutableCollection"
    val retQ = if (mutableList) "kotlin.collections.List" else retQ0
    val toRet = if (mutableList) ".toMutableList()" else ""
    // a trailing Pageable or Sort is not a query argument: it pages or orders the result
    val pageParam = params.lastOrNull { it.second.declaration.qualifiedName?.asString() in setOf("io.kest.core.Pageable", "io.kest.core.PageRequest") }
    val sortParam = params.lastOrNull { it.second.declaration.qualifiedName?.asString() == "io.kest.core.Sort" }
    val qparams = params.filter { it != pageParam && it != sortParam }
    val argsArray = "arrayOf<Any?>(${qparams.joinToString(", ") { it.first }})"

    // @QueryCache: the result of this method is kept in the connection's query cache (derived finds, counts and exists only)
    val cacheSpec = fn.annotation(ORM_QUERY_CACHE)?.let { a ->
        "io.kest.orm.QueryCacheSpec(${(a.arg("seconds") as? Long) ?: -1L}L, ${kstr((a.arg("id") as? String) ?: "")})"
    }
    // @Select: a find method that returns only the named columns, as Projection rows
    val selectAnn = fn.annotation(ORM_SELECT)
    if (selectAnn != null) {
        if (fn.annotation(ORM_SQL_QUERY) != null || fn.annotation(ORM_NATIVE) != null) throw IllegalArgumentException("@Select is not used with @SqlQuery on '$name': a SQL query already names its columns")
        return projectedMethod(fn, head, ret, retQ, toRet, entity, qparams.map { it.first }, pageParam?.first, sortParam?.first, selectAnn.strings("columns"), props, relationProps, cacheSpec, queries, argsArray)
    }
    // @SqlQuery (io.kest.orm.jdbc) and @NativeQuery both run raw SQL; @NativeQuery is the older form with only the statement
    val spec = fn.annotation(ORM_SQL_QUERY) ?: fn.annotation(ORM_NATIVE)
    if (spec != null) {
        if (cacheSpec != null) throw IllegalArgumentException("@QueryCache is not supported on a raw SQL (@SqlQuery) method: use a derived query")
        val modifying = fn.annotation(ORM_MODIFYING) != null
        return rawMethod(fn, head, ret, retQ, toRet, entity, qparams.map { it.first }, pageParam?.first, sortParam?.first, spec, modifying, javaFn)
    }

    val d = parseName(name, props)
    val qi = queries.size
    val (cond, order, limit, used) = buildQuery(d, props, relationProps, qparams.size)
    if (used != qparams.size) throw IllegalArgumentException("the name '$name' needs $used argument(s) but the method declares ${qparams.size}" + if (pageParam != null || sortParam != null) " (not counting the Pageable or Sort)" else "")
    if (cacheSpec != null && d.verb == "delete") throw IllegalArgumentException("@QueryCache has no effect on the delete method '$name': remove it")
    queries += "io.kest.orm.Query(where = $cond, order = $order, limit = $limit" + (cacheSpec?.let { ", cache = $it" } ?: "") + ")"
    val q = "Q$qi"
    return when (d.verb) {
        "count" -> when (retQ) { "kotlin.Long" -> "$head = queryCount($q, $argsArray)"; "kotlin.Int" -> "$head = queryCount($q, $argsArray).toInt()"
            else -> throw IllegalArgumentException("a count method must return Long or Int") }
        "exists" -> if (retQ == "kotlin.Boolean") "$head = queryExists($q, $argsArray)" else throw IllegalArgumentException("an exists method must return Boolean")
        "delete" -> when (retQ) { "kotlin.Long" -> "$head = queryDelete($q, $argsArray)"; "kotlin.Int" -> "$head = queryDelete($q, $argsArray).toInt()"
            "kotlin.Boolean" -> "$head = queryDelete($q, $argsArray) > 0"; "kotlin.Unit" -> "$head { queryDelete($q, $argsArray) }"
            else -> throw IllegalArgumentException("a delete method must return Long, Int, Boolean or Unit") }
        else -> when {
            retQ == "io.kest.core.Page" -> if (pageParam != null) "$head = pageOf($q, $argsArray, ${pageParam.first})" else throw IllegalArgumentException("a method returning Page<${entity.simpleName.asString()}> needs a Pageable parameter")
            retQ == "io.kest.core.Slice" -> if (pageParam != null) "$head = sliceOf($q, $argsArray, ${pageParam.first})" else throw IllegalArgumentException("a method returning Slice<${entity.simpleName.asString()}> needs a Pageable parameter")
            (retQ == "kotlin.collections.List" || retQ == "kotlin.collections.Collection" || retQ == "kotlin.collections.Iterable") && pageParam != null -> "$head = pagedList($q, $argsArray, ${pageParam.first})$toRet"
            (retQ == "kotlin.collections.List" || retQ == "kotlin.collections.Collection" || retQ == "kotlin.collections.Iterable") && sortParam != null -> "$head = sortedList($q, $argsArray, ${sortParam.first})$toRet"
            retQ == "kotlin.collections.List" || retQ == "kotlin.collections.Collection" || retQ == "kotlin.collections.Iterable" -> "$head = queryList($q, $argsArray)$toRet"
            retQ == "java.util.Optional" -> "$head = java.util.Optional.ofNullable(queryOne($q, $argsArray))"
            retQ == entity.fqn -> if (ret!!.isMarkedNullable || javaFn) "$head = queryOne($q, $argsArray)"
                else "$head = queryOne($q, $argsArray) ?: throw io.kest.orm.EntityNotFoundException(\"${entity.simpleName.asString()} not found\")"
            else -> throw IllegalArgumentException("a find method must return List<${entity.simpleName.asString()}> or ${entity.simpleName.asString()}?")
        }
    }
}

/**
 * A derived find that returns [io.kest.orm.Projection] rows of the named [columns]. The query carries the columns, and the generated method reads
 * only those (`projectedList`, `projectedPage`, ... in the base repository). Compile-time checks: the names are properties, the verb is a find,
 * the result is a projection, and no @QueryCache (the cache holds whole entities).
 */
private fun projectedMethod(
    fn: KSFunctionDeclaration, head: String, ret: KSType?, retQ: String, toRet: String, entity: KSClassDeclaration,
    qparams: List<String>, pageParam: String?, sortParam: String?, columns: List<String>, props: List<String>,
    relationProps: Map<String, RelNode>, cacheSpec: String?, queries: MutableList<String>, argsArray: String,
): String {
    val name = fn.simpleName.asString()
    val entityName = entity.simpleName.asString()
    if (columns.isEmpty()) throw IllegalArgumentException("@Select on '$name' names no column")
    columns.firstOrNull { it !in props }?.let { throw IllegalArgumentException("@Select on '$name' names '$it', which is not a property of $entityName. Properties: ${props.joinToString()}") }
    if (cacheSpec != null) throw IllegalArgumentException("@QueryCache is not supported with @Select on '$name': the cache holds whole entities")
    val d = parseName(name, props)
    if (d.verb !in setOf("find", "read", "get", "query")) throw IllegalArgumentException("@Select on '$name': only a find method returns columns, and a ${d.verb} method does not")
    val (cond, order, limit, used) = buildQuery(d, props, relationProps, qparams.size)
    if (used != qparams.size) throw IllegalArgumentException("the name '$name' needs $used argument(s) but the method declares ${qparams.size}" + if (pageParam != null || sortParam != null) " (not counting the Pageable or Sort)" else "")
    val q = "Q${queries.size}"
    queries += "io.kest.orm.Query(where = $cond, order = $order, limit = $limit, select = listOf(${columns.joinToString { kstr(it) }}))"
    val projection = "io.kest.orm.Projection"
    val element = ret?.arguments?.firstOrNull()?.type?.resolve()?.declaration?.qualifiedName?.asString()
    val lists = setOf("kotlin.collections.List", "kotlin.collections.Collection", "kotlin.collections.Iterable", "java.util.List")
    return when {
        retQ == "io.kest.core.Page" && element == projection -> if (pageParam != null) "$head = projectedPage($q, $argsArray, $pageParam)"
            else throw IllegalArgumentException("a @Select method returning a Page needs a Pageable parameter")
        retQ == "io.kest.core.Slice" && element == projection -> if (pageParam != null) "$head = projectedSlice($q, $argsArray, $pageParam)"
            else throw IllegalArgumentException("a @Select method returning a Slice needs a Pageable parameter")
        retQ in lists && element == projection -> when {
            pageParam != null -> "$head = projectedPagedList($q, $argsArray, $pageParam)$toRet"
            sortParam != null -> "$head = projectedSortedList($q, $argsArray, $sortParam)$toRet"
            else -> "$head = projectedList($q, $argsArray)$toRet"
        }
        retQ == projection -> if (ret!!.isMarkedNullable) "$head = projectedOne($q, $argsArray)"
            else "$head = projectedOne($q, $argsArray) ?: throw io.kest.orm.EntityNotFoundException(\"$entityName not found\")"
        else -> throw IllegalArgumentException("a @Select method must return List<Projection<$entityName>>, Page<Projection<$entityName>>, Slice<Projection<$entityName>> or Projection<$entityName>?")
    }
}

private val VERBS = listOf("find", "read", "get", "query", "count", "exists", "delete", "remove")

private fun parseName(name: String, props: List<String>): Derived {
    val verb = VERBS.firstOrNull { name.startsWith(it) && (name.length == it.length || name[it.length].isUpperCase()) }
        ?: throw IllegalArgumentException("cannot derive a query from '$name'. Start with find/read/get/query/count/exists/delete, or use @NativeQuery")
    val rest = name.substring(verb.length)
    val by = Regex("By(?=[A-Z]|$)").find(rest)
        ?: throw IllegalArgumentException("cannot derive a query from '$name': expected '${verb}By<Property>'")
    val norm = when (verb) { "read", "get", "query" -> "find"; "remove" -> "delete"; else -> verb }
    return Derived(norm, rest.substring(0, by.range.first) + "|" + rest.substring(by.range.last + 1), 0)
}

private class Built(val cond: String, val order: String, val limit: String, val used: Int) {
    operator fun component1() = cond; operator fun component2() = order; operator fun component3() = limit; operator fun component4() = used
}

private val OPS = listOf(
    "IsNotNull" to ("IS_NOT_NULL" to 0), "NotNull" to ("IS_NOT_NULL" to 0), "IsNull" to ("IS_NULL" to 0), "Null" to ("IS_NULL" to 0),
    "GreaterThanEqual" to ("GE" to 1), "LessThanEqual" to ("LE" to 1), "GreaterThan" to ("GT" to 1), "LessThan" to ("LT" to 1),
    "After" to ("GT" to 1), "Before" to ("LT" to 1), "Between" to ("BETWEEN" to 2),
    "NotIn" to ("NOT_IN" to 1), "In" to ("IN" to 1),
    "StartingWith" to ("STARTS_WITH" to 1), "StartsWith" to ("STARTS_WITH" to 1), "EndingWith" to ("ENDS_WITH" to 1), "EndsWith" to ("ENDS_WITH" to 1),
    "Containing" to ("CONTAINS" to 1), "Contains" to ("CONTAINS" to 1), "Like" to ("LIKE" to 1),
    "IsNot" to ("NE" to 1), "Not" to ("NE" to 1), "Equals" to ("EQ" to 1), "Is" to ("EQ" to 1),
    "True" to ("TRUE" to 0), "False" to ("FALSE" to 0),
)

private fun buildQuery(d: Derived, props: List<String>, relationProps: Map<String, RelNode>, paramCount: Int): Built {
    val (head, tail) = d.query.split("|", limit = 2)
    // head is e.g. "" / "First" / "Top3" / "AllUsers" (ignored words); first/top set the limit
    val limit = Regex("(?:First|Top)(\\d*)").find(head)?.let { it.groupValues[1].ifEmpty { "1" } }
    val orderIdx = tail.indexOf("OrderBy")
    val pred = if (orderIdx >= 0) tail.substring(0, orderIdx) else tail
    val orderText = if (orderIdx >= 0) tail.substring(orderIdx + "OrderBy".length) else ""

    var next = 0
    fun resolveIn(p: String, ownProps: List<String>, rels: Map<String, RelNode>): String? {
        if (p in ownProps) return p
        for ((rel, node) in rels) if (p.startsWith(rel) && p.length > rel.length) {
            val rest = p.substring(rel.length).replaceFirstChar { it.lowercase() }
            resolveIn(rest, node.props, node.rels)?.let { return "$rel.$it" }
        }
        return null
    }
    fun resolve(text: String): String? = resolveIn(text.replaceFirstChar { it.lowercase() }, props, relationProps)
    fun property(text: String): String = resolve(text) ?: throw IllegalArgumentException("'$text' is not a property or a property of a relation. Properties: ${props.joinToString()}" + if (relationProps.isEmpty()) "" else "; relations: ${relationProps.keys.joinToString()}")
    fun clause(text: String): String {
        if (text.isEmpty()) throw IllegalArgumentException("empty condition in the method name")
        val (opName, prop) = OPS.firstOrNull { text.endsWith(it.first) && text.length > it.first.length && resolve(text.removeSuffix(it.first)) != null }
            ?.let { it.second to text.removeSuffix(it.first) } ?: (("EQ" to 1) to text)
        val (op, n) = opName
        val arg = if (n == 0) -1 else next
        next += n
        return "io.kest.orm.Cmp(${kstr(property(prop))}, io.kest.orm.Op.$op${if (n == 0) "" else ", $arg"})"
    }
    val orGroups = if (pred.isEmpty()) emptyList() else pred.split(Regex("(?<=[a-z0-9])Or(?=[A-Z])"))
    val groups = orGroups.map { g -> g.split(Regex("(?<=[a-z0-9])And(?=[A-Z])")).map(::clause) }
    val cond = when {
        groups.isEmpty() -> "null"
        groups.size == 1 && groups[0].size == 1 -> groups[0][0]
        groups.size == 1 -> "io.kest.orm.And(listOf(${groups[0].joinToString(", ")}))"
        else -> "io.kest.orm.Or(listOf(${groups.joinToString(", ") { g -> if (g.size == 1) g[0] else "io.kest.orm.And(listOf(${g.joinToString(", ")}))" }}))"
    }
    val orders = if (orderText.isEmpty()) emptyList() else Regex("([A-Z][a-z0-9]*(?:[A-Z][a-z0-9]*)*?)(Asc|Desc)(?=[A-Z]|$)").findAll(orderText).map { it.groupValues[1] to (it.groupValues[2] == "Desc") }.toList()
        .ifEmpty { listOf(orderText to false) }
    val order = if (orders.isEmpty()) "emptyList()" else orders.joinToString(", ", "listOf(", ")") { (p, desc) -> "io.kest.orm.Order(${kstr(property(p))}, $desc)" }
    return Built(cond, order, limit ?: "null", next)
}

/** The `ColumnMeta(...)` expression of a stored column, as the generated objects spell it. */
internal fun columnMeta(c: Col): String = "ColumnMeta(${kstr(c.column)}, ${kstr(c.property)}, ColumnType.${c.type}, nullable = ${c.nullable && !c.id}, id = ${c.id}, version = ${c.version}, unique = ${c.unique}" +
    (if (c.sqlType.isNotEmpty()) ", sqlType = ${kstr(c.sqlType)}" else "") + (if (c.length != 0) ", length = ${c.length}" else "") +
    (if (c.precision != 0) ", precision = ${c.precision}" else "") + (if (c.scale != 0) ", scale = ${c.scale}" else "") +
    (if (c.default.isNotEmpty()) ", default = ${kstr(c.default)}" else "") + (if (c.comment.isNotEmpty()) ", comment = ${kstr(c.comment)}" else "") +
    (if (c.indexed) ", index = true" else "") + (if (!c.select) ", select = false" else "") + (if (!c.insert) ", insert = false" else "") + (if (!c.update) ", update = false" else "") +
    (if (c.sqlKind.isNotEmpty()) ", sqlKind = ${kstr(c.sqlKind)}" else "") + (if (c.createDate) ", createDate = true" else "") + (if (c.updateDate) ", updateDate = true" else "") + (if (c.deleteDate) ", deleteDate = true" else "") + ")"

/** The header every generated object file starts with. */
internal fun StringBuilder.fileHeader(pkg: String) {
    appendLine("// Generated by kest-processor. Do not edit.")
    appendLine("@file:Suppress(\"ClassName\", \"UNCHECKED_CAST\", \"USELESS_ELSE_IN_WHEN\")")
    if (pkg.isNotEmpty()) appendLine("package $pkg")
    appendLine()
    appendLine("import io.kest.orm.ColumnMeta")
    appendLine("import io.kest.orm.ColumnType")
    appendLine("import io.kest.orm.EntityMeta")
    appendLine("import io.kest.orm.IdStrategy")
    appendLine("import io.kest.orm.RowReader")
    appendLine("import io.kest.orm.RowWriter")
    appendLine()
}
