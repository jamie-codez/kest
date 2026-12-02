package io.kest.firebase

import com.google.auth.oauth2.AccessToken
import com.google.auth.oauth2.GoogleCredentials
import com.google.firebase.FirebaseOptions
import kotlin.test.*

class FirebaseModuleTest {
    private fun options(databaseUrl: String? = "https://kest-test-default-rtdb.firebaseio.com"): FirebaseOptions = FirebaseOptions.builder()
        .setCredentials(GoogleCredentials.create(AccessToken("test-token", null)))
        .setProjectId("kest-test")
        .apply { databaseUrl?.let { setDatabaseUrl(it) } }
        .build()

    private fun appName(): String = "test-${System.nanoTime()}"

    @Test fun `forRoot provides every service and guard the module promises`() {
        val module = FirebaseModule.forRoot { options = options(); appName = appName() }
        assertEquals(FirebaseModule.PROVIDES.toSet(), module.providers.map { it.type }.toSet())
        assertEquals(9, module.providers.size)
    }

    @Test fun `forRoot without a database URL still starts, because the database opens on first use`() {
        val module = FirebaseModule.forRoot { options = options(databaseUrl = null); appName = appName() }
        assertTrue(FirebaseDatabaseService::class in module.providers.map { it.type })
    }

    @Test fun `asking again for the same app name reuses the app instead of failing`() {
        val name = appName()
        FirebaseModule.forRoot { options = options(); appName = name }
        val again = FirebaseModule.forRoot { options = options(); appName = name }
        assertEquals(9, again.providers.size)
    }

    @Test fun `a service account JSON that holds no credentials fails at startup`() {
        assertFails { FirebaseModule.forRoot { serviceAccountJson = "{}"; appName = appName() } }
    }

    @Test fun `a service account file that does not exist fails at startup`() {
        assertFailsWith<java.io.FileNotFoundException> {
            FirebaseModule.forRoot { serviceAccountPath = "/no/such/service-account.json"; appName = appName() }
        }
    }

    @Test fun `forRoot with a project ID and explicit options builds the app with that project`() {
        val name = appName()
        FirebaseModule.forRoot { options = options(); appName = name }
        val app = com.google.firebase.FirebaseApp.getInstance(name)
        assertEquals("kest-test", app.options.projectId)
    }
}
