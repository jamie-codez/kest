package io.kest.microservices.grpc

import com.google.protobuf.DescriptorProtos.DescriptorProto
import com.google.protobuf.DescriptorProtos.EnumDescriptorProto
import com.google.protobuf.DescriptorProtos.EnumOptions
import com.google.protobuf.DescriptorProtos.EnumValueDescriptorProto
import com.google.protobuf.DescriptorProtos.FieldDescriptorProto
import com.google.protobuf.DescriptorProtos.FileDescriptorProto
import com.google.protobuf.DescriptorProtos.MessageOptions
import com.google.protobuf.DescriptorProtos.MethodDescriptorProto
import com.google.protobuf.DescriptorProtos.OneofDescriptorProto
import com.google.protobuf.DescriptorProtos.ServiceDescriptorProto
import com.google.protobuf.Descriptors.FileDescriptor
import com.squareup.wire.Syntax
import com.squareup.wire.schema.EnumType
import com.squareup.wire.schema.MessageType
import com.squareup.wire.schema.ProtoFile
import com.squareup.wire.schema.ProtoType
import com.squareup.wire.schema.Schema

/**
 * Describes the `.proto` files as protobuf descriptors, so server reflection can answer for them. The schema is Wire's; reflection speaks
 * protobuf's `FileDescriptorProto`, so the two are converted here. Only used when reflection is on: a schema the conversion cannot
 * describe then fails at start, not on every server.
 *
 * Imports of the well-known types (`google/protobuf/empty.proto` and the like) resolve to protobuf's own descriptors. Any other import
 * that is not in the loaded files stays an unresolved placeholder, and the types that refer to it are still served by name.
 */
internal class ProtoDescriptors(private val schema: Schema) {
    private val built = HashMap<String, FileDescriptor>()

    /** The descriptor of the file with this path (its name in the schema), built with the files it imports. */
    fun file(path: String): FileDescriptor {
        built[path]?.let { return it }
        val pf = schema.protoFiles.firstOrNull { it.location.path == path } ?: return placeholder(path)
        val deps = pf.imports.map { dep ->
            WELL_KNOWN[dep]?.invoke() ?: if (schema.protoFiles.any { it.location.path == dep }) file(dep) else placeholder(dep)
        }
        val fd = FileDescriptor.buildFrom(fileProto(pf), deps.toTypedArray(), true)
        built[path] = fd
        return fd
    }

    /** The protobuf descriptor of a service of the schema, from the file it is declared in. */
    fun service(service: com.squareup.wire.schema.Service): com.google.protobuf.Descriptors.ServiceDescriptor {
        val pf = schema.protoFiles.first { file -> file.services.any { it === service } }
        return file(pf.location.path).findServiceByName(service.name)
    }

    private fun placeholder(path: String): FileDescriptor = FileDescriptor.buildFrom(FileDescriptorProto.newBuilder().setName(path).build(), emptyArray(), true)

    private fun fileProto(pf: ProtoFile): FileDescriptorProto {
        val b = FileDescriptorProto.newBuilder().setName(pf.location.path).setPackage(pf.packageName.orEmpty())
            .setSyntax(if (pf.syntax == Syntax.PROTO_3) "proto3" else "proto2")
        pf.imports.forEach(b::addDependency)
        pf.publicImports.forEach { b.addPublicDependency(pf.imports.indexOf(it)) }
        for (t in pf.types) when (t) {
            is MessageType -> b.addMessageType(messageProto(t))
            is EnumType -> b.addEnumType(enumProto(t))
            else -> Unit   // other declarations (extensions) are not described
        }
        for (s in pf.services) {
            val sb = ServiceDescriptorProto.newBuilder().setName(s.name)
            for (r in s.rpcs) sb.addMethod(MethodDescriptorProto.newBuilder().setName(r.name)
                .setInputType(".${r.requestType}").setOutputType(".${r.responseType}")
                .setClientStreaming(r.requestStreaming).setServerStreaming(r.responseStreaming))
            b.addService(sb)
        }
        return b.build()
    }

    private fun messageProto(mt: MessageType): DescriptorProto {
        val b = DescriptorProto.newBuilder().setName(mt.name)
        val nested = ArrayList<DescriptorProto>()
        for (f in mt.declaredFields) b.addField(fieldProto(mt, f, null, nested))
        mt.oneOfs.forEachIndexed { index, oneOf ->
            b.addOneofDecl(OneofDescriptorProto.newBuilder().setName(oneOf.name))
            for (f in oneOf.fields) b.addField(fieldProto(mt, f, index, nested))
        }
        for (t in mt.nestedTypes) when (t) {
            is MessageType -> nested += messageProto(t)
            is EnumType -> b.addEnumType(enumProto(t))
            else -> Unit
        }
        nested.forEach(b::addNestedType)
        return b.build()
    }

