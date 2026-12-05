package tutorials.ecommerce

import io.kest.core.Container
import io.kest.core.Controller
import io.kest.core.Injectable
import io.kest.core.Kest
import io.kest.core.Module
import io.kest.core.OnApplicationBootstrap
import io.kest.http.*
import io.kest.json.jackson.JacksonJsonModule
import io.kest.ktorm.KtormModule
import io.kest.ktorm.KtormService
import io.kest.validation.*
import org.ktorm.dsl.*
import org.ktorm.schema.Table
import org.ktorm.schema.long
import org.ktorm.schema.varchar

// NestJS "E-commerce backend": a catalogue, and checkout that takes stock and writes the order in one transaction.
// If any line cannot be filled, nothing is written and no stock moves. That all-or-nothing rule is the point of the tutorial.

object Products : Table<Nothing>("products") {
    val id = long("id").primaryKey()
    val name = varchar("product_name")
    val priceCents = long("price_cents")
    val stock = long("stock")
}

object Orders : Table<Nothing>("orders") {
    val id = long("id").primaryKey()
    val totalCents = long("total_cents")
}

object OrderLines : Table<Nothing>("order_lines") {
    val orderId = long("order_id")
    val productId = long("product_id")
    val quantity = long("quantity")
    val unitCents = long("unit_cents")
}

data class ProductView(val id: Long, val name: String, val priceCents: Long, val stock: Long)
data class NewProductDto(@NotBlank @MaxLength(120) val name: String, @Min(0) val priceCents: Long, @Min(0) val stock: Long)
data class LineDto(@Min(1) val productId: Long, @Min(1) val quantity: Long)
data class CheckoutDto(@NotEmpty @Valid val items: List<LineDto>)
data class OrderLineView(val productId: Long, val quantity: Long, val unitCents: Long)
data class OrderView(val id: Long, val totalCents: Long, val lines: List<OrderLineView>)

@Injectable
class Schema(service: KtormService) : OnApplicationBootstrap {
    private val db = service.database
    override fun onApplicationBootstrap() {
        db.useConnection { c ->
            c.createStatement().use { s ->
                s.execute("CREATE TABLE IF NOT EXISTS products(id BIGINT AUTO_INCREMENT PRIMARY KEY, product_name VARCHAR(120) NOT NULL, price_cents BIGINT NOT NULL, stock BIGINT NOT NULL)")
                s.execute("CREATE TABLE IF NOT EXISTS orders(id BIGINT AUTO_INCREMENT PRIMARY KEY, total_cents BIGINT NOT NULL)")
                s.execute("CREATE TABLE IF NOT EXISTS order_lines(order_id BIGINT NOT NULL, product_id BIGINT NOT NULL, quantity BIGINT NOT NULL, unit_cents BIGINT NOT NULL)")
            }
        }
    }
}

@Injectable
class ShopService(service: KtormService) {
    private val db = service.database

    fun products(): List<ProductView> = db.from(Products).select().orderBy(Products.id.asc()).map {
        ProductView(it[Products.id]!!, it[Products.name]!!, it[Products.priceCents]!!, it[Products.stock]!!)
    }

    fun addProduct(name: String, priceCents: Long, stock: Long): ProductView {
        val id = db.insertAndGenerateKey(Products) { set(it.name, name); set(it.priceCents, priceCents); set(it.stock, stock) } as Long
        return ProductView(id, name, priceCents, stock)
    }

    /** Takes the stock and writes the order together. A line without enough stock throws, which rolls back every line before it. */
    fun checkout(items: List<LineDto>): OrderView = db.useTransaction {
        val lines = items.map { item ->
            val price = db.from(Products).select(Products.priceCents).where { Products.id eq item.productId }
                .map { it[Products.priceCents]!! }.firstOrNull()
                ?: throw NotFoundException("No product ${item.productId}")
            val taken = db.update(Products) {
                set(it.stock, it.stock - item.quantity)
                where { (it.id eq item.productId) and (it.stock greaterEq item.quantity) }
            }
            if (taken == 0) throw ConflictException("Not enough stock for product ${item.productId}")
            OrderLineView(item.productId, item.quantity, price)
        }
        val total = lines.sumOf { it.quantity * it.unitCents }
        val orderId = db.insertAndGenerateKey(Orders) { set(it.totalCents, total) } as Long
        lines.forEach { line ->
            db.insert(OrderLines) {
                set(it.orderId, orderId); set(it.productId, line.productId); set(it.quantity, line.quantity); set(it.unitCents, line.unitCents)
            }
        }
        OrderView(orderId, total, lines)
    }

    fun order(id: Long): OrderView? {
        val header = db.from(Orders).select().where { Orders.id eq id }.map { it[Orders.totalCents]!! }.firstOrNull() ?: return null
        val lines = db.from(OrderLines).select().where { OrderLines.orderId eq id }.map {
            OrderLineView(it[OrderLines.productId]!!, it[OrderLines.quantity]!!, it[OrderLines.unitCents]!!)
        }
        return OrderView(id, header, lines)
    }
}

@Controller("/shop")
class ShopController(private val shop: ShopService) {
    @Get("/products") fun products(): List<ProductView> = shop.products()

    @Post("/products") @HttpCode(201)
    fun addProduct(@Body dto: NewProductDto): ProductView = shop.addProduct(dto.name, dto.priceCents, dto.stock)

    @Post("/orders") @HttpCode(201)
    fun checkout(@Body dto: CheckoutDto): OrderView = shop.checkout(dto.items)

    @Get("/orders/{id}")
    fun order(@PathParam("id") id: Long): OrderView = shop.order(id) ?: throw NotFoundException("No order $id")
}

@Module(
    imports = [JacksonJsonModule::class, ValidationModule::class, KtormModule::class],
    controllers = [ShopController::class],
    providers = [Schema::class, ShopService::class],
)
class ShopModule

fun shopApp(): Container = Kest.create<ShopModule> {
    import(KtormModule.register { url = "jdbc:h2:mem:shop-${System.nanoTime()};DB_CLOSE_DELAY=-1" })
}

fun Container.serveShop(adapter: io.kest.http.HttpAdapter): RunningServer = http(adapter) {
    usePipes(ValidationPipe::class)
}
