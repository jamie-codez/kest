package io.kest.microservices.grpc

import com.squareup.wire.schema.ProtoType
import java.nio.file.Files
import kotlin.test.*

class ProtoSchemaTest {
    private val proto = """
        syntax = "proto3";
        package demo;
        message Hello { string name = 1; }
        service Greeter { rpc Say (Hello) returns (Hello); }
    """.trimIndent()

    private fun schema(): ProtoSchema {
        val file = Files.createTempFile("greeter", ".proto").toFile().apply { writeText(proto); deleteOnExit() }
        return ProtoSchema.load(file.path)
    }

    @Test fun `a proto file gives its services`() {
        assertTrue(schema().services().any { it.name == "Greeter" })
    }

    @Test fun `a message is encoded and decoded back to the same fields`() {
        val schema = schema()
        val type = ProtoType.get("demo.Hello")
        val bytes = schema.encode(type, mapOf("name" to "Ann"))
        assertEquals(mapOf("name" to "Ann"), schema.decode(type, bytes))
    }

    @Test fun `a file that is not valid proto is refused`() {
        val file = Files.createTempFile("broken", ".proto").toFile().apply { writeText("this is not protobuf"); deleteOnExit() }
        assertFails { ProtoSchema.load(file.path) }
    }
}
