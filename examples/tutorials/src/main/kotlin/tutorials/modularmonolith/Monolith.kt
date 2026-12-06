package tutorials.modularmonolith

import io.kest.core.Controller
import io.kest.core.Injectable
import io.kest.core.Module
import io.kest.events.EventEmitter
import io.kest.events.EventEmitterModule
import io.kest.events.OnEvent
import io.kest.http.*
import io.kest.json.jackson.JacksonJsonModule
import io.kest.validation.*
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

// NestJS "Modular monolith": one deployable application made of modules with clear edges. Each module exports the services the
// others may use, and nothing else. Users and Inventory export their services. Orders imports both, so it can call them. Billing does
// not import Orders at all: it reacts to the `order.placed` event, so the two modules stay apart and only the event crosses the edge.

// ---- users ----

@Injectable
class UserDirectory {
    private val users = setOf("ada", "grace")
    fun exists(id: String): Boolean = id in users
}

@Module(providers = [UserDirectory::class], exports = [UserDirectory::class])
class UsersModule

// ---- inventory ----

@Injectable
class StockLedger {
    private val levels = ConcurrentHashMap<String, AtomicInteger>(mapOf("book" to AtomicInteger(3)))
    /** Takes [quantity] of [sku] if there is enough. */
    fun reserve(sku: String, quantity: Int): Boolean {
        val level = levels[sku] ?: return false
        while (true) {
            val now = level.get()
            if (now < quantity) return false
            if (level.compareAndSet(now, now - quantity)) return true
        }
    }
}

@Module(providers = [StockLedger::class], exports = [StockLedger::class])
class InventoryModule

// ---- orders: the only module that talks to users and inventory ----

data class OrderIn(@NotBlank val userId: String, @NotBlank val sku: String, @Min(1) val quantity: Int)
data class Order(val id: String, val userId: String, val sku: String, val quantity: Int)

@Injectable
class OrderBook {
    val orders = CopyOnWriteArrayList<Order>()
}

@Injectable
class OrderService(
    private val users: UserDirectory,
    private val stock: StockLedger,
    private val orders: OrderBook,
    private val events: EventEmitter,
) {
    fun place(dto: OrderIn): Order {
        if (!users.exists(dto.userId)) throw NotFoundException("No user ${dto.userId}")
        if (!stock.reserve(dto.sku, dto.quantity)) throw ConflictException("Not enough ${dto.sku}")
        val order = Order("ord_${orders.orders.size + 1}", dto.userId, dto.sku, dto.quantity)
        orders.orders += order
        events.emit("order.placed", order)              // Billing hears this; Orders does not know Billing exists
        return order
    }
}

@Controller("/orders")
class OrderController(private val service: OrderService) {
    @Post @HttpCode(201)
    fun place(@Body dto: OrderIn): Order = service.place(dto)
}

@Module(
    imports = [UsersModule::class, InventoryModule::class],
    providers = [OrderBook::class, OrderService::class],
    controllers = [OrderController::class],
)
class OrdersModule

// ---- billing: reacts to orders, and imports nothing from Orders ----

data class Invoice(val number: String, val orderId: String)

@Injectable
class Invoices {
    val issued = CopyOnWriteArrayList<Invoice>()
}

@Injectable
class BillingListener(private val invoices: Invoices) {
    @OnEvent("order.placed")
    fun invoice(order: Order) {
        invoices.issued += Invoice("INV-${invoices.issued.size + 1}", order.id)
    }
}

@Module(providers = [Invoices::class, BillingListener::class], exports = [Invoices::class])
class BillingModule

// ---- the application ----

@Module(imports = [JacksonJsonModule::class, ValidationModule::class, OrdersModule::class, BillingModule::class])
class ShopMonolith
