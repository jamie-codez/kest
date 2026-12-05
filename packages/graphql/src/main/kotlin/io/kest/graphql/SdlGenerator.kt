package io.kest.graphql

import io.kest.core.Container
import io.kest.core.methodsWith
import kotlin.reflect.KClass
import kotlin.reflect.KType

/**
 * Code-first: builds the schema (SDL) from your resolvers and the classes they use, so the same Kotlin classes serve REST, validation and GraphQL. Leave `schema` blank and
 * `useGraphQL { }` generates it, or print it with `SdlGenerator.generate(container)` to review or commit it.
 *
 * `@Query`, `@Mutation` and `@Subscription` methods become fields of the root types (parameters become arguments); `@ResolveField("Type")` methods add fields to a type.
 * Data classes become object types (or `input` types where used as arguments), enums become enums, lists become `[T!]`, a Kotlin `?` is a nullable field,
 * `Long`, `Instant`, `LocalDate`, `BigDecimal`, `UUID` and `Map` use the ready-made scalars, a property or argument called `id` is `ID`, and a `Page<T>` becomes a page type with its totals.
 * Interfaces and unions are not generated: write those in an SDL schema.
 */
object SdlGenerator {
    /**
     * The schema for [container]'s resolvers. Pass [resolvers] to build it from only those resolver classes (NestJS `GraphQLSchemaFactory.create([...])`);
     * the types they use are included, and nothing else. Empty means every resolver in the container.
     */
    fun generate(container: Container, resolvers: Collection<KClass<*>> = emptyList()): String {
        val b = Builder()
        fun owned(m: io.kest.core.BoundMethod<*>) = resolvers.isEmpty() || m.owner in resolvers
        val queries = container.methodsWith<Query>().filter { owned(it) }; val mutations = container.methodsWith<Mutation>().filter { owned(it) }
        val subscriptions = container.methodsWith<Subscription>().filter { owned(it) }; val fields = container.methodsWith<ResolveField>().filter { owned(it) }
        fun root(name: String, ms: List<io.kest.core.BoundMethod<*>>, nameOf: (io.kest.core.BoundMethod<*>) -> String, unwrap: Boolean = false): String? {
            if (ms.isEmpty()) return null
            return "type $name {\n" + ms.joinToString("\n") { m -> "  " + b.field(nameOf(m), m.method.params.filter { p -> p.type.classifier != graphql.schema.DataFetchingEnvironment::class && p.type.classifier != org.dataloader.DataLoader::class }, m.method.returnType, unwrap) } + "\n}"
        }
        val q = root("Query", queries, { it.annotation.let { a -> (a as Query).value }.ifEmpty { it.method.name } })
        val m = root("Mutation", mutations, { (it.annotation as Mutation).value.ifEmpty { it.method.name } })
        val s = root("Subscription", subscriptions, { (it.annotation as Subscription).value.ifEmpty { it.method.name } }, unwrap = true)
        for (f in fields) { val a = f.annotation as ResolveField; b.addField(a.type, a.field.ifEmpty { f.method.name }, f.method.params.drop(1).filter { p -> p.type.classifier != graphql.schema.DataFetchingEnvironment::class && p.type.classifier != org.dataloader.DataLoader::class }, f.method.returnType) }
        return buildString {
            fun desc(n: String) = b.descriptions[n]?.let { quote(it) + "\n" } ?: ""
            b.scalars.sorted().forEach { appendLine("scalar $it") }
            if (b.scalars.isNotEmpty()) appendLine()
            b.enums.forEach { (n, v) -> appendLine("enum $n { ${v.joinToString(" ")} }") }
            b.interfaces.forEach { (n, fs) -> appendLine(desc(n) + "interface $n {\n" + fs.values.joinToString("\n") { "  $it" } + "\n}\n") }
            b.unions.forEach { (n, ms) -> appendLine(desc(n) + "union $n = " + ms.joinToString(" | ") + "\n") }
            b.objects.forEach { (n, fs) -> appendLine(desc(n) + "type $n" + (b.implements[n]?.let { " implements " + it.joinToString(" & ") } ?: "") + " {\n" + fs.values.joinToString("\n") { "  $it" } + "\n}\n") }
            b.inputs.forEach { (n, fs) -> appendLine(desc(n) + "input $n {\n" + fs.joinToString("\n") { "  $it" } + "\n}\n") }
            listOfNotNull(q, m, s).forEach { appendLine(it); appendLine() }
        }.trim() + "\n"
    }

    private fun gqlName(c: KClass<*>): String = c.java.getAnnotation(GqlType::class.java)?.name?.ifEmpty { null } ?: c.java.simpleName
    private fun quote(t: String) = "\"" + t.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", " ") + "\""

