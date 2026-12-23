package tutorials.sharedmodule

import io.kest.config.ConfigService
import io.kest.core.*
import io.kest.http.*
import io.kest.json.jackson.JacksonJsonModule
import io.kest.ktorm.KtormService
import io.kest.security.*
import org.ktorm.dsl.*
import org.ktorm.schema.Table
import org.ktorm.schema.long
import org.ktorm.schema.varchar

object Orders : Table<Nothing>("orders") {
    val id = long("id").primaryKey()
    val owner = varchar("owner")
    val item = varchar("item")
    val quantity = long("quantity")
}

data class NewOrder(val item: String, val quantity: Long)
data class OrderView(val id: Long, val item: String, val quantity: Long)
data class LoginDto(val email: String)

/** The signed-in user's subject, from the JWT the guard checked. */
@ParamDecorator(CurrentUserResolver::class)
@Target(AnnotationTarget.VALUE_PARAMETER) @Retention(AnnotationRetention.RUNTIME)
annotation class CurrentUser

class CurrentUserResolver : ParamResolver<CurrentUser> {
    override fun resolve(annotation: CurrentUser, ctx: HttpContext): String =
        (ctx.principal as? JwtPrincipal)?.id ?: throw UnauthorizedException("Sign in first")
}

// ---- a feature module: it does not import CoreModule, yet it uses the database and the audit log ----

@Injectable
class OrderStore(service: KtormService, private val audit: AuditLog) : OnApplicationBootstrap {
    private val db = service.database

    override fun onApplicationBootstrap() {
        db.useConnection { c ->
            c.createStatement().use {
                it.execute("CREATE TABLE IF NOT EXISTS orders(id BIGINT AUTO_INCREMENT PRIMARY KEY, owner VARCHAR(255) NOT NULL, item VARCHAR(255) NOT NULL, quantity BIGINT NOT NULL)")
            }
        }
    }

    fun place(owner: String, order: NewOrder): OrderView {
        val id = db.insertAndGenerateKey(Orders) {
            set(it.owner, owner); set(it.item, order.item); set(it.quantity, order.quantity)
        } as Long
        audit.record("order $id placed by $owner")
        return OrderView(id, order.item, order.quantity)
    }

    fun mine(owner: String): List<OrderView> = db.from(Orders).select()
        .where { Orders.owner eq owner }
        .map { OrderView(it[Orders.id]!!, it[Orders.item]!!, it[Orders.quantity]!!) }
}

@Controller("/orders")
class OrdersController(private val orders: OrderStore) {
    @Post @HttpCode(201)
    fun place(@CurrentUser user: String, @Body dto: NewOrder): OrderView = orders.place(user, dto)

    @Get
    fun mine(@CurrentUser user: String): List<OrderView> = orders.mine(user)
}

@Module(controllers = [OrdersController::class], providers = [OrderStore::class])
class OrdersModule

// ---- the application: imports CoreModule once, and uses the shared parts itself ----

@Controller("/auth")
class AuthController(private val jwt: JwtService) {
    /** Issues a token for the email. A real login would check a password first; the tutorial is about wiring, not sign-in. */
    @Public @Post("/login") @HttpCode(200)
    fun login(@Body dto: LoginDto): Map<String, String> = mapOf("token" to jwt.sign(mapOf("sub" to dto.email)))
}

@Controller("/app")
class InfoController(private val config: ConfigService) {
    @Public @Get("/info")
    fun info(): Map<String, String> = mapOf("name" to config.get("APP_NAME", "shared-module"))
}

@Module(
    imports = [JacksonJsonModule::class, CoreModule::class, OrdersModule::class],
    controllers = [AuthController::class, InfoController::class],
)
class AppModule

/** Serves the application over HTTP. The JWT guard checks every route except the `@Public` ones. */
fun Container.serveApp(adapter: io.kest.http.HttpAdapter): RunningServer = http(adapter) {
    useGuards(JwtAuthGuard::class)
}
