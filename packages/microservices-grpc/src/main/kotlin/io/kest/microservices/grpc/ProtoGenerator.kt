package io.kest.microservices.grpc

import io.kest.core.BoundMethod
import io.kest.core.Container
import io.kest.core.methodsWith
import java.io.File
import kotlin.reflect.KClass
import kotlin.reflect.KType
import kotlin.reflect.full.memberProperties
import kotlin.reflect.full.primaryConstructor

/** The service a `@GrpcMethod` handler serves: its `service` name, else its class name without a trailing `Service` / `Controller`. Shared by [ProtoGenerator] and [grpc]. */
internal fun grpcServiceName(h: BoundMethod<GrpcMethod>): String =
    h.annotation.service.ifEmpty { (h.owner.simpleName ?: "").removeSuffix("Service").removeSuffix("Controller") }

/** The rpc a handler serves: its `method` name, else the function name capitalised. Shared by [ProtoGenerator] and [grpc]. */
internal fun grpcRpcName(h: BoundMethod<GrpcMethod>): String =
    h.annotation.method.ifEmpty { h.method.name.replaceFirstChar { it.uppercase() } }

/**
 * Writes the `.proto` file for the `@GrpcMethod` handlers in a container, the way [io.kest.graphql.SdlGenerator] writes the GraphQL schema from `@Query` methods.
 * Each service becomes a `service` with one `rpc` per handler; the request and response classes become `message`s and the enums `enum`s.
 *
 * Mapping: `String` → `string`, `Int` → `int32`, `Long` → `int64`, `Double` / `Float` / `Boolean` as their proto names, `ByteArray` → `bytes`;
 * `UUID`, `BigDecimal` and the `java.time` types → `string` (their text form). A `List` / `Iterable` / array → `repeated`, a `Map` → `map<K, V>`,
 * a nullable scalar or enum → `optional`. A class becomes a message whose fields are its primary-constructor properties in order, numbered from 1,
 * named exactly as the Kotlin properties: the JSON mapping then round-trips the same names through [ProtoSchema] and the application's codec.
 *
 * Streaming follows the signature: a `Sequence`, `Iterable`, `Iterator` or `List` parameter is a client stream, and the same kinds of return value
 * are a server stream. A handler without a request, or returning `Unit`, uses `google.protobuf.Empty`. `GrpcMetadata` parameters are not part of the message.
 *
 * ```
 * ProtoGenerator.writeTo(File("src/main/proto/greeter.proto"), container, packageName = "demo")
 * ```
 * Unsupported types (`Any`, a bare `Page<T>`, a list of lists, a `String` rpc argument) are refused with the name of the type, rather than written wrongly.
 */
object ProtoGenerator {
    /**
     * The `.proto` text for [container]'s `@GrpcMethod` handlers. Pass [resolvers] to take only those classes (empty means all), and [packageName] for the proto
     * `package` (empty means none). Gives the same service and rpc names the server uses, so the generated file serves those handlers.
     */
    @JvmOverloads
    fun generate(container: Container, resolvers: Collection<KClass<*>> = emptyList(), packageName: String = ""): String {
        val handlers = container.methodsWith<GrpcMethod>().filter { resolvers.isEmpty() || it.owner in resolvers }
        require(handlers.isNotEmpty()) { "No @GrpcMethod handlers to generate a .proto file from" }
        val types = TypeTable()
        val services = LinkedHashMap<String, MutableList<String>>()
        for (h in handlers) {
            val service = grpcServiceName(h); val rpc = grpcRpcName(h)
            val rpcs = services.getOrPut(service) { ArrayList() }
            require(rpcs.none { it.contains(" $rpc(") }) { "Two @GrpcMethod handlers serve $service/$rpc" }
            val request = h.method.params.firstOrNull { it.type.classifier != GrpcMetadata::class }
            val (reqStream, reqType) = when {
                request == null -> false to EMPTY
                isStream(request.type) -> true to types.rpcMessage(element(request.type), "${h.owner.simpleName}.${h.method.name} argument")
                else -> false to types.rpcMessage(request.type, "${h.owner.simpleName}.${h.method.name} argument")
            }
            val ret = h.method.returnType
            val (resStream, resType) = when {
                ret == null || ret.classifier == Unit::class || ret.classifier == Nothing::class -> false to EMPTY
                isStream(ret) -> true to types.rpcMessage(element(ret), "${h.owner.simpleName}.${h.method.name} return value")
                else -> false to types.rpcMessage(ret, "${h.owner.simpleName}.${h.method.name} return value")
            }
            if (reqType == EMPTY || resType == EMPTY) types.usesEmpty = true
            rpcs += "  rpc $rpc(${if (reqStream) "stream " else ""}$reqType) returns (${if (resStream) "stream " else ""}$resType);"
        }
        return buildString {
            appendLine("syntax = \"proto3\";")
            if (packageName.isNotBlank()) appendLine("package $packageName;")
            appendLine()
            if (types.usesEmpty) appendLine("import \"google/protobuf/empty.proto\";\n")
            types.render(this)
            for ((name, rpcs) in services) appendLine("service $name {\n${rpcs.joinToString("\n")}\n}\n")
        }.trimEnd() + "\n"
    }

