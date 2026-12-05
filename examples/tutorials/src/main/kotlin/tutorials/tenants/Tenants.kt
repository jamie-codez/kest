package tutorials.tenants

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

// NestJS "Multi-tenant SaaS": one application, many customers. Every row carries its tenant, every query is scoped
// to the tenant in the request, and a tenant's plan limits what it may create.

object Tenants : Table<Nothing>("tenants") {
    val code = varchar("code").primaryKey()
    val plan = varchar("plan")          // free or pro
}

object Widgets : Table<Nothing>("widgets") {
    val id = long("id").primaryKey()
    val tenant = varchar("tenant_code")
    val label = varchar("label")
}

/** The tenant of the request, from the `x-tenant` header. A route asks for it by parameter. */
@ParamDecorator(TenantResolver::class)
@Target(AnnotationTarget.VALUE_PARAMETER) @Retention(AnnotationRetention.RUNTIME)
annotation class CurrentTenant

class TenantResolver : ParamResolver<CurrentTenant> {
    override fun resolve(annotation: CurrentTenant, ctx: HttpContext): String =
        ctx.request.header("x-tenant")?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
            ?: throw BadRequestException("The x-tenant header is required")
}

data class WidgetDto(@NotBlank @MaxLength(80) val label: String)
data class WidgetView(val id: Long, val tenant: String, val label: String)

@Injectable
class TenantSchema(service: KtormService) : OnApplicationBootstrap {
    private val db = service.database
    override fun onApplicationBootstrap() {
        db.useConnection { c ->
            c.createStatement().use { s ->
                s.execute("CREATE TABLE IF NOT EXISTS tenants(code VARCHAR(40) PRIMARY KEY, plan VARCHAR(10) NOT NULL)")
                s.execute("CREATE TABLE IF NOT EXISTS widgets(id BIGINT AUTO_INCREMENT PRIMARY KEY, tenant_code VARCHAR(40) NOT NULL, label VARCHAR(80) NOT NULL)")
            }
        }
        if (db.from(Tenants).select().totalRecords == 0) {
            db.insert(Tenants) { set(it.code, "acme"); set(it.plan, "free") }
            db.insert(Tenants) { set(it.code, "globex"); set(it.plan, "pro") }
        }
    }
}

/** The plan limits. Free tenants may hold two widgets; pro tenants may hold fifty. */
object Plans {
    fun limitFor(plan: String): Int = if (plan == "pro") 50 else 2
}

@Injectable
class WidgetService(service: KtormService) {
    private val db = service.database

    private fun requireTenant(code: String): String {
        if (db.from(Tenants).select().where { Tenants.code eq code }.totalRecords == 0) throw NotFoundException("No tenant $code")
        return code
    }

    fun list(tenant: String): List<WidgetView> {
        requireTenant(tenant)
        return db.from(Widgets).select().where { Widgets.tenant eq tenant }.orderBy(Widgets.id.asc())
            .map { WidgetView(it[Widgets.id]!!, it[Widgets.tenant]!!, it[Widgets.label]!!) }
    }

    fun create(tenant: String, label: String): WidgetView {
        val plan = db.from(Tenants).select(Tenants.plan).where { Tenants.code eq requireTenant(tenant) }.map { it[Tenants.plan]!! }.first()
        val held = db.from(Widgets).select().where { Widgets.tenant eq tenant }.totalRecords
        if (held >= Plans.limitFor(plan)) throw ForbiddenException("The $plan plan allows ${Plans.limitFor(plan)} widgets")
        val id = db.insertAndGenerateKey(Widgets) { set(it.tenant, tenant); set(it.label, label) } as Long
        return WidgetView(id, tenant, label)
    }

    /** Looked up by id AND tenant: another tenant's widget is simply not found. */
    fun get(tenant: String, id: Long): WidgetView = db.from(Widgets).select()
        .where { (Widgets.tenant eq tenant) and (Widgets.id eq id) }
        .map { WidgetView(it[Widgets.id]!!, it[Widgets.tenant]!!, it[Widgets.label]!!) }.firstOrNull()
        ?: throw NotFoundException("No widget $id")

    fun delete(tenant: String, id: Long) {
        if (db.delete(Widgets) { (it.tenant eq tenant) and (it.id eq id) } == 0) throw NotFoundException("No widget $id")
    }
}

@Controller("/widgets")
class WidgetController(private val widgets: WidgetService) {
    @Get fun list(@CurrentTenant tenant: String): List<WidgetView> = widgets.list(tenant)

    @Post @HttpCode(201)
    fun create(@CurrentTenant tenant: String, @Body dto: WidgetDto): WidgetView = widgets.create(tenant, dto.label)

    @Get("/{id}")
    fun one(@CurrentTenant tenant: String, @PathParam("id") id: Long): WidgetView = widgets.get(tenant, id)

    @Delete("/{id}")
    fun remove(@CurrentTenant tenant: String, @PathParam("id") id: Long): Map<String, Boolean> {
        widgets.delete(tenant, id)
        return mapOf("deleted" to true)
    }
}

@Module(
    imports = [JacksonJsonModule::class, ValidationModule::class, KtormModule::class],
    controllers = [WidgetController::class],
    providers = [TenantSchema::class, WidgetService::class],
)
class TenantsModule

fun tenantsApp(): Container = Kest.create<TenantsModule> {
    import(KtormModule.register { url = "jdbc:h2:mem:tenants-${System.nanoTime()};DB_CLOSE_DELAY=-1" })
}

fun Container.serveTenants(adapter: io.kest.http.HttpAdapter): RunningServer = http(adapter) {
    usePipes(ValidationPipe::class)
}
