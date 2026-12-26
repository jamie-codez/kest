package io.kest.ksp

import kotlin.test.*

class NativeImageContributorTest {
    @Test fun `a generated lookup is registered with its INSTANCE field`() {
        assertEquals(
            "[\n  { \"name\": \"app.AppModule_Kest\", \"fields\": [ { \"name\": \"INSTANCE\" } ] }\n]\n",
            reflectConfigJson(listOf("app.AppModule_Kest"), emptyList()),
        )
    }

    @Test fun `a handler type is registered with every member`() {
        assertEquals(
            "[\n  { \"name\": \"app.Reply\", \"allDeclaredConstructors\": true, \"allDeclaredFields\": true, \"allDeclaredMethods\": true }\n]\n",
            reflectConfigJson(emptyList(), listOf("app.Reply")),
        )
    }

    @Test fun `a nested class keeps its dollar sign, which is the binary name reflection uses`() {
        val json = reflectConfigJson(emptyList(), listOf("app.Outer\$Dto"))
        assertTrue(json.contains("\"name\": \"app.Outer\$Dto\""), json)
        assertFalse(json.contains("\\$"), "a Kotlin-style escape is not valid JSON: $json")
    }

    @Test fun `output is sorted so rebuilding the same module gives the same file`() {
        val a = reflectConfigJson(listOf("z.Z_Kest", "a.A_Kest"), listOf("z.Dto", "a.Dto"))
        val b = reflectConfigJson(listOf("a.A_Kest", "z.Z_Kest"), listOf("a.Dto", "z.Dto"))
        assertEquals(a, b)
        assertTrue(a.indexOf("a.A_Kest") < a.indexOf("z.Z_Kest"))
        assertTrue(a.indexOf("a.Dto") < a.indexOf("z.Dto"))
    }

    @Test fun `an empty module writes an empty list`() {
        assertEquals("[\n\n]\n", reflectConfigJson(emptyList(), emptyList()))
    }
}
