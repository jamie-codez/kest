package store.data

import io.kest.core.Module
import io.kest.orm.*
import java.math.BigDecimal
import java.time.Instant
import java.util.UUID

// ---- PostgreSQL ("main") ----

enum class UserRole { ADMIN, CUSTOMER }

@Entity("users")
data class User(
    @Id @Generated val id: Long = 0,
    @Unique val email: String,
    val name: String,
    val role: UserRole = UserRole.CUSTOMER,
    val active: Boolean = true,
    val createdAt: Instant = Instant.now(),
    @Version val version: Long = 0,
)

@Entity("products")
data class Product(
    @Id @Generated val id: UUID? = null,
    val name: String,
    val price: BigDecimal,
    val stock: Int,
    @Version val version: Long = 0,
)

enum class OrderStatus { PLACED, SHIPPED, CANCELLED }

@Entity("orders")
data class Order(
    @Id @Generated val id: Long = 0,
    val userId: Long,
    val productId: UUID,
    val quantity: Int,
    val total: BigDecimal,
    val status: OrderStatus = OrderStatus.PLACED,
    val placedAt: Instant = Instant.now(),
)

@Repository("main")
interface UserRepository : CrudRepository<User, Long> {
    fun findByEmail(email: String): User?
    fun findByRoleAndActive(role: UserRole, active: Boolean): List<User>
    fun findByNameContainingOrderByCreatedAtDesc(name: String): List<User>
    fun countByActiveTrue(): Long
}

@Repository("main")
interface ProductRepository : CrudRepository<Product, UUID> {
    fun findByStockLessThan(limit: Int): List<Product>
    fun findByPriceBetween(min: BigDecimal, max: BigDecimal): List<Product>
}

@Repository("main")
interface OrderRepository : CrudRepository<Order, Long> {
    fun findByUserIdOrderByPlacedAtDesc(userId: Long): List<Order>
}

// ---- MySQL ("reports") ----

@Entity("audit_log")
data class AuditEntry(
    @Id @Generated val id: Long = 0,
    val actor: String,
    val action: String,
    val detail: String? = null,
    val at: Instant = Instant.now(),
)

@Repository("reports")
interface AuditRepository : CrudRepository<AuditEntry, Long> {
    fun findTop10ByActorOrderByIdDesc(actor: String): List<AuditEntry>

    @NativeQuery("select * from audit_log where action like :pattern order by id desc")
    fun search(pattern: String): List<AuditEntry>
}

// ---- MongoDB ("events") ----

@Entity("events")
data class Event(
    @Id @Generated val id: String? = null,
    val type: String,
    val payload: String,
    val at: Instant = Instant.now(),
)

@Repository("events")
interface EventRepository : CrudRepository<Event, String> {
    fun findByTypeOrderByAtDesc(type: String): List<Event>
    fun findByTypeIn(types: List<String>): List<Event>
}

@Module(
    providers = [UserRepository::class, ProductRepository::class, OrderRepository::class, AuditRepository::class, EventRepository::class],
    exports = [UserRepository::class, ProductRepository::class, OrderRepository::class, AuditRepository::class, EventRepository::class],
    global = true,
)
class DataModule
