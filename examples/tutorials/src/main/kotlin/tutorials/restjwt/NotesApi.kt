package tutorials.restjwt

import io.kest.core.*
import io.kest.http.*
import io.kest.json.jackson.JacksonJsonModule
import io.kest.ktorm.KtormModule
import io.kest.ktorm.KtormService
import io.kest.security.*
import io.kest.validation.*
import org.ktorm.dsl.*
import org.ktorm.schema.Table
import org.ktorm.schema.long
import org.ktorm.schema.varchar
import java.time.Duration

// NestJS "REST API with JWT authentication": sign up, log in, refresh, and a notes API where each user sees only their own notes.
// The NestJS tutorial uses PostgreSQL; this one uses Ktorm over H2 in memory so it runs anywhere. Only the datasource URL changes.

object Users : Table<Nothing>("users") {
    val id = long("id").primaryKey()
    val email = varchar("email")
    val passwordHash = varchar("password_hash")
}

object Notes : Table<Nothing>("notes") {
    val id = long("id").primaryKey()
    val ownerId = long("owner_id")
    val title = varchar("title")
    val body = varchar("body")
}

// ---- data ----

@Injectable
class Schema(service: KtormService) : OnApplicationBootstrap {
    private val db = service.database
    override fun onApplicationBootstrap() {
        db.useConnection { c ->
            c.createStatement().use { s ->
                s.execute("CREATE TABLE IF NOT EXISTS users(id BIGINT AUTO_INCREMENT PRIMARY KEY, email VARCHAR(255) UNIQUE NOT NULL, password_hash VARCHAR(255) NOT NULL)")
                s.execute("CREATE TABLE IF NOT EXISTS notes(id BIGINT AUTO_INCREMENT PRIMARY KEY, owner_id BIGINT NOT NULL, title VARCHAR(100) NOT NULL, body VARCHAR(2000) NOT NULL)")
            }
        }
    }
}

data class UserView(val id: Long, val email: String)
data class NoteView(val id: Long, val title: String, val body: String)

@Injectable
class UserStore(service: KtormService) {
    private val db = service.database
    private val hasher = PasswordHasher.pbkdf2()

    fun exists(email: String): Boolean = db.from(Users).select(Users.id).where { Users.email eq email }.totalRecords > 0

    fun create(email: String, password: String): UserView {
        val id = db.insertAndGenerateKey(Users) { set(it.email, email); set(it.passwordHash, hasher.hash(password)) } as Long
        return UserView(id, email)
    }

    /** The user and the stored hash for an email, or null. */
    fun credentials(email: String): Pair<UserView, String>? = db.from(Users).select()
        .where { Users.email eq email }
        .map { UserView(it[Users.id]!!, email) to it[Users.passwordHash]!! }
        .firstOrNull()

    fun check(password: String, stored: String): Boolean = hasher.verify(password, stored)
}

@Injectable
class NoteStore(service: KtormService) {
    private val db = service.database
    fun list(owner: Long): List<NoteView> = db.from(Notes).select().where { Notes.ownerId eq owner }.map { it.toNote() }

    fun find(owner: Long, id: Long): NoteView? = db.from(Notes).select()
        .where { (Notes.ownerId eq owner) and (Notes.id eq id) }.map { it.toNote() }.firstOrNull()

    fun create(owner: Long, title: String, body: String): NoteView {
        val id = db.insertAndGenerateKey(Notes) { set(it.ownerId, owner); set(it.title, title); set(it.body, body) } as Long
        return NoteView(id, title, body)
    }

    fun delete(owner: Long, id: Long): Boolean = db.delete(Notes) { (it.ownerId eq owner) and (it.id eq id) } > 0

    private fun org.ktorm.dsl.QueryRowSet.toNote() = NoteView(this[Notes.id]!!, this[Notes.title]!!, this[Notes.body]!!)
}

// ---- DTOs ----

data class SignUpDto(@NotBlank @Email val email: String, @MinLength(8) val password: String)
data class LoginDto(@NotBlank @Email val email: String, @NotBlank val password: String)
data class RefreshDto(@NotBlank val refreshToken: String)
data class TokenPair(val accessToken: String, val refreshToken: String)
data class NoteDto(@NotBlank @MaxLength(100) val title: String, @MaxLength(2000) val body: String = "")