    private class Builder {
        val scalars = LinkedHashSet<String>(); val enums = LinkedHashMap<String, List<String>>()
        val objects = LinkedHashMap<String, LinkedHashMap<String, String>>(); val inputs = LinkedHashMap<String, List<String>>()
        val interfaces = LinkedHashMap<String, LinkedHashMap<String, String>>(); val unions = LinkedHashMap<String, List<String>>()
        val implements = HashMap<String, MutableList<String>>(); val descriptions = HashMap<String, String>()
        private val pending = ArrayDeque<Triple<KClass<*>, String, String>>()     // class, type name, kind: object | input | interface | union

        /** The arguments of a field: each named by its `@GqlArg` if it has one; an `@ArgsType` parameter contributes the fields of its class instead. */
        private fun args(params: List<io.kest.core.ParamRef>): String {
            val items = params.flatMap { argItems(it) }
            return if (items.isEmpty()) "" else "(" + items.joinToString(", ") + ")"
        }

        private fun argItems(p: io.kest.core.ParamRef): List<String> {
            val c = p.type.classifier as? KClass<*>
            if (c != null && c.java.isAnnotationPresent(GqlArgs::class.java)) {
                return gqlProps(c).map { prop ->
                    val f = prop.annotations.firstNotNullOfOrNull { it as? GqlField }
                    "${prop.sdlName}: " + typed(prop.type, input = true, name = prop.sdlName, override = f?.type.orEmpty(), forceNullable = prop.optional || f?.nullable == true)
                }
            }
            val a = p.annotations.firstNotNullOfOrNull { it as? GqlArg }
            val n = gqlArgName(p)
            return listOf("$n: " + typed(p.type, input = true, name = n, override = a?.type.orEmpty(), forceNullable = false))
        }

        /**
         * The GraphQL type of a field or argument. An [override] is the named type written by the user (`Int`, `ID`, `[Post]`): it takes `!` unless the value
         * is nullable, and a string that already has a `!` is used as written. Without one, the type is inferred from the Kotlin type.
         */
        private fun typed(t: KType, input: Boolean, name: String, override: String, forceNullable: Boolean): String {
            val nullable = t.isMarkedNullable || forceNullable
            return when {
                override.isNotEmpty() -> if ("!" in override || nullable) override else "$override!"
                nullable -> named(t, input, name)
                else -> ref(t, input, name)
            }
        }

        fun field(name: String, params: List<io.kest.core.ParamRef>, ret: KType?, unwrapPublisher: Boolean): String {
            val r = ret ?: throw IllegalArgumentException("Cannot generate the schema: $name has no return type")
            val rt = if (unwrapPublisher && (r.classifier as? KClass<*>)?.java?.name == "org.reactivestreams.Publisher") r.arguments.first().type!! else r
            return "$name${args(params)}: ${ref(rt, input = false, name = name)}".also { drain() }
        }
        fun addField(type: String, name: String, params: List<io.kest.core.ParamRef>, ret: KType?) {
            objects.getOrPut(type) { LinkedHashMap() }.putIfAbsent(name, "$name${args(params)}: ${ref(ret!!, false, name)}"); drain()
        }
        private fun drain() { while (pending.isNotEmpty()) { val (c, n, kind) = pending.removeFirst(); define(c, n, kind) } }

