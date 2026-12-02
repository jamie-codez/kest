package io.kest.microservices.grpc;

import com.squareup.wire.ProtoAdapter;
import com.squareup.wire.schema.ProtoType;
import com.squareup.wire.schema.Schema;
import com.squareup.wire.schema.SchemaProtoAdapterFactory;

/**
 * Wire's dynamic adapter factory is public in the bytecode but marked Kotlin-internal, so Kotlin cannot call it and Java can. This is the only
 * place that touches it; the Wire version is pinned (5.1.0) for that reason. Not part of Kest's public API.
 */
public final class WireAdapters {
    private final SchemaProtoAdapterFactory factory;

    /**
     * Builds the adapter factory for every message and enum in the schema.
     *
     * @param schema the parsed .proto files
     */
    public WireAdapters(Schema schema) {
        this.factory = new SchemaProtoAdapterFactory(schema, false);
    }

    /**
     * The adapter that encodes and decodes a message or enum.
     *
     * @param type the message or enum type
     * @return the adapter for that type
     */
    public ProtoAdapter<Object> adapter(ProtoType type) {
        return factory.get(type);
    }
}