// ---- tokens ----

/** Access tokens last 15 minutes; refresh tokens 7 days and say what they are, so one cannot be used as the other. */
@Injectable
class Tokens(private val jwt: JwtService) {
    fun pair(userId: Long): TokenPair = TokenPair(
        accessToken = jwt.sign(mapOf("sub" to userId.toString(), "typ" to "access"), Duration.ofMinutes(15)),
        refreshToken = jwt.sign(mapOf("sub" to userId.toString(), "typ" to "refresh"), Duration.ofDays(7)),
    )

    fun verify(token: String, type: String): Long {
        val claims = try { jwt.verify(token) } catch (e: JwtException) { throw UnauthorizedException(e.message ?: "Invalid token") }
        if (claims["typ"] != type) throw UnauthorizedException("Expected a $type token")
        return (claims["sub"] as String).toLong()
    }
}

/** The signed-in user: the guard has checked the access token, so the principal is there. */
@ParamDecorator(CurrentUserResolver::class)
@Target(AnnotationTarget.VALUE_PARAMETER) @Retention(AnnotationRetention.RUNTIME)
annotation class CurrentUser

class CurrentUserResolver : ParamResolver<CurrentUser> {
    override fun resolve(annotation: CurrentUser, ctx: HttpContext): Long =
        (ctx.principal as? JwtPrincipal)?.id?.toLong() ?: throw UnauthorizedException("Sign in first")
}

// ---- controllers ----

@Controller("/auth")
class AuthController(private val users: UserStore, private val tokens: Tokens) {
    @Public @Post("/signup") @HttpCode(201)
    fun signup(@Body dto: SignUpDto): UserView {
        if (users.exists(dto.email)) throw ConflictException("Email already registered")
        return users.create(dto.email, dto.password)
    }

    @Public @Post("/login")
    fun login(@Body dto: LoginDto): TokenPair {
        val (user, hash) = users.credentials(dto.email) ?: throw UnauthorizedException("Wrong email or password")
        if (!users.check(dto.password, hash)) throw UnauthorizedException("Wrong email or password")
        return tokens.pair(user.id)
    }

    @Public @Post("/refresh")
    fun refresh(@Body dto: RefreshDto): TokenPair = tokens.pair(tokens.verify(dto.refreshToken, "refresh"))
}

@Controller("/notes")
class NotesController(private val notes: NoteStore) {
    @Get fun list(@CurrentUser user: Long): List<NoteView> = notes.list(user)

    @Post @HttpCode(201)
    fun create(@CurrentUser user: Long, @Body dto: NoteDto): NoteView = notes.create(user, dto.title, dto.body)

    @Get("/{id}")
    fun one(@CurrentUser user: Long, @PathParam("id") id: Long): NoteView = notes.find(user, id) ?: throw NotFoundException("No such note")

    @Delete("/{id}")
    fun remove(@CurrentUser user: Long, @PathParam("id") id: Long): Map<String, Boolean> {
        if (!notes.delete(user, id)) throw NotFoundException("No such note")
        return mapOf("deleted" to true)
    }
}

@Module(
    imports = [JacksonJsonModule::class, ValidationModule::class, KtormModule::class],
    controllers = [AuthController::class, NotesController::class],
    providers = [Schema::class, UserStore::class, NoteStore::class, Tokens::class],
)
class NotesApiModule

/** The application, with the signing secret and the database. Every route needs a bearer token except the auth routes marked @Public. */
fun notesApp(): Container = Kest.create<NotesApiModule> {
    import(
        KtormModule.register { url = "jdbc:h2:mem:notes-${System.nanoTime()};DB_CLOSE_DELAY=-1" },
        JwtModule.register { secret = "tutorial-secret-that-is-long-enough-for-hs256" },
    )
}

/** Serves the app over HTTP: the JWT guard on every route (the `@Public` ones excepted), validation, and security headers. */
fun Container.serveNotes(adapter: io.kest.http.HttpAdapter): RunningServer = http(adapter) {
    useGuards(JwtAuthGuard::class)
    usePipes(ValidationPipe::class)
    useSecurityHeaders()
}
