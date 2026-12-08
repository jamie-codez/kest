package tutorials.eventdriven

import io.kest.core.Injectable
import io.kest.core.Module
import io.kest.core.OnApplicationBootstrap
import io.kest.json.jackson.JacksonJsonModule
import io.kest.ktorm.KtormModule
import io.kest.ktorm.KtormService
import io.kest.microservices.EventPattern
import io.kest.microservices.Handler
import org.ktorm.dsl.*
import org.ktorm.schema.Table
import org.ktorm.schema.long
import org.ktorm.schema.varchar

// The same inventory service with its reservations in a Ktorm table: a typed table object, and queries written as Kotlin.

object KtormReservations : Table<Nothing>("eventdriven_reservations_ktorm") {
    val id = long("id").primaryKey()
    val orderId = varchar("order_id")
    val quantity = long("quantity")
}

@Injectable
class ReservationLedger(service: KtormService) : OnApplicationBootstrap {
    private val db = service.database
    override fun onApplicationBootstrap() {
        db.useConnection { c ->
            c.createStatement().use { s ->
                s.execute("CREATE TABLE IF NOT EXISTS eventdriven_reservations_ktorm(id BIGSERIAL PRIMARY KEY, order_id TEXT NOT NULL, quantity BIGINT NOT NULL)")
                // the shop accepts order IDs of any length, so a table made with the old 80-character column is widened
                s.execute("ALTER TABLE eventdriven_reservations_ktorm ALTER COLUMN order_id TYPE TEXT")
            }
        }
    }

    fun add(orderId: String, quantity: Int) {
        db.insert(KtormReservations) { set(it.orderId, orderId); set(it.quantity, quantity.toLong()) }
    }

    fun count(orderId: String): Int =
        db.from(KtormReservations).select(KtormReservations.id).where { KtormReservations.orderId eq orderId }.totalRecords
}

@Handler
class KtormReservationHandler(private val ledger: ReservationLedger) {
    @EventPattern("order.placed")
    fun reserve(event: OrderPlaced) = ledger.add(event.orderId, event.quantity)
}

@Module(
    imports = [JacksonJsonModule::class, KtormModule::class],
    providers = [ReservationLedger::class, KtormReservationHandler::class],
)
class KtormInventoryModule
