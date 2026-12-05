package tutorials.rabbit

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
import io.kest.microservices.MessagePattern
import io.kest.microservices.RunningMicroservice
import io.kest.microservices.microservice
import io.kest.microservices.rabbitmq.RmqOptions
import io.kest.validation.*
import java.util.concurrent.CopyOnWriteArrayList

// NestJS "Microservices with RabbitMQ": an API service that takes orders over HTTP, and a billing service that
// answers on a RabbitMQ queue. The API asks billing for an invoice (a request/response) and tells it about
// cancellations (an event, nothing comes back). Each service is its own application; only the queue joins them.

data class OrderIn(@NotBlank val orderId: String, @Min(1) val amountCents: Long)
data class InvoiceRequest(val orderId: String, val amountCents: Long)
data class Invoice(val number: String, val orderId: String, val amountCents: Long)
data class Cancellation(val orderId: String)

// ---- billing service: a microservice with no HTTP at all ----

@Injectable
class Invoices {
    val issued = CopyOnWriteArrayList<Invoice>()
    val cancelled = CopyOnWriteArrayList<String>()
}

@Handler
class BillingHandler(private val invoices: Invoices) {
    @MessagePattern("invoice.create")
    fun create(request: InvoiceRequest): Invoice =
        Invoice("INV-${invoices.issued.size + 1}", request.orderId, request.amountCents).also { invoices.issued += it }

    @EventPattern("order.cancelled")
    fun cancelled(event: Cancellation) { invoices.cancelled += event.orderId }
}

@Module(imports = [JacksonJsonModule::class], providers = [Invoices::class, BillingHandler::class])
class BillingModule

fun billingApp(): Container = Kest.create<BillingModule> {}

/** Starts billing on its queue. The caller closes the returned service when done. */
fun Container.serveBilling(uri: String, queue: String): RunningMicroservice = microservice(RmqOptions(uri, queue).createServer())

// ---- API service: HTTP in, RabbitMQ out ----

@Controller("/orders")
class OrderController(private val clients: Clients) {
    private val billing get() = clients["billing"]

    @Post @HttpCode(201)
    fun place(@Body dto: OrderIn): Invoice =
        billing.send<Invoice>("invoice.create", InvoiceRequest(dto.orderId, dto.amountCents))
            ?: throw ServiceUnavailableException("billing returned no invoice")

    @Post("/{id}/cancel") @HttpCode(200)
    fun cancel(@PathParam("id") id: String): Map<String, Boolean> {
        billing.emit("order.cancelled", Cancellation(id))
        return mapOf("cancelled" to true)
    }
}

@Module(
    imports = [JacksonJsonModule::class, io.kest.validation.ValidationModule::class],
    controllers = [OrderController::class],
)
class ApiModule

fun apiApp(uri: String, queue: String): Container = Kest.create<ApiModule> {
    import(ClientsModule.register { client("billing", RmqOptions(uri, queue)) })
}

fun Container.serveApi(adapter: io.kest.http.HttpAdapter): RunningServer = http(adapter) {
    usePipes(ValidationPipe::class)
}
