package io.kest.config

import kotlin.test.*

class ConfigServiceTest {
    private val config = ConfigService(mapOf("DB_HOST" to "db.local", "PORT" to "8080", "DEBUG" to "yes", "RATIO" to "0.5"))

    @Test fun `a dotted key finds its upper-case environment name`() {
        assertEquals("db.local", config.get("db.host"))
        assertEquals("db.local", config.get("DB_HOST"))
        assertNull(config.get("missing"))
    }

    @Test fun `typed reads fall back to the default when a value is missing or malformed`() {
        assertEquals(8080, config.getInt("port", 1))
        assertEquals(1, config.getInt("nope", 1))
        assertEquals(1, config.getInt("db.host", 1), "db.local is not a number")
        assertTrue(config.getBoolean("debug", false), "yes counts as true")
        assertEquals(0.5, config.getDouble("ratio", 0.0))
    }

    @Test fun `a required value that is missing fails with a message that names it`() {
        val error = assertFailsWith<ConfigException> { config.getOrThrow<String>("secret.key") }
        assertTrue("SECRET" in error.message!!.uppercase())
    }

    @Test fun `a prefix is added to every key`() {
        val scoped = ConfigService(mapOf("APP_NAME" to "shop"), prefix = "app.")
        assertEquals("shop", scoped.get("name"))
    }
}
