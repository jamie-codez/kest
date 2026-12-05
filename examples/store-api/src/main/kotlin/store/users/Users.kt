package store.users

import io.kest.core.Controller
import io.kest.core.Injectable
import io.kest.core.Module
import io.kest.core.OnInit
import io.kest.apidocs.*
import io.kest.http.*
import io.kest.orm.DuplicateKeyException
import io.kest.validation.Email
import io.kest.validation.NotBlank
import io.kest.validation.Size
import store.auth.Public
import store.data.UserRole
import store.data.User
import store.data.UserRepository

data class CreateUserDto(
    @ApiProperty("Login email, stored lower-case. Must be unique.", "\"jane@acme.com\"") @NotBlank @Email val email: String,
    @ApiProperty("Display name", "\"Jane Doe\"") @NotBlank @Size(min = 2, max = 60) val name: String,
)

data class UpdateUserDto(
    @ApiProperty("New display name") @Size(min = 2, max = 60) val name: String?,
    @ApiProperty("Set false to block the user") val active: Boolean?,
)

/** Accounts. Anyone can sign up; everything else is for administrators. */
@ApiTags("Users")
@ApiBearerAuth
@Controller("/users")
class UsersController(private val users: UserRepository) {

    /**
     * Sign up
     *
     * Anyone can sign up as a customer. A database unique constraint on the email makes a duplicate a 409,
     * so two simultaneous sign-ups cannot both succeed.
     */
    @ApiResponse(409, "That email is already registered")
    @Public
    @Post
    fun register(@Body body: CreateUserDto): User = try {
        users.save(User(email = body.email.lowercase(), name = body.name))
    } catch (e: DuplicateKeyException) {
        throw ConflictException("Email ${body.email} is already registered")
    }

    /** List users, optionally filtered by name */
    @Role("ADMIN")
    @ApiOperation(queries = [ApiQuery("name", "Part of the name, case-insensitive", "ann")])
    @Get
    fun list(@QueryParam name: String?): List<User> =
        if (name == null) users.findAll() else users.findByNameContainingOrderByCreatedAtDesc(name)

    /** Get a user */
    @Role("ADMIN")
    @ApiOperation(params = [ApiParam("id", "User id", "1")])
    @Get("/{id}")
    fun get(@PathParam id: Long): User = users.findById(id) ?: throw NotFoundException("User $id not found")

    /**
     * Update a user
     *
     * Uses optimistic locking: if someone else changed the user in between, you get a 409 and should retry.
     */
    @ApiResponse(404, "No such user")
    @Role("ADMIN")
    @Patch("/{id}")
    fun update(@PathParam id: Long, @Body body: UpdateUserDto): User {
        val user = users.findById(id) ?: throw NotFoundException("User $id not found")
        return users.save(user.copy(name = body.name ?: user.name, active = body.active ?: user.active))   // version-checked
    }
}

/** First start: make sure there is an admin to log in with. */
@Injectable
class AdminSeeder(private val users: UserRepository) : OnInit {
    override fun onInit() {
        if (users.findByEmail("admin@kest.dev") == null) {
            try { users.save(User(email = "admin@kest.dev", name = "Admin", role = UserRole.ADMIN)) } catch (_: DuplicateKeyException) { }
        }
    }
}

@Module(providers = [AdminSeeder::class], controllers = [UsersController::class])
class UsersModule
