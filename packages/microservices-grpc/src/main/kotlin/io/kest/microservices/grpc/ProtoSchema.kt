package io.kest.microservices.grpc

import com.squareup.wire.schema.EnumType
import com.squareup.wire.schema.Location
import com.squareup.wire.schema.MessageType
import com.squareup.wire.schema.ProtoType
import com.squareup.wire.schema.Schema
import com.squareup.wire.schema.SchemaLoader
import com.squareup.wire.schema.Service
import okio.ByteString
import okio.ByteString.Companion.decodeBase64
import java.io.File
import java.nio.file.FileSystems

/**
 * `.proto` files read at runtime, like NestJS' `protoLoader`: no code generation and no `protoc`. Messages travel as maps with the proto field
 * names; this class converts between those maps and the protobuf wire format, coercing JSON-ish values (a Long for an int32...) to what each field needs.
 */
class ProtoSchema private constructor(val schema: Schema) {
    private val adapters = WireAdapters(schema)

    fun services(): List<Service> = schema.protoFiles.flatMap { it.services }

    // Wire maps google.protobuf.Empty to a Kotlin Unit adapter, which cannot take a map: it has no fields, so it is zero bytes and an empty map
    fun encode(type: ProtoType, value: Map<String, Any?>): ByteArray = if (type == EMPTY) ByteArray(0) else adapters.adapter(type).encode(coerce(type, value))

    @Suppress("UNCHECKED_CAST")
    fun decode(type: ProtoType, bytes: ByteArray): Map<String, Any?> =
        if (type == EMPTY) emptyMap() else jsonify(adapters.adapter(type).decode(bytes)) as Map<String, Any?>

    private fun coerce(type: ProtoType, value: Map<String, Any?>): Map<String, Any?> {
        val message = schema.getType(type) as? MessageType ?: return value
        val out = LinkedHashMap<String, Any?>()
        for (f in message.fieldsAndOneOfFields) {
            val v = value[f.name] ?: value[f.jsonName] ?: continue
            val ft = f.type ?: continue
            out[f.name] = when {
                ft.isMap -> (v as Map<*, *>).entries.associate { (k, x) -> scalar(ft.keyType!!, k) to scalar(ft.valueType!!, x) }
                f.isRepeated -> (v as List<*>).map { scalar(ft, it) }
                else -> scalar(ft, v)
            }
        }
        return out
    }

    @Suppress("UNCHECKED_CAST")
    private fun scalar(t: ProtoType, v: Any?): Any? = when (t) {
        ProtoType.INT32, ProtoType.SINT32, ProtoType.UINT32, ProtoType.FIXED32, ProtoType.SFIXED32 -> (v as Number).toInt()
        ProtoType.INT64, ProtoType.SINT64, ProtoType.UINT64, ProtoType.FIXED64, ProtoType.SFIXED64 -> (v as? Number)?.toLong() ?: v.toString().toLong()
        ProtoType.FLOAT -> (v as Number).toFloat()
        ProtoType.DOUBLE -> (v as Number).toDouble()
        ProtoType.BOOL -> v as Boolean
        ProtoType.STRING -> v.toString()
        ProtoType.BYTES -> if (v is ByteString) v else (v as String).decodeBase64() ?: throw IllegalArgumentException("bytes fields are sent as base64 text")
        else -> when (schema.getType(t)) { is MessageType -> coerce(t, v as Map<String, Any?>); is EnumType -> v; else -> v }
    }

    /** Protobuf values to JSON-friendly ones: bytes become base64 text, everything else stays. */
    private fun jsonify(v: Any?): Any? = when (v) {
        is ByteString -> v.base64()
        is Map<*, *> -> v.entries.associate { (k, x) -> k.toString() to jsonify(x) }
        is List<*> -> v.map(::jsonify)
        is Enum<*> -> v.name
        null, is String, is Boolean, is Number -> v
        else -> v.toString()
    }

    companion object {
        internal val EMPTY: ProtoType = ProtoType.get("google.protobuf.Empty")

        /** `ProtoSchema.load("src/main/proto/hello.proto")`. Imports resolve relative to each file's folder. */
        /**
         * A schema from `.proto` text, for a schema that was generated rather than written ([io.kest.microservices.grpc.useGrpc] does this when given no schema).
         * The text is written to a temporary folder and loaded as a file, so its imports resolve the same way.
         */
        @JvmStatic @JvmOverloads fun parse(text: String, fileName: String = "service.proto"): ProtoSchema {
            val dir = java.nio.file.Files.createTempDirectory("kest-proto").toFile().also { it.deleteOnExit() }
            val file = File(dir, fileName).also { it.writeText(text); it.deleteOnExit() }
            return load(file.path)
        }

        @JvmStatic fun load(vararg files: String): ProtoSchema {
            val loader = SchemaLoader(FileSystems.getDefault())
            // A root folder plus the file name inside it: Wire then does not insist that the folder layout mirrors the proto package.
            loader.initRoots(files.map { File(it).absoluteFile.let { f -> Location.get(f.parentFile.path, f.name) } }, emptyList())
            return ProtoSchema(loader.loadSchema())
        }
    }
}
