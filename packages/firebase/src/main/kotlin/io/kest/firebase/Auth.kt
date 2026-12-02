package io.kest.firebase

import com.google.firebase.auth.ActionCodeSettings
import com.google.firebase.auth.AuthErrorCode
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseAuthException
import com.google.firebase.auth.FirebaseToken
import com.google.firebase.auth.ListUsersPage
import com.google.firebase.auth.SessionCookieOptions
import com.google.firebase.auth.UserRecord
import io.kest.core.Provided
import kotlin.time.Duration

private val NOT_FOUND = setOf(AuthErrorCode.USER_NOT_FOUND, AuthErrorCode.EMAIL_NOT_FOUND)

/** NestJS `FirebaseAuthService`: the Firebase Admin Auth API, as coroutines. The lookups throw when nothing matches; the `find` variants return null. */
@Provided
class FirebaseAuthService(private val auth: FirebaseAuth) {
    suspend fun createUser(request: UserRecord.CreateRequest): UserRecord = blocking { auth.createUser(request) }
    suspend fun updateUser(request: UserRecord.UpdateRequest): UserRecord = blocking { auth.updateUser(request) }
    suspend fun deleteUser(uid: String): Unit = blocking { auth.deleteUser(uid) }

    suspend fun getUser(uid: String): UserRecord = blocking { auth.getUser(uid) }
    suspend fun findUser(uid: String): UserRecord? = notFoundAsNull { auth.getUser(uid) }
    suspend fun getUserByEmail(email: String): UserRecord = blocking { auth.getUserByEmail(email) }
    suspend fun findUserByEmail(email: String): UserRecord? = notFoundAsNull { auth.getUserByEmail(email) }
    suspend fun getUserByPhone(phoneNumber: String): UserRecord = blocking { auth.getUserByPhoneNumber(phoneNumber) }

    /** One page of accounts. Pass the [ListUsersPage.getNextPageToken] of a page to fetch the next. */
    suspend fun listUsers(maxResults: Int = 1000, pageToken: String? = null): ListUsersPage = blocking { auth.listUsers(pageToken, maxResults) }

    suspend fun verifyIdToken(idToken: String, checkRevoked: Boolean = false): FirebaseToken = blocking { auth.verifyIdToken(idToken, checkRevoked) }
    suspend fun createCustomToken(uid: String, claims: Map<String, Any?>? = null): String =
        blocking { if (claims == null) auth.createCustomToken(uid) else auth.createCustomToken(uid, claims) }

    suspend fun generatePasswordResetLink(email: String, settings: ActionCodeSettings? = null): String =
        blocking { if (settings == null) auth.generatePasswordResetLink(email) else auth.generatePasswordResetLink(email, settings) }
    suspend fun generateEmailVerificationLink(email: String, settings: ActionCodeSettings? = null): String =
        blocking { if (settings == null) auth.generateEmailVerificationLink(email) else auth.generateEmailVerificationLink(email, settings) }
    suspend fun generateSignInWithEmailLink(email: String, settings: ActionCodeSettings): String = blocking { auth.generateSignInWithEmailLink(email, settings) }

    /** Replaces the custom claims of an account. Pass null to remove them all. */
    suspend fun setCustomUserClaims(uid: String, claims: Map<String, Any?>?): Unit = blocking { auth.setCustomUserClaims(uid, claims) }
    suspend fun getCustomUserClaims(uid: String): Map<String, Any?> = getUser(uid).customClaims

    /** Signs the account out everywhere: existing ID tokens keep working until they expire, but no new ones are issued. */
    suspend fun revokeRefreshTokens(uid: String): Unit = blocking { auth.revokeRefreshTokens(uid) }

    suspend fun verifySessionCookie(sessionCookie: String, checkRevoked: Boolean = false): FirebaseToken =
        blocking { auth.verifySessionCookie(sessionCookie, checkRevoked) }
    suspend fun createSessionCookie(idToken: String, expiresIn: Duration): String =
        blocking { auth.createSessionCookie(idToken, SessionCookieOptions.builder().setExpiresIn(expiresIn.inWholeMilliseconds).build()) }

    /** Every account in the project, read through all pages. */
    suspend fun allAccounts(): List<AccountSummary> = blocking {
        auth.listUsers(null, 1000).iterateAll().map { AccountSummary(it.isDisabled, it.isEmailVerified, it.userMetadata?.creationTimestamp) }
    }

    private suspend fun <T : Any> notFoundAsNull(lookup: () -> T): T? = try {
        blocking(lookup)
    } catch (e: FirebaseAuthException) {
        if (e.authErrorCode?.let { it in NOT_FOUND } == true) null else throw e
    }
}

/** The account as the application sees it. Times are ISO-8601 strings. */
data class FirebaseAuthUser(
    val uid: String,
    val email: String?,
    val emailVerified: Boolean,
    val displayName: String?,
    val photoUrl: String?,
    val phoneNumber: String?,
    val disabled: Boolean,
    val createdAt: String?,
    val lastSignInAt: String?,
    val customClaims: Map<String, Any?>,
)

fun UserRecord.toAuthUser(): FirebaseAuthUser = FirebaseAuthUser(
    uid = uid,
    email = email,
    emailVerified = isEmailVerified,
    displayName = displayName,
    photoUrl = photoUrl,
    phoneNumber = phoneNumber,
    disabled = isDisabled,
    createdAt = userMetadata?.creationTimestamp.isoTime(),
    lastSignInAt = userMetadata?.lastSignInTimestamp.isoTime(),
    customClaims = customClaims,
)
