package io.kest.firebase

import com.google.auth.oauth2.GoogleCredentials
import com.google.auth.oauth2.ServiceAccountCredentials

/**
 * A service account, with the same fields as the Firebase Admin `ServiceAccount` in TypeScript:
 * ```
 * val account = FirebaseServiceAccount(
 *     projectId = System.getenv("FIREBASE_PROJECT_ID"),
 *     clientEmail = System.getenv("FIREBASE_CLIENT_EMAIL"),
 *     privateKey = System.getenv("FIREBASE_PRIVATE_KEY").replace("\\n", "\n"),   // env files store the key with \n escapes
 * )
 * ```
 * [privateKey] is the PEM text of the key (`-----BEGIN PRIVATE KEY-----`...). [privateKeyId] is optional and only names the key in the token header.
 */
data class FirebaseServiceAccount(
    val projectId: String? = null,
    val clientEmail: String,
    val privateKey: String,
    val privateKeyId: String? = null,
)

/**
 * Credentials from a service account, the way NestJS `admin.credentials.cert(serviceAccount)` takes them. Give either the typed
 * [FirebaseServiceAccount], or the parsed key file as a map with its snake_case names (`project_id`, `client_email`, `private_key`, `private_key_id`).
 */
object FirebaseCredentials {
    private val SCOPES = listOf("https://www.googleapis.com/auth/cloud-platform")

    @JvmStatic fun cert(account: FirebaseServiceAccount): GoogleCredentials {
        require(account.clientEmail.isNotBlank()) { "A service account needs a clientEmail" }
        require(account.privateKey.isNotBlank()) { "A service account needs a privateKey" }
        return ServiceAccountCredentials.fromPkcs8("", account.clientEmail, account.privateKey, account.privateKeyId ?: "", SCOPES)
    }

    /** The key file as a parsed map, e.g. from `Json.parse` of the file's text. */
    @JvmStatic fun cert(serviceAccount: Map<String, Any?>): GoogleCredentials = cert(account(serviceAccount))

    /** The project a service account belongs to, or null when the object does not name one. */
    @JvmStatic fun projectId(serviceAccount: Map<String, Any?>): String? = serviceAccount["project_id"] as? String

    /** A [FirebaseServiceAccount] from the key file's parsed map. */
    @JvmStatic fun account(serviceAccount: Map<String, Any?>): FirebaseServiceAccount = FirebaseServiceAccount(
        projectId = serviceAccount["project_id"] as? String,
        clientEmail = serviceAccount.requireText("client_email"),
        privateKey = serviceAccount.requireText("private_key"),
        privateKeyId = serviceAccount["private_key_id"] as? String,
    )

    private fun Map<String, Any?>.requireText(name: String): String =
        (this[name] as? String)?.takeIf { it.isNotBlank() } ?: throw IllegalArgumentException("The service account object needs a non-empty \"$name\"")
}
