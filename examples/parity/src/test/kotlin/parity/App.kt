package parity

import io.kest.cache.*
import io.kest.config.ConfigModule
import io.kest.config.ConfigService
import io.kest.core.*
import io.kest.events.EventEmitter
import io.kest.events.EventEmitterModule
import io.kest.events.OnEvent
import io.kest.http.*
import io.kest.json.jackson.JacksonJsonModule
import io.kest.schedule.*
import io.kest.security.*
import io.kest.throttler.*
import java.util.concurrent.atomic.AtomicInteger

class Profile(val id: String, val roles: Set<String>, val greeting: String)

@Injectable
class Counters {
    val interval = AtomicInteger(); val timeout = AtomicInteger(); val cron = AtomicInteger(); val computed = AtomicInteger()
    val orders = java.util.Collections.synchronizedList(ArrayList<String>()); val everything = java.util.Collections.synchronizedList(ArrayList<String>())
}

@Injectable
class Jobs(private val c: Counters) {
    @Interval(40) fun tick() { c.interval.incrementAndGet() }
    @Timeout(30) fun once() { c.timeout.incrementAndGet() }
    @Cron("* * * * * *") fun everySecond() { c.cron.incrementAndGet() }
}

class OrderCreated(val id: String)

@Injectable
class Listeners(private val c: Counters) {
    @OnEvent("order.created") fun created(e: OrderCreated) { c.orders += "created:${e.id}" }
    @OnEvent("order.*", priority = 10) fun anyOrder(e: Any?) { c.everything += "order-star" }
    @OnEvent("**") fun all() { c.everything += "all" }
    @OnEvent("order.failed") fun failed() { throw IllegalStateException("boom") }
}

@Controller("/api")
class ApiController(private val config: ConfigService, private val cache: CacheService, private val counters: Counters, private val jwt: JwtService) {
    @Public @Get("/config") fun config() = mapOf("name" to config.getString("app.name", "?"), "port" to config.getInt("app.port", 0), "debug" to config.getBoolean("app.debug", false))

    @Get("/me") fun me(who: Principal, p: JwtPrincipal?) = Profile(who.id, who.roles, "hello ${p?.claims?.get("name")}")
    @Role("ADMIN") @Get("/admin") fun admin() = "admin area"

    @Public @Post("/login") fun login(@QueryParam user: String, @QueryParam(defaultValue = "USER") role: String) = mapOf("token" to jwt.sign(mapOf("sub" to user, "roles" to listOf(role), "name" to user.uppercase())))

    @Public @Throttle(limit = 3, ttlSeconds = 60) @Get("/limited") fun limited() = "ok"
    @Public @SkipThrottle @Get("/unlimited") fun unlimited() = "ok"

    @Public @UseInterceptors(CacheInterceptor::class) @CacheTtl(60) @Get("/slow") fun slow(): Map<String, Int> = mapOf("computed" to counters.computed.incrementAndGet())
    @Public @Get("/wrap") fun wrap(): Int = cache.wrap("wrapped") { counters.computed.incrementAndGet() + 100 }
}

@Module(imports = [JacksonJsonModule::class, io.kest.config.ConfigModule::class, JwtModule::class, io.kest.throttler.ThrottlerModule::class,
    io.kest.cache.CacheModule::class, io.kest.schedule.ScheduleModule::class, EventEmitterModule::class],
    providers = [Counters::class, Jobs::class, Listeners::class], controllers = [ApiController::class])
class ParityModule
