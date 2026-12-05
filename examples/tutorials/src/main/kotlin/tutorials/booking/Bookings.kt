package tutorials.booking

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

// NestJS "Booking system": rooms, and bookings that may not overlap. The check and the insert happen under one lock
// and one transaction, so two people cannot take the same slot at the same moment.

object Rooms : Table<Nothing>("rooms") {
    val id = long("id").primaryKey()
    val label = varchar("room_label")
}

object Bookings : Table<Nothing>("bookings") {
    val id = long("id").primaryKey()
    val roomId = long("room_id")
    val guest = varchar("guest")
    val startsAt = long("starts_at")   // epoch seconds
    val endsAt = long("ends_at")
}

data class RoomView(val id: Long, val label: String)
data class BookingView(val id: Long, val roomId: Long, val guest: String, val startsAt: Long, val endsAt: Long)
data class NewBookingDto(@NotBlank @MaxLength(80) val guest: String, @Min(0) val startsAt: Long, @Min(1) val endsAt: Long)

@Injectable
class BookingSchema(service: KtormService) : OnApplicationBootstrap {
    private val db = service.database
    override fun onApplicationBootstrap() {
        db.useConnection { c ->
            c.createStatement().use { s ->
                s.execute("CREATE TABLE IF NOT EXISTS rooms(id BIGINT AUTO_INCREMENT PRIMARY KEY, room_label VARCHAR(80) NOT NULL)")
                s.execute("CREATE TABLE IF NOT EXISTS bookings(id BIGINT AUTO_INCREMENT PRIMARY KEY, room_id BIGINT NOT NULL, guest VARCHAR(80) NOT NULL, starts_at BIGINT NOT NULL, ends_at BIGINT NOT NULL)")
            }
        }
        if (db.from(Rooms).select(Rooms.id).totalRecords == 0) {
            db.insert(Rooms) { set(it.label, "Blue room") }
            db.insert(Rooms) { set(it.label, "Garden pod") }
        }
    }
}

@Injectable
class BookingService(service: KtormService) {
    private val db = service.database
    private val lock = Any()

    fun rooms(): List<RoomView> = db.from(Rooms).select().orderBy(Rooms.id.asc()).map { RoomView(it[Rooms.id]!!, it[Rooms.label]!!) }

    fun bookings(roomId: Long): List<BookingView> = db.from(Bookings).select().where { Bookings.roomId eq roomId }
        .orderBy(Bookings.startsAt.asc()).map { it.toBooking() }

    fun book(roomId: Long, dto: NewBookingDto): BookingView {
        if (dto.endsAt <= dto.startsAt) throw BadRequestException("A booking must end after it starts")
        synchronized(lock) {
            db.useTransaction {
                if (db.from(Rooms).select(Rooms.id).where { Rooms.id eq roomId }.totalRecords == 0) throw NotFoundException("No room $roomId")
                val clash = db.from(Bookings).select().where {
                    (Bookings.roomId eq roomId) and (Bookings.startsAt less dto.endsAt) and (Bookings.endsAt greater dto.startsAt)
                }.totalRecords
                if (clash > 0) throw ConflictException("The room is already booked for part of that time")
                val id = db.insertAndGenerateKey(Bookings) {
                    set(it.roomId, roomId); set(it.guest, dto.guest); set(it.startsAt, dto.startsAt); set(it.endsAt, dto.endsAt)
                } as Long
                return BookingView(id, roomId, dto.guest, dto.startsAt, dto.endsAt)
            }
        }
    }

    fun cancel(id: Long) {
        if (db.delete(Bookings) { it.id eq id } == 0) throw NotFoundException("No booking $id")
    }

    private fun org.ktorm.dsl.QueryRowSet.toBooking() =
        BookingView(this[Bookings.id]!!, this[Bookings.roomId]!!, this[Bookings.guest]!!, this[Bookings.startsAt]!!, this[Bookings.endsAt]!!)
}

@Controller("/rooms")
class RoomController(private val bookings: BookingService) {
    @Get fun rooms(): List<RoomView> = bookings.rooms()

    @Get("/{id}/bookings")
    fun list(@PathParam("id") id: Long): List<BookingView> = bookings.bookings(id)

    @Post("/{id}/bookings") @HttpCode(201)
    fun book(@PathParam("id") id: Long, @Body dto: NewBookingDto): BookingView = bookings.book(id, dto)
}

@Controller("/bookings")
class BookingController(private val service: BookingService) {
    @Delete("/{id}")
    fun cancel(@PathParam("id") id: Long): Map<String, Boolean> {
        service.cancel(id)
        return mapOf("cancelled" to true)
    }
}

@Module(
    imports = [JacksonJsonModule::class, ValidationModule::class, KtormModule::class],
    controllers = [RoomController::class, BookingController::class],
    providers = [BookingSchema::class, BookingService::class],
)
class BookingModule

fun bookingApp(): Container = Kest.create<BookingModule> {
    import(KtormModule.register { url = "jdbc:h2:mem:bookings-${System.nanoTime()};DB_CLOSE_DELAY=-1" })
}

fun Container.serveBookings(adapter: io.kest.http.HttpAdapter): RunningServer = http(adapter) {
    usePipes(ValidationPipe::class)
}
