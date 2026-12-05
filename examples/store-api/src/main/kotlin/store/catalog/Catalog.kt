package store.catalog

import io.kest.core.Controller
import io.kest.core.Module
import io.kest.apidocs.*
import io.kest.http.*
import io.kest.validation.NotBlank
import io.kest.validation.PositiveOrZero
import io.kest.validation.Positive
import store.auth.Public
import store.data.Product
import store.data.ProductRepository
import java.math.BigDecimal
import java.util.UUID

data class CreateProductDto(
    @ApiProperty("Product name", "\"Widget\"") @NotBlank val name: String,
    @ApiProperty("Unit price, greater than zero", "9.99") val price: BigDecimal,
    @ApiProperty("Units in stock", "25") @PositiveOrZero val stock: Int,
)

/** The catalogue. Reading is public. */
@ApiTags("Products")
@Controller("/products")
class ProductsController(private val products: ProductRepository) {

    /** List products */
    @Public
    @ApiOperation(queries = [ApiQuery("lowStock", "Only products with fewer than this many in stock", "5")])
    @Get
    fun list(@QueryParam lowStock: Int?): List<Product> =
        if (lowStock != null) products.findByStockLessThan(lowStock) else products.findAll()

    /** Get a product */
    @Public
    @Get("/{id}")
    fun get(@PathParam id: UUID): Product = products.findById(id) ?: throw NotFoundException("Product $id not found")

    /** Add a product */
    @Role("ADMIN")
    @Post
    fun create(@Body body: CreateProductDto): Product {
        if (body.price.signum() <= 0) throw BadRequestException("price must be positive")
        return products.save(Product(name = body.name, price = body.price, stock = body.stock))
    }

    /** Delete a product */
    @Role("ADMIN")
    @Delete("/{id}")
    fun delete(@PathParam id: UUID) {
        if (!products.deleteById(id)) throw NotFoundException("Product $id not found")
    }
}

@Module(controllers = [ProductsController::class])
class CatalogModule
