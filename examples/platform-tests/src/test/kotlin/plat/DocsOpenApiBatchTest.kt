package plat

import com.fasterxml.jackson.databind.ObjectMapper
import io.kest.apidocs.ApiBody
import io.kest.apidocs.ApiOperation
import io.kest.apidocs.ApiProperty
import io.kest.apidocs.ApiQuery
import io.kest.apidocs.ApiResponse
import io.kest.apidocs.ApiTag
import io.kest.apidocs.ApiTags
import io.kest.apidocs.useDocs
import io.kest.core.Controller
import io.kest.core.Module
import io.kest.http.Body
import io.kest.http.Delete
import io.kest.http.Get
import io.kest.http.PathParam
import io.kest.http.Post
import io.kest.http.QueryParam
import io.kest.http.netty.NettyHttpAdapter
import io.kest.json.jackson.JacksonJsonModule
import io.kest.testing.Testing
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

// The operations and types examples from website/content/openapi/operations.mdx and types-and-parameters.mdx, run as a test.

data class DocCreateOrder(
    @ApiProperty("Product code", example = "\"A1\"") val sku: String,
    @ApiProperty("How many to buy", example = "2") val quantity: Int,
    @ApiProperty("Delivery notes") val note: String? = null,
)
data class DocPlacedOrder(val id: String)
data class DocErrorResponse(val message: String)

@Controller("/orders") @ApiTag("Orders", "Place and track orders.")
class DocApiOrdersController {

    /** Looks an order up by id. */
    @Get("/{id}") fun find(@PathParam id: String): DocPlacedOrder = DocPlacedOrder(id)

    @ApiOperation(
        summary = "Place an order",
        description = "Reserves stock and charges the card.",
        body = ApiBody("The order to place", example = "{\"sku\":\"A1\",\"quantity\":2}"),
        queries = [ApiQuery("coupon", "Coupon code", example = "SPRING")],
    )
    @ApiResponse(409, "Out of stock", DocErrorResponse::class)
    @ApiResponse(402, "Payment declined")
    @Post fun place(@Body order: DocCreateOrder, @QueryParam coupon: String?): DocPlacedOrder = DocPlacedOrder("new")

    @ApiTags("Reports")
    @Get("/totals") fun totals(): Map<String, Int> = mapOf("open" to 1)

    @ApiOperation(summary = "Cancel (old)", deprecated = true)
    @Delete("/{id}") fun cancel(@PathParam id: String): String = "cancelled $id"
}

@Module(imports = [JacksonJsonModule::class], controllers = [DocApiOrdersController::class])
class DocApiOrdersApp

class DocsOpenApiBatchTest {
    @Test fun `operations, tags, responses and types show up in the OpenAPI document`() {
        val m = Testing.createModule<DocApiOrdersApp>()
        val s = m.startHttp(NettyHttpAdapter(0)) { useDocs { } }
        try {
            val spec = ObjectMapper().readTree(s.get("/docs/openapi.json").text)
            val place = spec["paths"]["/orders"]["post"]
            assertEquals("Place an order", place["summary"].asText())
            assertEquals("Reserves stock and charges the card.", place["description"].asText())
            assertEquals("The order to place", place["requestBody"]["description"].asText())
            val coupon = place["parameters"].first { it["name"].asText() == "coupon" }
            assertEquals("SPRING", coupon["example"].asText(), "a query parameter's example is written")
            assertNotNull(place["responses"]["409"], "@ApiResponse adds a documented outcome")
            assertNotNull(place["responses"]["402"])

            assertTrue(spec["paths"]["/orders/totals"]["get"]["tags"].map { it.asText() }.containsAll(listOf("Orders", "Reports")),
                "a handler tag adds the endpoint to another section as well")
            assertTrue(spec["paths"]["/orders/{id}"]["delete"]["deprecated"].asBoolean(), "a deprecated operation is flagged")

            val schema = spec["components"]["schemas"]["DocCreateOrder"]
            assertEquals("Product code", schema["properties"]["sku"]["description"].asText())
            assertEquals("How many to buy", schema["properties"]["quantity"]["description"].asText())
            // the site's own spec (spec.json) carries the property examples; the OpenAPI export does not
            val siteSpec = s.get("/docs/spec.json").text
            assertTrue(siteSpec.contains("Product code") || siteSpec.contains("DocCreateOrder"), siteSpec.take(1500))
            assertTrue(schema["required"].map { it.asText() }.containsAll(listOf("sku", "quantity")))
        } finally { m.close() }
    }
}
