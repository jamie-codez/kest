package tutorials.mongocrud

import io.kest.core.*
import io.kest.http.*
import io.kest.json.jackson.JacksonJsonModule
import io.kest.orm.*
import io.kest.orm.mongo.mongo
import io.kest.validation.*

// NestJS "MongoDB CRUD with Mongoose": a product catalog with create, list, read, partial update, and delete.
// The entity is an ordinary data class; @Repository gives it a generated, typed repository with the CRUD methods built in.

@Entity("products")
data class Product(
    @Id @Generated val id: String? = null,
    val name: String,
    val sku: String,
    val priceCents: Long,
    val active: Boolean = true,
)

@Repository("products")
interface ProductRepository : CrudRepository<Product, String>

data class CreateProductDto(
    @NotBlank @MaxLength(120) val name: String,
    @NotBlank @MaxLength(32) val sku: String,
    @Min(0) val priceCents: Long,
    val active: Boolean = true,
)

/** Every field is optional; only the ones sent change. */
data class UpdateProductDto(
    @MaxLength(120) val name: String? = null,
    @Min(0) val priceCents: Long? = null,
    val active: Boolean? = null,
)

data class ProductView(val id: String, val name: String, val sku: String, val priceCents: Long, val active: Boolean)

private fun Product.view() = ProductView(id!!, name, sku, priceCents, active)

@Injectable
class ProductService(private val products: ProductRepository) {
    fun create(dto: CreateProductDto): ProductView =
        products.insert(Product(name = dto.name, sku = dto.sku, priceCents = dto.priceCents, active = dto.active)).view()

    fun list(): List<ProductView> = products.findAll(Sort.by("name")).map { it.view() }

    fun get(id: String): ProductView = (products.findById(id) ?: throw NotFoundException("No product $id")).view()

    /** Read, change what was sent, and write the whole document back. */
    fun update(id: String, dto: UpdateProductDto): ProductView {
        val current = products.findById(id) ?: throw NotFoundException("No product $id")
        val changed = current.copy(
            name = dto.name ?: current.name,
            priceCents = dto.priceCents ?: current.priceCents,
            active = dto.active ?: current.active,
        )
        return products.update(changed).view()
    }

    fun delete(id: String) {
        if (!products.deleteById(id)) throw NotFoundException("No product $id")
    }
}

@Controller("/products")
class ProductController(private val service: ProductService) {
    @Get fun list(): List<ProductView> = service.list()

    @Post @HttpCode(201)
    fun create(@Body dto: CreateProductDto): ProductView = service.create(dto)

    @Get("/{id}")
    fun one(@PathParam("id") id: String): ProductView = service.get(id)

    @Patch("/{id}")
    fun update(@PathParam("id") id: String, @Body dto: UpdateProductDto): ProductView = service.update(id, dto)

    @Delete("/{id}")
    fun remove(@PathParam("id") id: String): Map<String, Boolean> {
        service.delete(id)
        return mapOf("deleted" to true)
    }
}

@Module(
    imports = [OrmModule::class, JacksonJsonModule::class, ValidationModule::class],
    controllers = [ProductController::class],
    providers = [ProductRepository::class, ProductService::class],
)
class ProductCatalogModule

/** The MongoDB connection. The default is the replica set from tools/test-infra.sh; transactions need a replica set. */
fun mongoCatalogOptions(uri: String = System.getenv("MONGO_URI") ?: "mongodb://localhost:57017/?replicaSet=rs0") = OrmModule.forRoot {
    synchronize = true
    mongo("products", uri, database = System.getenv("MONGO_DATABASE") ?: "kest_tutorials")
}

fun productCatalogApp(uri: String = System.getenv("MONGO_URI") ?: "mongodb://localhost:57017/?replicaSet=rs0"): Container =
    Kest.create<ProductCatalogModule> { import(mongoCatalogOptions(uri)) }

fun Container.serveProducts(adapter: io.kest.http.HttpAdapter): RunningServer = http(adapter) {
    usePipes(ValidationPipe::class)
    useSecurityHeaders()
}
