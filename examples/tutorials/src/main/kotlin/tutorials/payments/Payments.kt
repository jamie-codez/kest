package tutorials.payments

import io.kest.core.Container
import io.kest.core.Controller
import io.kest.core.Injectable
import io.kest.core.Kest
import io.kest.core.Module
import io.kest.http.*
import io.kest.json.jackson.JacksonJsonModule
import io.kest.validation.*
import io.kest.webhooks.WebhookVerificationException
import io.kest.webhooks.WebhookVerifier
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

// NestJS "Payments with signed webhooks": the app creates a payment, the provider reports the outcome by webhook.
// A webhook is trusted only when its signature checks out and it is fresh. A delivery can arrive twice, so each event id is applied once.

data class PaymentDto(@NotBlank val orderId: String, @Min(1) val amountCents: Long)
data class PaymentView(val id: String, val orderId: String, val amountCents: Long, val status: String)
data class ProviderEvent(val id: String = "", val type: String = "", val paymentId: String = "")

@Injectable
class WebhookSecret {
    /** The provider gives this per endpoint. The default is for the tests and local runs. */
    val value: String = System.getenv("PSP_WEBHOOK_SECRET") ?: "whsec_tutorial_secret"
}

/** Checks the Standard Webhooks signature on the raw body. Anything wrong is a 401 before the handler runs. */
@Injectable
class PspWebhookGuard(secret: WebhookSecret) : Guard {
    private val verifier = WebhookVerifier(secret.value)
    override suspend fun canActivate(ctx: ExecutionContext): Boolean {
        try { verifier.verify(ctx.request) } catch (e: WebhookVerificationException) { throw UnauthorizedException("Invalid webhook: ${e.message}") }
        return true
    }
}

@Injectable
class PaymentLedger {
    private val payments = ConcurrentHashMap<String, PaymentView>()
    private val seenEvents = ConcurrentHashMap.newKeySet<String>()
    val applied = AtomicInteger()

    fun create(dto: PaymentDto): PaymentView {
        val id = "pay_${payments.size + 1}"
        return PaymentView(id, dto.orderId, dto.amountCents, "requires_payment").also { payments[id] = it }
    }

    fun get(id: String): PaymentView = payments[id] ?: throw NotFoundException("No payment $id")

    /** Applies an event once. A second delivery of the same event id is acknowledged and ignored. */
    fun apply(event: ProviderEvent): Boolean {
        if (!seenEvents.add(event.id)) return false
        val current = payments[event.paymentId] ?: throw NotFoundException("No payment ${event.paymentId}")
        val status = when (event.type) {
            "payment.succeeded" -> "paid"
            "payment.failed" -> "failed"
            else -> throw BadRequestException("Unknown event type ${event.type}")
        }
        payments[current.id] = current.copy(status = status)
        applied.incrementAndGet()
        return true
    }
}

@Controller("/payments")
class PaymentController(private val ledger: PaymentLedger) {
    @Post @HttpCode(201)
    fun create(@Body dto: PaymentDto): PaymentView = ledger.create(dto)

    @Get("/{id}")
    fun get(@PathParam("id") id: String): PaymentView = ledger.get(id)
}

@Controller("/webhooks")
class PspWebhookController(private val ledger: PaymentLedger) {
    @Post("/psp") @HttpCode(200)
    @UseGuards(PspWebhookGuard::class)
    fun receive(@Body event: ProviderEvent): Map<String, Any?> = mapOf("received" to true, "applied" to ledger.apply(event))
}

@Module(
    imports = [JacksonJsonModule::class, ValidationModule::class],
    controllers = [PaymentController::class, PspWebhookController::class],
    providers = [WebhookSecret::class, PspWebhookGuard::class, PaymentLedger::class],
)
class PaymentsModule

fun paymentsApp(): Container = Kest.create<PaymentsModule> {}

fun Container.servePayments(adapter: io.kest.http.HttpAdapter): RunningServer = http(adapter) {
    usePipes(ValidationPipe::class)
}
