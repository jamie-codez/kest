package tutorials.eventdriven

import io.kest.core.ConfigurableModule
import io.kest.core.Module
import io.kest.json.jackson.JacksonJsonModule
import io.kest.microservices.EventPattern
import io.kest.microservices.Handler
import io.kest.orm.*

// The inventory service with its reservations in a TypeORM-style table: an entity, and a generated repository that the handler is given.
// Like Shop.kt, this service has no HTTP and reacts to `order.placed`. Each reaction is one row in the database.

/** The datasource the inventory service writes to, configured the way `TypeOrmModule.forRoot` is. */
@Module object InventoryDatabase : ConfigurableModule {
    override fun definition() = OrmModule.forRoot {
        synchronize = true                     // create the table at start (development)
        postgres("inventory", "jdbc:postgresql://localhost:55432/kest", "kest", "kest")
    }
}

@Entity("eventdriven_reservations_orm", connection = "inventory")
data class Reservation(@Id @Generated val id: Long? = null, val orderId: String, val quantity: Int)

@Repository interface ReservationRepository : CrudRepository<Reservation, Long> {
    fun findByOrderId(orderId: String): Reservation?
    fun countByOrderId(orderId: String): Long
}

@Handler
class OrmReservationHandler(private val reservations: ReservationRepository) {
    @EventPattern("order.placed")
    fun reserve(event: OrderPlaced) { reservations.insert(Reservation(orderId = event.orderId, quantity = event.quantity)) }
}

@Module(
    imports = [InventoryDatabase::class, JacksonJsonModule::class],
    providers = [ReservationRepository::class, OrmReservationHandler::class],
)
class OrmInventoryModule
