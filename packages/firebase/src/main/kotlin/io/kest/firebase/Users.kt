package io.kest.firebase

import com.google.cloud.firestore.FieldValue
import com.google.firebase.auth.UserRecord
import io.kest.core.Logger
import io.kest.core.Provided
import io.kest.http.ConflictException
import io.kest.http.NotFoundException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import java.time.Instant
import java.time.ZoneId

data class CreateUserDto(
    val email: String,
    val password: String,
    val displayName: String? = null,
    val phoneNumber: String? = null,
    val photoUrl: String? = null,
    val emailVerified: Boolean = false,
    val disabled: Boolean = false,
    val roles: List<String>? = null,
    val metadata: Map<String, Any?> = emptyMap(),
)

/** Only the fields that are not null change. */
data class UpdateUserDto(
    val email: String? = null,
    val password: String? = null,
    val displayName: String? = null,
    val phoneNumber: String? = null,
    val photoUrl: String? = null,
    val emailVerified: Boolean? = null,
    val disabled: Boolean? = null,
    val roles: List<String>? = null,
    val metadata: Map<String, Any?>? = null,
)

/**
 * A user as the application sees it: the Auth account, its roles and metadata, and the profile document in the `users` collection.
 * Roles come from the `roles` custom claim, else the profile, else `["user"]`. Times are ISO-8601 strings.
 */
data class UserProfile(
    val uid: String,
    val email: String?,
    val displayName: String?,
    val photoUrl: String?,
    val phoneNumber: String?,
    val emailVerified: Boolean,
    val disabled: Boolean,
    val roles: List<String>,
    val metadata: Map<String, Any?>,
    val createdAt: String?,
    val lastSignInAt: String?,
    val providerIds: List<String>,
)

data class UserSearchResult(val users: List<UserProfile>, val nextPageToken: String?)

data class UserStats(
    val totalUsers: Int,
    val activeUsers: Int,
    val disabledUsers: Int,
    val emailVerifiedUsers: Int,
    val newUsersToday: Int,
    val newUsersThisWeek: Int,
    val newUsersThisMonth: Int,
)

/** The facts [userStats] needs about one account. */
data class AccountSummary(val disabled: Boolean, val emailVerified: Boolean, val createdAtMillis: Long?)

/** A bulk operation's failure: [key] is the email for a create and the uid for an update or delete. */
data class BulkFailure(val key: String, val error: String)

data class BulkResult(val success: List<UserProfile>, val failed: List<BulkFailure>)

data class BulkDeleteResult(val success: List<String>, val failed: List<String>)

/**
 * NestJS `FirebaseUsersService`: user accounts, their roles and their profile documents, kept in step.
 * Roles are a custom claim on the account, so they travel in the ID token. [FirebaseRolesGuard] reads them live instead.
 */
@Provided
class FirebaseUsersService(private val auth: FirebaseAuthService, private val firestore: FirebaseFirestoreService) {
    private val logger = Logger("FirebaseUsersService")

    // ---- create ----

    suspend fun createUser(dto: CreateUserDto): UserProfile {
        if (auth.findUserByEmail(dto.email) != null) throw ConflictException("User with email ${dto.email} already exists")
        val record = auth.createUser(
            UserRecord.CreateRequest().apply {
                setEmail(dto.email)
                setPassword(dto.password)
                dto.displayName?.let { setDisplayName(it) }
                dto.phoneNumber?.let { setPhoneNumber(it) }
                dto.photoUrl?.let { setPhotoUrl(it) }
                setEmailVerified(dto.emailVerified)
                setDisabled(dto.disabled)
            },
        )
        val roles = dto.roles
        if (!roles.isNullOrEmpty()) auth.setCustomUserClaims(record.uid, dto.metadata + mapOf("roles" to roles))
        firestore.create(
            "users",
            mapOf(
                "uid" to record.uid,
                "email" to dto.email,
                "displayName" to dto.displayName,
                "phoneNumber" to dto.phoneNumber,
                "photoUrl" to dto.photoUrl,
                "roles" to (roles ?: listOf("user")),
                "metadata" to dto.metadata,
            ),
            record.uid,
        )
        return getUser(record.uid)
    }

    // ---- read ----

    suspend fun getUser(uid: String): UserProfile = profileOf(auth.findUser(uid) ?: throw NotFoundException("User with UID $uid not found"))

