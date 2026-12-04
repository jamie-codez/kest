package tutorials.googlelogin

import io.kest.core.*
import io.kest.http.*
import io.kest.json.jackson.JacksonJsonModule
import io.kest.ktorm.KtormModule
import io.kest.ktorm.KtormService
import io.kest.security.*
import org.ktorm.dsl.*
import org.ktorm.schema.Table
import org.ktorm.schema.long
import org.ktorm.schema.varchar
import tutorials.restjwt.CurrentUser
import tutorials.restjwt.CurrentUserResolver
import tutorials.restjwt.TokenPair
import tutorials.restjwt.Tokens

// NestJS "Google login": the client signs in with Google and sends the ID token; the API verifies it and issues its own tokens.
// Google's ID token is an RS256 JWT. Here it is verified with JwtService and a public key: in production that key is Google's
// published certificate, and the test signs tokens with a local RSA key standing in for Google.

object AppUsers : Table<Nothing>("app_users") {
    val id = long("id").primaryKey()
    val email = varchar("email")
}

object LinkedAccounts : Table<Nothing>("linked_accounts") {
    val id = long("id").primaryKey()
    val userId = long("user_id")
    val provider = varchar("provider")
    val subject = varchar("subject")
}

data class GoogleAccount(val subject: String, val email: String)
data class GoogleDto(@io.kest.validation.NotBlank val idToken: String)
data class MeView(val id: Long, val email: String)

/** Verifies a Google ID token: signature, issuer, audience and expiry (done by [JwtService]), then that the email is verified. */
@io.kest.core.Provided
class GoogleIdTokenVerifier(private val jwt: JwtService) {
    fun verify(idToken: String): GoogleAccount {
        val claims = try { jwt.verify(idToken) } catch (e: JwtException) { throw UnauthorizedException("Google sign-in failed: ${e.message}") }
        if (claims["email_verified"] != true) throw UnauthorizedException("The Google email is not verified")
        return GoogleAccount(claims["sub"] as String, claims["email"] as String)
    }

    companion object {
        /** The verifier for tokens issued by [issuer] to [audience], checked against [publicKeyPem]. */
        fun create(publicKeyPem: String, issuer: String, audience: String) = GoogleIdTokenVerifier(JwtService(JwtOptions().apply {
            algorithm = "RS256"
            this.publicKeyPem = publicKeyPem
            this.issuer = issuer
            this.audience = audience
        }))
    }
}

@Injectable
class AccountStore(service: KtormService) : OnApplicationBootstrap {
    private val db = service.database

    override fun onApplicationBootstrap() {
        db.useConnection { c -> c.createStatement().use { s ->
            s.execute("CREATE TABLE IF NOT EXISTS app_users(id BIGINT AUTO_INCREMENT PRIMARY KEY, email VARCHAR(255) UNIQUE NOT NULL)")
            s.execute("CREATE TABLE IF NOT EXISTS linked_accounts(id BIGINT AUTO_INCREMENT PRIMARY KEY, user_id BIGINT NOT NULL, provider VARCHAR(32) NOT NULL, subject VARCHAR(255) NOT NULL, UNIQUE(provider, subject))")
        } }
    }

    /**
     * Finds or creates the app user for a Google account. A Google account already linked returns its user. A new Google account whose
     * email matches an existing user is linked to that user. Otherwise a new user is created.
     */
    fun signIn(google: GoogleAccount): Long {
        db.from(LinkedAccounts).select(LinkedAccounts.userId)
            .where { (LinkedAccounts.provider eq "google") and (LinkedAccounts.subject eq google.subject) }
            .map { it[LinkedAccounts.userId]!! }.firstOrNull()?.let { return it }

        val userId = db.from(AppUsers).select(AppUsers.id).where { AppUsers.email eq google.email }
            .map { it[AppUsers.id]!! }.firstOrNull()
            ?: (db.insertAndGenerateKey(AppUsers) { set(it.email, google.email) } as Long)

        db.insert(LinkedAccounts) { set(it.userId, userId); set(it.provider, "google"); set(it.subject, google.subject) }
        return userId
    }

    fun email(userId: Long): String? = db.from(AppUsers).select(AppUsers.email).where { AppUsers.id eq userId }
        .map { it[AppUsers.email]!! }.firstOrNull()
}

@Controller("/auth")
class GoogleAuthController(private val verifier: GoogleIdTokenVerifier, private val accounts: AccountStore, private val tokens: Tokens) {
    /** Exchange a Google ID token for this API's own tokens. */
    @Public @Post("/google")
    fun google(@Body dto: GoogleDto): TokenPair = tokens.pair(accounts.signIn(verifier.verify(dto.idToken)))

    @Get("/me")
    fun me(@CurrentUser user: Long): MeView = MeView(user, accounts.email(user) ?: throw NotFoundException("No such user"))
}

@Module(
    imports = [JacksonJsonModule::class, KtormModule::class],
    controllers = [GoogleAuthController::class],
    providers = [AccountStore::class, Tokens::class],
)
class GoogleLoginModule

/**
 * The app. [googlePublicKeyPem] is Google's certificate in production; [audience] is this app's Google client id.
 * The `JwtModule` signs the API's own tokens.
 */
fun googleLoginApp(googlePublicKeyPem: String, audience: String): Container = Kest.create<GoogleLoginModule> {
    import(
        KtormModule.register { url = "jdbc:h2:mem:google-${System.nanoTime()};DB_CLOSE_DELAY=-1" },
        JwtModule.register { secret = "tutorial-secret-that-is-long-enough-for-hs256" },
    )
    provide<GoogleIdTokenVerifier> { GoogleIdTokenVerifier.create(googlePublicKeyPem, "https://accounts.google.com", audience) }
}