    /** A map field is a repeated field of a nested `...Entry` message with `key` and `value`, as protoc writes it. */
    private fun fieldProto(owner: MessageType, f: com.squareup.wire.schema.Field, oneOfIndex: Int?, nested: MutableList<DescriptorProto>): FieldDescriptorProto {
        val type = requireNotNull(f.type) { "field ${f.name} has no type" }
        val b = FieldDescriptorProto.newBuilder().setName(f.name).setNumber(f.tag).setJsonName(f.jsonName)
            .setLabel(if (type.isMap || f.isRepeated) FieldDescriptorProto.Label.LABEL_REPEATED else if (f.isRequired) FieldDescriptorProto.Label.LABEL_REQUIRED else FieldDescriptorProto.Label.LABEL_OPTIONAL)
        oneOfIndex?.let(b::setOneofIndex)
        if (type.isMap) {
            val entryName = f.name.split('_').joinToString("") { p -> p.replaceFirstChar { it.uppercase() } } + "Entry"
            nested += DescriptorProto.newBuilder().setName(entryName).setOptions(MessageOptions.newBuilder().setMapEntry(true))
                .addField(entryField("key", 1, type.keyType!!)).addField(entryField("value", 2, type.valueType!!)).build()
            return b.setType(FieldDescriptorProto.Type.TYPE_MESSAGE).setTypeName(".${owner.type}.$entryName").build()
        }
        scalarType(type)?.let { return b.setType(it).build() }
        return if (schema.getType(type) is EnumType) b.setType(FieldDescriptorProto.Type.TYPE_ENUM).setTypeName(".$type").build()
        else b.setType(FieldDescriptorProto.Type.TYPE_MESSAGE).setTypeName(".$type").build()
    }

    private fun entryField(name: String, number: Int, type: ProtoType): FieldDescriptorProto {
        val b = FieldDescriptorProto.newBuilder().setName(name).setNumber(number).setLabel(FieldDescriptorProto.Label.LABEL_OPTIONAL).setJsonName(name)
        scalarType(type)?.let { return b.setType(it).build() }
        return b.setType(if (schema.getType(type) is EnumType) FieldDescriptorProto.Type.TYPE_ENUM else FieldDescriptorProto.Type.TYPE_MESSAGE).setTypeName(".$type").build()
    }

    private fun enumProto(et: EnumType): EnumDescriptorProto {
        val b = EnumDescriptorProto.newBuilder().setName(et.name)
        if (et.allowAlias()) b.setOptions(EnumOptions.newBuilder().setAllowAlias(true))
        for (c in et.constants) b.addValue(EnumValueDescriptorProto.newBuilder().setName(c.name).setNumber(c.tag))
        return b.build()
    }

    private fun scalarType(t: ProtoType): FieldDescriptorProto.Type? = when (t) {
        ProtoType.DOUBLE -> FieldDescriptorProto.Type.TYPE_DOUBLE
        ProtoType.FLOAT -> FieldDescriptorProto.Type.TYPE_FLOAT
        ProtoType.INT64 -> FieldDescriptorProto.Type.TYPE_INT64
        ProtoType.UINT64 -> FieldDescriptorProto.Type.TYPE_UINT64
        ProtoType.INT32 -> FieldDescriptorProto.Type.TYPE_INT32
        ProtoType.FIXED64 -> FieldDescriptorProto.Type.TYPE_FIXED64
        ProtoType.FIXED32 -> FieldDescriptorProto.Type.TYPE_FIXED32
        ProtoType.BOOL -> FieldDescriptorProto.Type.TYPE_BOOL
        ProtoType.STRING -> FieldDescriptorProto.Type.TYPE_STRING
        ProtoType.BYTES -> FieldDescriptorProto.Type.TYPE_BYTES
        ProtoType.UINT32 -> FieldDescriptorProto.Type.TYPE_UINT32
        ProtoType.SFIXED32 -> FieldDescriptorProto.Type.TYPE_SFIXED32
        ProtoType.SFIXED64 -> FieldDescriptorProto.Type.TYPE_SFIXED64
        ProtoType.SINT32 -> FieldDescriptorProto.Type.TYPE_SINT32
        ProtoType.SINT64 -> FieldDescriptorProto.Type.TYPE_SINT64
        else -> null
    }

    private companion object {
        /** The well-known types protobuf ships descriptors for; a proto that imports one of these gets the real definition. */
        val WELL_KNOWN: Map<String, () -> FileDescriptor> = mapOf(
            "google/protobuf/empty.proto" to { com.google.protobuf.EmptyProto.getDescriptor() },
            "google/protobuf/timestamp.proto" to { com.google.protobuf.TimestampProto.getDescriptor() },
            "google/protobuf/duration.proto" to { com.google.protobuf.DurationProto.getDescriptor() },
            "google/protobuf/any.proto" to { com.google.protobuf.AnyProto.getDescriptor() },
            "google/protobuf/struct.proto" to { com.google.protobuf.StructProto.getDescriptor() },
            "google/protobuf/wrappers.proto" to { com.google.protobuf.WrappersProto.getDescriptor() },
            "google/protobuf/field_mask.proto" to { com.google.protobuf.FieldMaskProto.getDescriptor() },
        )
    }
}

/** Attaches a service's descriptors to its gRPC definition, as generated code does, so server reflection can describe it. */
internal class ServiceSchema(private val service: com.google.protobuf.Descriptors.ServiceDescriptor) :
    io.grpc.protobuf.ProtoFileDescriptorSupplier, io.grpc.protobuf.ProtoServiceDescriptorSupplier {
    override fun getFileDescriptor(): FileDescriptor = service.file
    override fun getServiceDescriptor(): com.google.protobuf.Descriptors.ServiceDescriptor = service
}

/** The same, for one method of the service. */
internal class MethodSchema(private val service: com.google.protobuf.Descriptors.ServiceDescriptor, private val method: com.google.protobuf.Descriptors.MethodDescriptor) :
    io.grpc.protobuf.ProtoMethodDescriptorSupplier {
    override fun getFileDescriptor(): FileDescriptor = service.file
    override fun getServiceDescriptor(): com.google.protobuf.Descriptors.ServiceDescriptor = service
    override fun getMethodDescriptor(): com.google.protobuf.Descriptors.MethodDescriptor = method
}