        private fun ref(t: KType, input: Boolean, name: String): String { val base = named(t, input, name); return if (t.isMarkedNullable) base else "$base!" }
        private fun need(c: KClass<*>, name: String, kind: String, known: Boolean) { if (!known) { when (kind) { "input" -> inputs[name] = emptyList(); "object" -> objects.putIfAbsent(name, LinkedHashMap()); "interface" -> interfaces.putIfAbsent(name, LinkedHashMap()); "union" -> unions[name] = emptyList() }; pending += Triple(c, name, kind) } }
        private fun named(t: KType, input: Boolean, name: String): String {
            val c = t.classifier as? KClass<*> ?: return "JSON".also { scalars += it }
            val j = c.java
            return when {
                c == String::class -> if (name == "id") "ID" else "String"
                c == Int::class || c == Short::class || c == Byte::class -> "Int"
                c == Long::class -> "Long".also { scalars += it }
                c == Double::class || c == Float::class -> "Float"; c == Boolean::class -> "Boolean"
                j == java.math.BigDecimal::class.java -> "BigDecimal".also { scalars += it }; j == java.util.UUID::class.java -> "UUID".also { scalars += it }
                j == java.time.Instant::class.java || j == java.time.OffsetDateTime::class.java -> "DateTime".also { scalars += it }; j == java.time.LocalDate::class.java -> "Date".also { scalars += it }
                c == Any::class || Map::class.java.isAssignableFrom(j) -> "JSON".also { scalars += it }
                j.isEnum -> { enums.putIfAbsent(j.simpleName, j.enumConstants.map { (it as Enum<*>).name }); j.simpleName }
                Iterable::class.java.isAssignableFrom(j) || j.isArray -> "[" + (t.arguments.firstOrNull()?.type?.let { ref(it, input, name) } ?: "JSON!".also { scalars += "JSON" }) + "]"
                j.name == "io.kest.core.Page" -> pageType(t.arguments.first().type!!)
                !input && j.isAnnotationPresent(GqlUnion::class.java) -> gqlName(c).also { need(c, it, "union", unions.containsKey(it)) }
                !input && j.isAnnotationPresent(GqlInterface::class.java) -> gqlName(c).also { need(c, it, "interface", interfaces.containsKey(it)) }
                else -> { val base = gqlName(c)
                    val exact = input && j.isAnnotationPresent(GqlInput::class.java)
                    val n = when {
                        exact -> j.getAnnotation(GqlInput::class.java).name.ifEmpty { base }
                        input && !base.endsWith("Input") -> base + "Input"
                        else -> base
                    }
                    need(c, n, if (input) "input" else "object", if (input) inputs.containsKey(n) else objects.containsKey(n)); n }
            }
        }
        private fun pageType(item: KType): String {
            val inner = (item.classifier as? KClass<*>)?.let { gqlName(it) } ?: "Item"; val n = inner + "Page"
            if (!objects.containsKey(n)) { scalars += "Long"; objects[n] = linkedMapOf("items" to "items: [${ref(item, false, "items")}]!", "page" to "page: Int!", "size" to "size: Int!", "total" to "total: Long!", "pages" to "pages: Int!", "hasNext" to "hasNext: Boolean!", "hasPrevious" to "hasPrevious: Boolean!") }
            return n
        }

        /** One field of an object or input type, named by its `@GqlField(name)` if it has one. */
        private fun fieldSdl(p: GqlProp, input: Boolean): String {
            val f = p.annotations.firstNotNullOfOrNull { it as? GqlField }; val n = p.sdlName
            val t = typed(p.type, input, n, override = f?.type.orEmpty(), forceNullable = f?.nullable == true)
            return (f?.description?.takeIf { it.isNotEmpty() }?.let { quote(it) + " " } ?: "") + "$n: $t" +(if (!input) f?.deprecated?.takeIf { it.isNotEmpty() }?.let { " @deprecated(reason: ${quote(it)})" } ?: "" else "")
        }
        private fun define(c: KClass<*>, name: String, kind: String) {
            val d = (c.java.getAnnotation(GqlType::class.java)?.description ?: c.java.getAnnotation(GqlInterface::class.java)?.description ?: c.java.getAnnotation(GqlUnion::class.java)?.description)?.takeIf { it.isNotEmpty() }
            if (d != null) descriptions[name] = d
            when (kind) {
                "input" -> inputs[name] = gqlProps(c).map { fieldSdl(it, true) }
                "interface" -> {
                    interfaces[name] = LinkedHashMap<String, String>().also { m -> gqlProps(c).forEach { m[it.sdlName] = fieldSdl(it, false) } }
                    val impls = c.java.getAnnotation(GqlInterface::class.java)!!.implementations.toList().ifEmpty { c.sealedSubclasses }
                    impls.forEach { k -> need(k, gqlName(k), "object", objects.containsKey(gqlName(k))) }
                }
                "union" -> {
                    val members = c.java.getAnnotation(GqlUnion::class.java)!!.members.toList().ifEmpty { c.sealedSubclasses }
                    if (members.isEmpty()) throw IllegalArgumentException("@GqlUnion on ${c.simpleName} has no members: list them in members = [...] or make the class sealed")
                    unions[name] = members.map { gqlName(it) }; members.forEach { k -> need(k, gqlName(k), "object", objects.containsKey(gqlName(k))) }
                }
                else -> {
                    val m = objects.getOrPut(name) { LinkedHashMap() }; gqlProps(c).forEach { m.putIfAbsent(it.sdlName, fieldSdl(it, false)) }
                    // interfaces this class implements
                    val ifaces = generateSequence(c.supertypes) { it.flatMap { s -> (s.classifier as? KClass<*>)?.supertypes ?: emptyList() }.takeIf { x -> x.isNotEmpty() } }.flatten().mapNotNull { it.classifier as? KClass<*> }.filter { it.java.isAnnotationPresent(GqlInterface::class.java) }.distinct().toList()
                    for (i in ifaces) { val iname = gqlName(i); implements.getOrPut(name) { ArrayList() }.let { if (iname !in it) it += iname }; need(i, iname, "interface", interfaces.containsKey(iname)) }
                }
            }
        }
    }
}