    /** Writes [generate]'s output to [file], creating its folders. */
    @JvmOverloads
    fun writeTo(file: File, container: Container, resolvers: Collection<KClass<*>> = emptyList(), packageName: String = "") {
        file.absoluteFile.parentFile?.mkdirs()
        file.writeText(generate(container, resolvers, packageName))
    }

    private const val EMPTY = "google.protobuf.Empty"
    private val STREAMS = setOf(Sequence::class, Iterable::class, Iterator::class, List::class, java.util.stream.Stream::class)

    private fun isStream(t: KType): Boolean = (t.classifier as? KClass<*>)?.let { it in STREAMS } == true
    private fun element(t: KType): KType = t.arguments.firstOrNull()?.type ?: throw IllegalArgumentException("A streaming rpc needs a typed element, not $t")

    /** Every message and enum the file needs, in the order they are first seen, with the names they must not share. */
    private class TypeTable {
        var usesEmpty = false
        private sealed interface Def { val name: String }
        private class Enum(override val name: String, val values: List<String>) : Def
        private class Message(override val name: String) : Def { val fields = ArrayList<String>() }
        private val defs = LinkedHashMap<KClass<*>, Def>()
        private val claimed = HashMap<String, KClass<*>>()
        private val enumValues = HashMap<String, String>()

        /** A message type for an rpc argument or result: only data classes qualify. */
        fun rpcMessage(t: KType, where: String): String {
            val c = t.classifier as? KClass<*> ?: unsupported(t, where)
            require(scalar(c) == null && !c.java.isEnum && !isCollection(c) && !isMap(c)) { "The rpc $where is ${c.simpleName}: an rpc takes and returns a class (a protobuf message), not a plain value" }
            return messageOf(c)
        }

        private fun claim(name: String, c: KClass<*>) {
            val other = claimed[name]
            require(other == null || other == c) { "Two classes are both named $name: rename one (a .proto file cannot hold both)" }
            claimed[name] = c
        }

        private fun messageOf(c: KClass<*>): String {
            defs[c]?.let { return it.name }
            require(c != Any::class) { "A value of type Any has no protobuf form: give it a class, a list, a map or a scalar type" }
            val name = c.simpleName ?: throw IllegalArgumentException("An anonymous class cannot be a protobuf message")
            claim(name, c)
            val message = Message(name)
            defs[c] = message
            var number = 1
            for ((prop, type) in propertiesOf(c)) message.fields += field(prop, type, number++)
            return name
        }

