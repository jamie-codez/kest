package tutorials.eventdriven

import io.kest.core.Container
import io.kest.core.Controller
import io.kest.core.Injectable
import io.kest.core.Kest
import io.kest.core.Module
import io.kest.http.*
import io.kest.json.jackson.JacksonJsonModule
import io.kest.microservices.ClientsModule
import io.kest.microservices.Clients
import io.kest.microservices.EventPattern
import io.kest.microservices.Handler
import io.kest.microservices.RunningMicroservice
import io.kest.microservices.microservice
import io.kest.microservices.redis.RedisOptions
import io.kest.validation.*
import java.util.concurrent.CopyOnWriteArrayList

// NestJS "Event-driven microservices": the API publishes `order.placed` once, and every service that listens for it reacts.
// Inventory reserves stock and notifications records a message. Neither calls the other, and neither needs the API to be running.
// The events travel over Redis pub/sub, so each subscriber gets its own copy.

data class OrderIn(@NotBlank val orderId: String, @Min(1) val quantity: Int)
data class OrderPlaced(val orderId: String, val quantity: Int)

// ---- inventory service: no HTTP, reacts to orders ----

@Injectable
class Stock {
    val reserved = CopyOnWriteArrayList<String>()
}

@Handler
class InventoryHandler(private val stock: Stock) {
    @EventPattern("order.placed")
    fun reserve(event: OrderPlaced) { stock.reserved += event.orderId }
}

@Module(imports = [JacksonJsonModule::class], providers = [Stock::class, InventoryHandler::class])
class InventoryModule

// ---- notifications service: no HTTP, reacts to the same event ----

@Injectable
class Notices {
    val sent = CopyOnWriteArrayList<String>()
}

@Handler
class NotificationHandler(private val notices: Notices) {
    @EventPattern("order.placed")
    fun notify(event: OrderPlaced) { notices.sent += "order ${event.orderId} placed" }
}

@Module(imports = [JacksonJsonModule::class], providers = [Notices::class, NotificationHandler::class])
class NotificationsModule

// ---- API service: HTTP in, one event out ----

@Controller("/orders")
class OrderController(private val clients: Clients) {
    @Post @HttpCode(202)
    fun place(@Body dto: OrderIn): Map<String, String> {
        clients["events"].emit("order.placed", OrderPlaced(dto.orderId, dto.quantity))
        return mapOf("status" to "accepted")
    }
}

@Module(
    imports = [JacksonJsonModule::class, io.kest.validation.ValidationModule::class],
    controllers = [OrderController::class],
)
class ApiModule

fun apiApp(redis: RedisOptions): Container = Kest.create<ApiModule> {
    import(ClientsModule.register { client("events", redis) })
}

/** Starts a service on the Redis channels. The caller closes it when done. */
fun Container.serveEvents(redis: RedisOptions): RunningMicroservice = microservice(redis.createServer())

fun Container.serveApi(adapter: io.kest.http.HttpAdapter): RunningServer = http(adapter) {
    usePipes(ValidationPipe::class)
}
