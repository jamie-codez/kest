package io.kest.firebase

import com.google.auth.oauth2.ServiceAccountCredentials
import com.google.firebase.FirebaseApp
import java.security.KeyPairGenerator
import java.util.Base64
import kotlin.test.*

class FirebaseServiceAccountTest {
    private val pem: String = run {
        val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val body = Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(pair.private.encoded)
        "-----BEGIN PRIVATE KEY-----\n$body\n-----END PRIVATE KEY-----\n"
    }

    @Test fun `a typed service account builds credentials for its client email`() {
        val credentials = FirebaseCredentials.cert(FirebaseServiceAccount(projectId = "kest-test", clientEmail = "sdk@kest-test.iam.gserviceaccount.com", privateKey = pem))
        assertIs<ServiceAccountCredentials>(credentials)
        assertEquals("sdk@kest-test.iam.gserviceaccount.com", credentials.clientEmail)
    }

    @Test fun `a key stored with escaped newlines works once the escapes are replaced, as the env-file example does`() {
        // An env file holds the key on one line, with \n where the newlines were.
        val fromEnv = pem.replace("\n", "\\n")
        assertFalse(fromEnv.contains('\n'))
        val account = FirebaseServiceAccount(projectId = "kest-test", clientEmail = "sdk@kest-test.iam.gserviceaccount.com", privateKey = fromEnv.replace("\\n", "\n"))
        assertIs<ServiceAccountCredentials>(FirebaseCredentials.cert(account))
    }

    @Test fun `a service account with no private key is rejected with the field named`() {
        val error = assertFailsWith<IllegalArgumentException> {
            FirebaseCredentials.cert(FirebaseServiceAccount(clientEmail = "sdk@kest-test.iam.gserviceaccount.com", privateKey = " "))
        }
        assertTrue("privateKey" in error.message!!)
    }

    @Test fun `forRoot with a typed service account takes the project from it`() {
        val name = "typed-${System.nanoTime()}"
        FirebaseModule.forRoot {
            cert(FirebaseServiceAccount(projectId = "kest-test", clientEmail = "sdk@kest-test.iam.gserviceaccount.com", privateKey = pem))
            storageBucket = "kest-test.appspot.com"
            appName = name
        }
        val options = FirebaseApp.getInstance(name).options
        assertEquals("kest-test", options.projectId)
        assertEquals("kest-test.appspot.com", options.storageBucket)
    }
}
