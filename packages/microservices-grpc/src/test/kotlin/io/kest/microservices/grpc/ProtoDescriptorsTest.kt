package io.kest.microservices.grpc

import java.nio.file.Files
import kotlin.test.*

class ProtoDescriptorsTest {
    private val proto = """
        syntax = "proto3";
        package shop;
        import "google/protobuf/empty.proto";
        enum Color { RED = 0; BLUE = 1; }
        message Item {
          string sku = 1;
          map<string, int32> counts = 2;
          oneof price { int64 cents = 3; string label = 4; }
          Color color = 5;
          repeated Item parts = 6;
          message Note { string text = 1; }
          Note note = 7;
        }
        service Store {
          rpc Get (Item) returns (Item);
          rpc Ping (google.protobuf.Empty) returns (google.protobuf.Empty);
          rpc Watch (Item) returns (stream Item);
        }
    """.trimIndent()

    private fun service(): com.google.protobuf.Descriptors.ServiceDescriptor {
        val file = Files.createTempFile("store", ".proto").toFile().apply { writeText(proto); deleteOnExit() }
        val schema = ProtoSchema.load(file.path)
        return ProtoDescriptors(schema.schema).service(schema.services().single())
    }

    @Test fun `a service keeps its name, its methods and their streaming`() {
        val store = service()
        assertEquals("shop.Store", store.fullName)
        assertFalse(store.findMethodByName("Get").isServerStreaming)
        assertTrue(store.findMethodByName("Watch").isServerStreaming, "a server-streaming rpc stays streaming")
        assertEquals("google.protobuf.Empty", store.findMethodByName("Ping").inputType.fullName, "a well-known type is resolved, not left a placeholder")
    }

    @Test fun `messages keep their maps, oneofs, enums and nested types`() {
        val item = service().findMethodByName("Get").inputType
        assertTrue(item.findFieldByName("counts").isMapField, "a map field is a map")
        assertTrue(item.findNestedTypeByName("CountsEntry").options.mapEntry, "a map is a nested entry message")
        assertEquals(setOf("cents", "label"), item.oneofs.single { it.name == "price" }.fields.map { it.name }.toSet(), "the oneof is kept with its fields")
        assertEquals(com.google.protobuf.Descriptors.FieldDescriptor.Type.ENUM, item.findFieldByName("color").type)
        assertNotNull(item.findNestedTypeByName("Note"), "a nested message is kept")
        assertTrue(item.findFieldByName("parts").isRepeated)
    }
}
