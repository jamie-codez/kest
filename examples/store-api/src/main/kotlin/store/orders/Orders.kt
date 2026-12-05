package store.orders

import io.kest.core.Controller
import io.kest.core.Injectable
import io.kest.core.Module
import io.kest.apidocs.*
import io.kest.http.*
import io.kest.orm.Orm
import io.kest.orm.OptimisticLockException
import io.kest.validation.Positive
import store.auth.RateLimit
import store.data.*
import java.util.UUID

data class PlaceOrderDto(
    @ApiProperty("Id of the product to buy", "\"84e915e4-3e63-4d1f-bfda-ee0c098fe039\"") val productId: UUID,
    @ApiProperty("How many", "2") @Positive val quantity: Int,
)

@Injectable
class OrderService(
    private val orm: Orm,
    private val products: ProductRepository,
    private val orders: OrderRepository,
    private val audit: AuditRepository,
    private val events: EventRepository,
) {
    /**
     * Stock decrement and order insert happen in ONE PostgreSQL transaction: either both are stored or neither.
     * The product row carries a @Version, so two buyers racing for the last item cannot both succeed.
     */
    fun place(userId: Long, items: List<PlaceOrderDto>): List<Order> {
        val placed = try {
            orm.transaction("main") {
                items.map { item ->
                    val product = products.findById(item.productId) ?: throw NotFoundException("Product ${item.productId} not found")
                    if (product.stock < item.quantity) throw ConflictException("Only ${product.stock} of '${product.name}' left")
                    products.save(product.copy(stock = product.stock - item.quantity))
                    orders.save(Order(userId = userId, productId = product.id!!, quantity = item.quantity, total = product.price.multiply(item.quantity.toBigDecimal())))
                }
            }
        } catch (e: OptimisticLockException) {
            throw ConflictException("Someone else bought it first, please retry")
        }
        // Other databases are separate systems: these are recorded after the order committed (a transaction cannot span them).
        placed.forEach { o ->
            audit.save(AuditEntry(actor = userId.toString(), action = "order.placed", detail = "order ${o.id} total ${o.total}"))
            events.save(Event(type = "order.placed", payload = """{"orderId":${o.id},"userId":$userId}"""))
        }
        return placed
    }
}

/** Placing orders is atomic: stock and order are stored together or not at all. */
@ApiTags("Orders")
@ApiBearerAuth
@Controller("/orders")
class OrdersController(private val service: OrderService, private val orders: OrderRepository) {

    /**
     * Place an order
     *
     * Decreases the stock and stores the order in one PostgreSQL transaction. When two buyers race for the last
     * unit, exactly one succeeds and the other gets a 409.
     */
    @ApiResponse(409, "Not enough stock, or someone else bought it first")
    @ApiResponse(404, "Unknown product")
    @Role("CUSTOMER")
    @RateLimit(perMinute = 30)
    @Post
    fun place(@Body body: PlaceOrderDto, ctx: HttpContext): Order = service.place(ctx.principal!!.id.toLong(), listOf(body)).single()

    /** Place several lines at once, all or nothing */
    @ApiResponse(409, "A line could not be fulfilled; nothing was stored")
    @Role("CUSTOMER")
    @Post("/bulk")
    fun placeMany(@Body body: List<PlaceOrderDto>, ctx: HttpContext): List<Order> = service.place(ctx.principal!!.id.toLong(), body)

    /** My orders, newest first */
    @Roles("CUSTOMER", "ADMIN")
    @Get("/mine")
    fun mine(ctx: HttpContext): List<Order> = orders.findByUserIdOrderByPlacedAtDesc(ctx.principal!!.id.toLong())
}

/** Reads from the MySQL audit log and the MongoDB event store. */
@ApiTags("Admin")
@ApiBearerAuth
@Controller("/admin")
@Role("ADMIN")
class AdminController(private val audit: AuditRepository, private val events: EventRepository) {

    /** Audit log (MySQL), optionally filtered by action */
    @Get("/audit")
    fun audit(@QueryParam action: String?): List<AuditEntry> = if (action != null) audit.search("%$action%") else audit.findAll()

    /** Events (MongoDB), optionally filtered by type */
    @Get("/events")
    fun events(@QueryParam type: String?): List<Event> = if (type != null) events.findByTypeOrderByAtDesc(type) else events.findAll()
}

@Module(providers = [OrderService::class], controllers = [OrdersController::class, AdminController::class])
class OrdersModule
