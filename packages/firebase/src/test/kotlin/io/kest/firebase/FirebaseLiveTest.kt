package io.kest.firebase

import com.google.api.gax.rpc.FailedPreconditionException
import com.google.cloud.firestore.DocumentReference
import com.google.firebase.FirebaseApp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.cloud.FirestoreClient
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assumptions.assumeTrue
import java.io.File
import kotlin.test.*

/**
 * Runs against a real Firebase project. Opt in by pointing [ENV] at a service account key file, outside the repository:
 * ```
 * KEST_FIREBASE_SERVICE_ACCOUNT=$HOME/secrets/firebase-adminsdk.json ./gradlew :firebase:test --tests '*FirebaseLiveTest*'
 * ```
 * Without the variable every test here is skipped, so the default test run and CI never need a key. The tests are read-only except one
 * Firestore document, written under `kest_test_runs` and deleted again in the same test.
 *
 * The Firestore test uses the database named by [DATABASE_ENV] (default `(default)`). It must be a Native-mode database; a Datastore-mode
 * database skips that test with the reason.
 */
class FirebaseLiveTest {
    companion object {
        const val ENV = "KEST_FIREBASE_SERVICE_ACCOUNT"
        const val DATABASE_ENV = "KEST_FIREBASE_DATABASE"
    }

    private val keyPath: String? = System.getenv(ENV)?.takeIf { it.isNotBlank() }
    private val databaseId: String = System.getenv(DATABASE_ENV)?.takeIf { it.isNotBlank() } ?: "(default)"

    private fun requireKey(): String {
        assumeTrue(keyPath != null && File(keyPath).isFile, "Set $ENV to a service account key file to run the live Firebase tests")
        return keyPath!!
    }

    /** A fresh app per test, so tests cannot share state. Deleted afterwards. */
    private fun withApp(block: (FirebaseApp) -> Unit) {
        val config = FirebaseConfig().apply { serviceAccountPath = requireKey(); appName = "live-${System.nanoTime()}" }
        val app = FirebaseModule.initializeApp(config)
        try {
            block(app)
        } finally {
            app.delete()
        }
    }

    @Test fun `the key file builds an app for the project it belongs to`() = withApp { app ->
        // The SDK resolves the project from the credentials when a client is built (app.options.projectId stays null), so ask the Firestore client.
        val expected = Regex("\"project_id\"\\s*:\\s*\"([^\"]+)\"").find(File(requireKey()).readText())?.groupValues?.get(1)
        assertNotNull(expected, "the key file should name its project_id")
        assertEquals(expected, FirestoreClient.getFirestore(app).options.projectId)
    }

    @Test fun `the Auth service reaches the project and lists its users`() = withApp { app ->
        val page = runBlocking { FirebaseAuthService(FirebaseAuth.getInstance(app)).listUsers(maxResults = 1) }
        assertNotNull(page)
    }

    @Test fun `Google's verifier rejects a token that is not one of its tokens`() = withApp { app ->
        val auth = FirebaseAuthService(FirebaseAuth.getInstance(app))
        assertFails { runBlocking { auth.verifyIdToken("not-a-real-id-token") } }
    }

    @Test fun `a Firestore document is created, read back and deleted`() = withApp { app ->
        skipUnlessNativeFirestore {
            val firestore = FirebaseFirestoreService(FirestoreClient.getFirestore(app, databaseId))
            val ref: DocumentReference = runBlocking { firestore.create("kest_test_runs", mapOf("note" to "FirebaseLiveTest")) }
            try {
                val saved = runBlocking { firestore.findById("kest_test_runs", ref.id) }
                assertNotNull(saved, "the document should exist right after it was created")
                assertEquals("FirebaseLiveTest", saved["note"])
                assertNotNull(saved["createdAt"], "create adds the createdAt timestamp")
            } finally {
                runBlocking { firestore.delete("kest_test_runs", ref.id) }
            }
            assertNull(runBlocking { firestore.findById("kest_test_runs", ref.id) }, "the document should be gone after delete")
        }
    }

    /** A project whose Firestore is in Datastore mode cannot use the Firestore client. That is a setup fact, so the test skips with the reason. */
    private fun skipUnlessNativeFirestore(block: () -> Unit) {
        try {
            block()
        } catch (e: FailedPreconditionException) {
            if (e.message?.contains("Datastore Mode") != true) throw e
            assumeTrue(false, "database '$databaseId' is in Datastore mode; create a Native-mode database and set $DATABASE_ENV to its id")
        }
    }
}