    suspend fun getUserByEmail(email: String): UserProfile = profileOf(auth.findUserByEmail(email) ?: throw NotFoundException("No user with email $email"))

    suspend fun getUserByPhone(phoneNumber: String): UserProfile = profileOf(auth.getUserByPhone(phoneNumber))

    /** One page of users, up to 1000 at a time. Pass [UserSearchResult.nextPageToken] to continue. */
    suspend fun listUsers(maxResults: Int = 1000, pageToken: String? = null): UserSearchResult {
        val page = auth.listUsers(maxResults, pageToken)
        val records = page.values.toList()
        val users = coroutineScope { records.map { record -> async { profileOf(record) } }.awaitAll() }
        return UserSearchResult(users, page.nextPageToken.takeIf { it.isNotEmpty() })
    }

    /** Matches email, display name, phone or uid against [query]. Searches the first 1000 accounts only, as the NestJS version does. */
    suspend fun searchUsers(query: String, maxResults: Int = 50): List<UserProfile> {
        val needle = query.lowercase()
        return listUsers(1000).users
            .filter { u ->
                u.email?.lowercase()?.contains(needle) == true || u.displayName?.lowercase()?.contains(needle) == true ||
                    u.phoneNumber?.contains(query) == true || u.uid.lowercase().contains(needle)
            }
            .take(maxResults)
    }

    /** Users holding [role]. Searches the first 1000 accounts only. */
    suspend fun getUsersByRole(role: String): List<UserProfile> = listUsers(1000).users.filter { role in it.roles }

    // ---- update and delete ----

    suspend fun updateUser(uid: String, dto: UpdateUserDto): UserProfile {
        if (auth.findUser(uid) == null) throw NotFoundException("User with UID $uid not found")
        val hasAuthChanges = listOf(dto.email, dto.password, dto.displayName, dto.phoneNumber, dto.photoUrl, dto.emailVerified, dto.disabled).any { it != null }
        if (hasAuthChanges) {
            auth.updateUser(UserRecord.UpdateRequest(uid).apply {
                dto.email?.let { setEmail(it) }
                dto.password?.let { setPassword(it) }
                dto.displayName?.let { setDisplayName(it) }
                dto.phoneNumber?.let { setPhoneNumber(it) }
                dto.photoUrl?.let { setPhotoUrl(it) }
                dto.emailVerified?.let { setEmailVerified(it) }
                dto.disabled?.let { setDisabled(it) }
            })
        }
        dto.roles?.let { roles -> auth.setCustomUserClaims(uid, auth.getCustomUserClaims(uid) + mapOf("roles" to roles)) }

        val profile = buildMap<String, Any?> {
            dto.email?.let { put("email", it) }
            dto.displayName?.let { put("displayName", it) }
            dto.phoneNumber?.let { put("phoneNumber", it) }
            dto.photoUrl?.let { put("photoUrl", it) }
            dto.roles?.let { put("roles", it) }
            dto.metadata?.let { put("metadata", it) }
            put("updatedAt", FieldValue.serverTimestamp())
        }
        firestore.merge("users", uid, profile)
        return getUser(uid)
    }

    /** Removes the account and its profile. A missing profile is not an error. */
    suspend fun deleteUser(uid: String) {
        auth.deleteUser(uid)
        try {
            firestore.delete("users", uid)
        } catch (e: Exception) {
            logger.warn("Deleted the account $uid, but its profile could not be removed: ${e.message}")
        }
    }

    /** Deletes each user and reports which succeeded and which failed. */
    suspend fun deleteUsers(uids: List<String>): BulkDeleteResult = coroutineScope {
        val outcomes = uids.map { uid -> async { uid to runCatching { deleteUser(uid) }.isSuccess } }.awaitAll()
        BulkDeleteResult(success = outcomes.filter { it.second }.map { it.first }, failed = outcomes.filterNot { it.second }.map { it.first })
    }

    suspend fun disableUser(uid: String): UserProfile = updateUser(uid, UpdateUserDto(disabled = true))
    suspend fun enableUser(uid: String): UserProfile = updateUser(uid, UpdateUserDto(disabled = false))
    suspend fun verifyEmail(uid: String): UserProfile = updateUser(uid, UpdateUserDto(emailVerified = true))

    // ---- roles ----

    suspend fun setRoles(uid: String, roles: List<String>): UserProfile = updateUser(uid, UpdateUserDto(roles = roles))

