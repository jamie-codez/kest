package io.kest.firebase

import com.google.firebase.auth.FirebaseToken
import io.kest.core.Provided
import io.kest.http.Authenticator
import io.kest.http.ExecutionContext
import io.kest.http.ForbiddenException
import io.kest.http.Guard
import io.kest.http.HttpRequest
import io.kest.http.Principal
import io.kest.http.UnauthorizedException
import io.kest.http.isPublicRoute
import kotlinx.coroutines.CancellationException

/**
 * Who a verified Firebase ID token belongs to. [roles] are the `roles` custom claim; [claims] are all the token's claims.
 */
class FirebasePrincipal(
    override val id: String,
    override val roles: Set<String>,
    val claims: Map<String, Any?>,
    val email: String?,
    val emailVerified: Boolean,
) : Principal

/**
 * NestJS `FirebaseAuthGuard`: requires `Authorization: Bearer <Firebase ID token>`, verifies it and sets the principal to a [FirebasePrincipal].
 * Register it globally with `useGuards(FirebaseAuthGuard::class)`, or put `@Authenticated` on the routes that need a caller:
 * the guard is also an [Authenticator], so `@Authenticated` picks it up. Open routes are marked `@Public`.
 */
@Provided
class FirebaseAuthGuard(private val auth: FirebaseAuthService) : Guard, Authenticator {
    override suspend fun authenticate(request: HttpRequest): Principal? {
        val token = bearerToken(request.header("authorization")) ?: return null
        return verify(token)
    }

    override suspend fun canActivate(ctx: ExecutionContext): Boolean {
        if (ctx.isPublicRoute()) return true
        val token = bearerToken(ctx.request.header("authorization")) ?: throw UnauthorizedException("Missing or invalid authorization header")
        ctx.principal = verify(token)
        return true
    }

    private suspend fun verify(token: String): FirebasePrincipal {
        val decoded = try {
            auth.verifyIdToken(token)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw UnauthorizedException("Invalid or expired token")
        }
        return decoded.toPrincipal()
    }
}

/**
 * NestJS `FirebaseRolesGuard`: the caller must hold at least one of the roles in `@FirebaseRoles`. The roles are read from the account
 * now, not from the token, so a change takes effect on the next request. Needs [FirebaseAuthGuard] (or any guard) to have set the principal first.
 * The handler's `@FirebaseRoles` wins over the controller's, as in Kest's `@Role`.
 */
@Provided
class FirebaseRolesGuard(private val auth: FirebaseAuthService) : Guard {
    override suspend fun canActivate(ctx: ExecutionContext): Boolean {
        val required = ctx.annotation<FirebaseRoles>()?.value?.toList().orEmpty()
        if (required.isEmpty()) return true
        val who = ctx.principal as? FirebasePrincipal ?: throw ForbiddenException("User not authenticated")
        val roles = rolesFrom(auth.getCustomUserClaims(who.id)).orEmpty()
        if (required.none { it in roles }) throw ForbiddenException("Insufficient permissions")
        return true
    }
}

/** The token after `Bearer `, or null when the header is missing or is not a Bearer header. */
internal fun bearerToken(header: String?): String? {
    if (header == null || !header.startsWith("Bearer ", ignoreCase = true)) return null
    return header.substring(7).trim().takeIf { it.isNotEmpty() }
}

internal fun FirebaseToken.toPrincipal(): FirebasePrincipal = FirebasePrincipal(
    id = uid,
    roles = rolesFrom(claims).orEmpty().toSet(),
    claims = claims,
    email = email,
    emailVerified = isEmailVerified,
)