        private fun enumOf(c: KClass<*>): String {
            defs[c]?.let { return it.name }
            val name = c.simpleName ?: throw IllegalArgumentException("An anonymous enum cannot be a protobuf enum")
            claim(name, c)
            val values = c.java.enumConstants.map { (it as kotlin.Enum<*>).name }
            // proto3 scopes an enum's values to the package, so two enums cannot share a constant name
            for (v in values) {
                val owner = enumValues[v]
                require(owner == null || owner == name) { "The constant $v is in both $owner and $name: a .proto package cannot hold both (rename one)" }
                enumValues[v] = name
            }
            defs[c] = Enum(name, values)
            return name
        }

        /** One field line: `repeated Item items = 2;`, `optional string note = 3;`, `map<string, Item> byId = 4;`. */
        private fun field(prop: String, t: KType, number: Int): String {
            val c = t.classifier as? KClass<*> ?: unsupported(t, prop)
            return when {
                isMap(c) -> {
                    val key = t.arguments.getOrNull(0)?.type ?: unsupported(t, prop)
                    val value = t.arguments.getOrNull(1)?.type ?: unsupported(t, prop)
                    val keyClass = key.classifier as? KClass<*> ?: unsupported(t, prop)
                    require(scalar(keyClass) != null && keyClass != ByteArray::class) { "Map keys in $prop must be a scalar (String, Int, Long...), not ${keyClass.simpleName}" }
                    "map<${scalar(keyClass)}, ${typeOf(value, prop)}> $prop = $number;"
                }
                isCollection(c) -> "repeated ${typeOf(t.arguments.firstOrNull()?.type ?: unsupported(t, prop), prop)} $prop = $number;"
                else -> {
                    val type = typeOf(t, prop)
                    val optional = t.isMarkedNullable && (scalar(c) != null || c.java.isEnum)
                    "${if (optional) "optional " else ""}$type $prop = $number;"
                }
            }
        }

        private fun typeOf(t: KType, where: String): String {
            val c = t.classifier as? KClass<*> ?: unsupported(t, where)
            scalar(c)?.let { return it }
            if (c.java.isEnum) return enumOf(c)
            require(!isCollection(c) && !isMap(c)) { "$where: a list or map cannot sit directly inside another list or map ($t)" }
            return messageOf(c)
        }

        fun render(out: StringBuilder) {
            for (def in defs.values) when (def) {
                is Enum -> out.appendLine("enum ${def.name} {\n" + def.values.withIndex().joinToString("") { (i, v) -> "  $v = $i;\n" } + "}\n")
                is Message -> out.appendLine("message ${def.name} {\n" + def.fields.joinToString("") { "  $it\n" } + "}\n")
            }
        }

        private fun scalar(c: KClass<*>): String? = when {
            c == String::class || c == CharSequence::class -> "string"
            c == Int::class || c == Short::class || c == Byte::class -> "int32"
            c == Long::class -> "int64"
            c == Double::class -> "double"
            c == Float::class -> "float"
            c == Boolean::class -> "bool"
            c == ByteArray::class -> "bytes"
            c.java.name in TEXT_TYPES -> "string"
            else -> null
        }

        private fun isCollection(c: KClass<*>) = Iterable::class.java.isAssignableFrom(c.java) || c.java.isArray && c != ByteArray::class
        private fun isMap(c: KClass<*>) = Map::class.java.isAssignableFrom(c.java)

        private fun unsupported(t: KType, where: String): Nothing =
            throw IllegalArgumentException("Cannot map $t ($where) to a protobuf type: use a class, a list, a map or a scalar (Any and unbounded generics have no .proto form)")

        private companion object {
            val TEXT_TYPES = setOf("java.util.UUID", "java.math.BigDecimal", "java.time.Instant", "java.time.OffsetDateTime", "java.time.LocalDate", "java.time.LocalDateTime")
        }
    }

    /** Constructor properties in declaration order; a class without one uses its declared properties. */
    private fun propertiesOf(c: KClass<*>): List<Pair<String, KType>> =
        c.primaryConstructor?.parameters?.mapNotNull { p -> p.name?.let { it to p.type } }
            ?: c.memberProperties.map { it.name to it.returnType }
}