    suspend fun assignRole(uid: String, role: String): UserProfile {
        val current = getUser(uid).roles
        return if (role in current) getUser(uid) else setRoles(uid, current + role)
    }

    suspend fun removeRole(uid: String, role: String): UserProfile = setRoles(uid, getUser(uid).roles - role)

    // ---- passwords and sessions ----

    /** A link the user follows to choose a new password. The application sends it; Firebase does not. */
    suspend fun resetPassword(email: String): String = auth.generatePasswordResetLink(email)

    suspend fun changePassword(uid: String, newPassword: String) {
        auth.updateUser(UserRecord.UpdateRequest(uid).setPassword(newPassword))
    }

    /** Ends every session of the account: its refresh tokens stop working. */
    suspend fun revokeSessions(uid: String) = auth.revokeRefreshTokens(uid)

    // ---- stats and bulk ----

    /** Counts over every account, read from Auth alone, so it stays cheap for large projects. */
    suspend fun getUserStats(now: Instant = Instant.now(), zone: ZoneId = ZoneId.systemDefault()): UserStats = userStats(auth.allAccounts(), now, zone)

    suspend fun bulkCreateUsers(dtos: List<CreateUserDto>): BulkResult =
        bulk(dtos.map { dto -> dto.email to { createUser(dto) } })

    suspend fun bulkUpdateUsers(updates: List<Pair<String, UpdateUserDto>>): BulkResult =
        bulk(updates.map { (uid, dto) -> uid to { updateUser(uid, dto) } })

    private suspend fun bulk(items: List<Pair<String, suspend () -> UserProfile>>): BulkResult = coroutineScope {
        val outcomes = items.map { (key, action) -> async { key to runCatching { action() } } }.awaitAll()
        BulkResult(
            success = outcomes.mapNotNull { it.second.getOrNull() },
            failed = outcomes.mapNotNull { (key, result) -> result.exceptionOrNull()?.let { BulkFailure(key, it.message ?: it.toString()) } },
        )
    }

    private suspend fun profileOf(record: UserRecord): UserProfile {
        val claims = record.customClaims
        val stored: Map<String, Any?>? = try { firestore.findById("users", record.uid) } catch (e: Exception) { null }
        val storedMetadata = (stored?.get("metadata") as? Map<*, *>)?.entries?.associate { it.key.toString() to it.value }.orEmpty()
        return UserProfile(
            uid = record.uid,
            email = record.email,
            displayName = record.displayName,
            photoUrl = record.photoUrl,
            phoneNumber = record.phoneNumber,
            emailVerified = record.isEmailVerified,
            disabled = record.isDisabled,
            roles = rolesFrom(claims) ?: rolesFrom(stored) ?: listOf("user"),
            metadata = claims + storedMetadata,
            createdAt = record.userMetadata?.creationTimestamp.isoTime(),
            lastSignInAt = record.userMetadata?.lastSignInTimestamp.isoTime(),
            providerIds = record.providerData.map { it.providerId },
        )
    }
}

/** The roles in a `roles` list, or null when there is none. Works on custom claims and on profile documents alike. */
internal fun rolesFrom(source: Map<String, Any?>?): List<String>? = (source?.get("roles") as? List<*>)?.map { it.toString() }

/** Account counts for [userStats]. "New" means created since the start of today, the last 7 days, or the last 30 days, counted in [zone]. */
internal fun userStats(accounts: List<AccountSummary>, now: Instant, zone: ZoneId): UserStats {
    val startOfDay = now.atZone(zone).toLocalDate().atStartOfDay(zone).toInstant()
    val weekAgo = startOfDay.minusSeconds(7L * 24 * 60 * 60)
    val monthAgo = startOfDay.minusSeconds(30L * 24 * 60 * 60)
    fun createdSince(a: AccountSummary, since: Instant) = a.createdAtMillis?.let { Instant.ofEpochMilli(it) >= since } == true
    return UserStats(
        totalUsers = accounts.size,
        activeUsers = accounts.count { !it.disabled },
        disabledUsers = accounts.count { it.disabled },
        emailVerifiedUsers = accounts.count { it.emailVerified },
        newUsersToday = accounts.count { createdSince(it, startOfDay) },
        newUsersThisWeek = accounts.count { createdSince(it, weekAgo) },
        newUsersThisMonth = accounts.count { createdSince(it, monthAgo) },
    )
}
