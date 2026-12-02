package io.kest.firebase

import com.google.auth.oauth2.ServiceAccountCredentials
import java.security.KeyPairGenerator
import java.util.Base64
import kotlin.test.*

class FirebaseCredentialsTest {
    /** A real RSA key in the PEM form a service account file holds, generated for the test only. */
    private val pem: String = run {
        val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val body = Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(pair.private.encoded)
        "-----BEGIN PRIVATE KEY-----\n$body\n-----END PRIVATE KEY-----\n"
    }

    private fun serviceAccount(email: String = "firebase-adminsdk@kest-test.iam.gserviceaccount.com") = mapOf(
        "type" to "service_account",
        "project_id" to "kest-test",
        "private_key_id" to "abc123",
        "private_key" to pem,
        "client_email" to email,
    )

    @Test fun `cert turns the service account object into service account credentials`() {
        val credentials = FirebaseCredentials.cert(serviceAccount())
        assertIs<ServiceAccountCredentials>(credentials)
        assertEquals("firebase-adminsdk@kest-test.iam.gserviceaccount.com", credentials.clientEmail)
        assertEquals("abc123", credentials.privateKeyId)
    }

    @Test fun `cert reads the project from the object`() {
        assertEquals("kest-test", FirebaseCredentials.projectId(serviceAccount()))
        assertNull(FirebaseCredentials.projectId(mapOf("client_email" to "x")))
    }

    @Test fun `a service account object without a client email is rejected with the field named`() {
        val error = assertFailsWith<IllegalArgumentException> { FirebaseCredentials.cert(serviceAccount().filterKeys { it != "client_email" }) }
        assertTrue("client_email" in error.message!!)
    }

    @Test fun `forRoot with cert needs no key file and takes the project, bucket and database from the config`() {
        val name = "cert-${System.nanoTime()}"
        FirebaseModule.forRoot {
            cert(serviceAccount())
            storageBucket = "kest-test.appspot.com"
            databaseUrl = "https://kest-test-default-rtdb.firebaseio.com"
            appName = name
        }
        val options = com.google.firebase.FirebaseApp.getInstance(name).options
        assertEquals("kest-test", options.projectId)
        assertEquals("kest-test.appspot.com", options.storageBucket)
        assertEquals("https://kest-test-default-rtdb.firebaseio.com", options.databaseUrl)
    }

    @Test fun `an explicit project overrides the one in the object`() {
        val name = "cert-override-${System.nanoTime()}"
        FirebaseModule.forRoot {
            cert(serviceAccount())
            projectId = "other-project"
            appName = name
        }
        assertEquals("other-project", com.google.firebase.FirebaseApp.getInstance(name).options.projectId)
    }
}
