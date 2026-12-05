package example.users

import io.kest.core.Controller
import io.kest.core.Injectable
import io.kest.core.Module
import io.kest.core.OnInit
import io.kest.http.Body
import io.kest.http.Get
import io.kest.http.NotFoundException
import io.kest.http.PathParam
import io.kest.http.Post
import io.kest.http.QueryParam
import io.kest.core.inject
import example.auth.AuthModule
import example.auth.TokenService
import io.kest.validation.Email
import io.kest.validation.NotBlank
import io.kest.validation.Size
import kotlinx.serialization.Serializable

data class User(val id: String, val email: String)

@Serializable data class UserDto(val id: String, val email: String)
@Serializable
data class CreateUserDto(
    @NotBlank @Email val email: String,
    @Size(min = 8, max = 72) val password: String,
)

interface UserRepository {
    fun find(id: String): User?
    fun all(): List<User>
    fun save(user: User): User
}

@Injectable(binds = [UserRepository::class])
class InMemoryUserRepository : UserRepository, OnInit {
    private val store = HashMap<String, User>()
    override fun onInit() = println("[users] repository ready")
    override fun find(id: String) = store[id]
    override fun all(): List<User> = store.values.toList()
    override fun save(user: User): User = user.also { store[it.id] = it }
}

@Injectable
class UserService(private val repo: UserRepository) {
    // property injection; the processor validates this dependency at compile time too
    private val tokens: TokenService by inject()

    fun find(id: String): User? = repo.find(id)
    fun all(): List<User> = repo.all()

    fun register(email: String): Pair<User, String> {
        val user = repo.save(User(id = email.substringBefore('@'), email = email))
        return user to tokens.issue(user.id)
    }
}

@Controller("/users")
class UserController(private val users: UserService) {

    @Post
    fun create(@Body body: CreateUserDto): UserDto =
        users.register(body.email).first.toDto()

    @Get("/{id}")
    fun get(@PathParam id: String): UserDto =
        users.find(id)?.toDto() ?: throw NotFoundException("user $id not found")

    @Get
    fun list(@QueryParam limit: Int?): List<UserDto> =
        users.all().take(limit ?: 20).map { it.toDto() }

    private fun User.toDto() = UserDto(id, email)
}

@Module(
    imports = [AuthModule::class],
    providers = [UserService::class, InMemoryUserRepository::class],
    controllers = [UserController::class],
    exports = [UserService::class],
)
class UsersModule
