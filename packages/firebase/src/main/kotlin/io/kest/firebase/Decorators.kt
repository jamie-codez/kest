package io.kest.firebase

import io.kest.http.Guarded
import io.kest.http.HttpContext
import io.kest.http.ParamDecorator
import io.kest.http.ParamResolver

/**
 * The caller must hold one of these roles. Needs a principal from [FirebaseAuthGuard]. Put it on a controller or a handler:
 * ```
 * @Controller("admin") @FirebaseRoles("admin") class AdminController { ... }
 * @Get("reports") @FirebaseRoles("admin", "analyst") fun reports() = ...
 * ```
 */
@Guarded(FirebaseRolesGuard::class)
@Target(AnnotationTarget.CLASS, AnnotationTarget.FUNCTION, AnnotationTarget.ANNOTATION_CLASS) @Retention(AnnotationRetention.RUNTIME)
annotation class FirebaseRoles(vararg val value: String)

/** `@FirebaseRoles("admin")`, like NestJS `FirebaseAdmin()`. */
@FirebaseRoles("admin")
@Target(AnnotationTarget.CLASS, AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class FirebaseAdmin

/** `@FirebaseRoles("moderator", "admin")`, like NestJS `FirebaseModerator()`. */
@FirebaseRoles("moderator", "admin")
@Target(AnnotationTarget.CLASS, AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class FirebaseModerator

/**
 * The signed-in caller, as a parameter: `fun me(@FirebaseUser user: FirebasePrincipal)`. With a claim name it reads one claim:
 * `@FirebaseUser("email") email: String?`. The value is null when nobody is signed in, so put the route behind [FirebaseAuthGuard].
 */
@ParamDecorator(FirebaseUserResolver::class)
@Target(AnnotationTarget.VALUE_PARAMETER) @Retention(AnnotationRetention.RUNTIME)
annotation class FirebaseUser(val claim: String = "")

class FirebaseUserResolver : ParamResolver<FirebaseUser> {
    override fun resolve(annotation: FirebaseUser, ctx: HttpContext): Any? {
        val who = ctx.principal as? FirebasePrincipal ?: return null
        return if (annotation.claim.isEmpty()) who else who.claims[annotation.claim]
    }
}
