package store.auth

import io.kest.core.Controller
import io.kest.core.Injectable
import io.kest.core.Module
import io.kest.apidocs.*
import io.kest.http.*
import io.kest.validation.Email
import io.kest.validation.NotBlank
import store.data.UserRepository
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

// ---- custom decorators ----

/** Skips authentication for a handler. A decorator that only carries information: guards read it with `ctx.annotation<Public>()`. */
@Metadata
@Target(AnnotationTarget.CLASS, AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.BINARY)
annotation class Public

/** A decorator that brings its own guard: at most [perMinute] calls per caller. */
@Guarded(RateLimitGuard::class)
@Target(AnnotationTarget.CLASS, AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.BINARY)
annotation class RateLimit(val perMinute: Int = 60)

// ---- guards ----

@Injectable
class TokenStore {
    private val tokens = ConcurrentHashMap<String, SimplePrincipal>()
    fun issue(principal: SimplePrincipal): String = UUID.randomUUID().toString().also { tokens[it] = principal }
    fun lookup(token: String): SimplePrincipal? = tokens[token]
}

/** Global guard: turns `Authorization: Bearer <token>` into a principal, unless the handler is @Public. */
@Injectable
class AuthGuard(private val tokens: TokenStore) : Guard {
    override suspend fun canActivate(ctx: ExecutionContext): Boolean {
        if (ctx.annotation<Public>() != null) return true
        val header = ctx.request.header("authorization") ?: throw UnauthorizedException("Missing Authorization header")
        val token = header.removePrefix("Bearer ").trim()
        ctx.principal = tokens.lookup(token) ?: throw UnauthorizedException("Invalid or expired token")
        return true
    }
}

@Injectable
class RateLimitGuard : Guard {
    private class Window(val start: Long, var count: Int)
    private val windows = ConcurrentHashMap<String, Window>()

    override suspend fun canActivate(ctx: ExecutionContext): Boolean {
        val limit = ctx.annotation<RateLimit>()?.perMinute ?: return true
        val who = ctx.principal?.id ?: ctx.request.header("x-forwarded-for") ?: "anonymous"
        val key = "$who ${ctx.controller.simpleName}.${ctx.handler}"
        val now = System.currentTimeMillis()
        val w = windows.compute(key) { _, old -> if (old == null || now - old.start >= 60_000) Window(now, 1) else old.also { it.count++ } }!!
        if (w.count > limit) throw TooManyRequestsException("Rate limit of $limit/min exceeded")
        return true
    }
}

// ---- login ----

data class LoginDto(@ApiProperty("Email of a registered user", "\"admin@kest.dev\"") @NotBlank @Email val email: String)
data class TokenDto(
    @ApiProperty("Send as `Authorization: Bearer <token>`") val token: String,
    val userId: Long,
    @ApiProperty("ADMIN or CUSTOMER", "\"ADMIN\"") val role: String,
)

/** Sign in to get a bearer token. */
@ApiTag("Auth", "Sign in and get a bearer token; the token is sent as `Authorization: Bearer ...`.")
@Controller("/auth")
class AuthController(private val users: UserRepository, private val tokens: TokenStore) {

    /**
     * Log in
     *
     * Demo login: any registered, active email gets a token (there are no passwords in this sample).
     * Limited to 20 calls a minute per caller.
     */
    @ApiResponse(401, "No active user has this email")
    @Public @RateLimit(perMinute = 20)
    @Post("/login")
    fun login(@Body body: LoginDto): TokenDto {
        val user = users.findByEmail(body.email)?.takeIf { it.active } ?: throw UnauthorizedException("Unknown user")
        return TokenDto(tokens.issue(SimplePrincipal(user.id.toString(), setOf(user.role.name))), user.id, user.role.name)
    }
}

@Module(providers = [TokenStore::class, AuthGuard::class, RateLimitGuard::class], controllers = [AuthController::class], exports = [TokenStore::class, AuthGuard::class])
class AuthModule
