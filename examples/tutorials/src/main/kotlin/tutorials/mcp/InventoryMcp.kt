package tutorials.mcp

import io.kest.core.Container
import io.kest.core.Injectable
import io.kest.core.Kest
import io.kest.core.Module
import io.kest.http.RunningServer
import io.kest.http.http
import io.kest.json.jackson.JacksonJsonModule
import io.kest.mcp.McpModule
import io.kest.mcp.McpPrompt
import io.kest.mcp.McpResource
import io.kest.mcp.McpServer
import io.kest.mcp.McpTool

// NestJS-style "MCP server": an inventory service that AI assistants can use. Annotated methods become tools
// (what the assistant may do), resources (what it may read) and prompts (ready-made instructions).
// The server is mounted on /mcp behind a bearer token, so only the assistants you configure can reach it.

data class Product(val sku: String, val name: String, val stock: Int)

@Injectable
class Inventory {
    private val products = linkedMapOf(
        "A1" to Product("A1", "Ceramic mug", 7),
        "B2" to Product("B2", "Glass jug", 1),
    )
    fun find(sku: String): Product? = products[sku]
    fun lowStock(threshold: Int = 3): List<Product> = products.values.filter { it.stock < threshold }
    fun restock(sku: String, amount: Int): Product {
        val current = products[sku] ?: error("No product $sku")
        return current.copy(stock = current.stock + amount).also { products[sku] = it }
    }
}

@Injectable
class InventoryTools(private val inventory: Inventory) {
    @McpTool("find_product", "Looks a product up by its SKU", readOnly = true)
    fun find(sku: String): Product? = inventory.find(sku)

    @McpTool("restock", "Adds stock to a product. Changes the inventory, so confirm the amount first.")
    fun restock(sku: String, amount: Int): String {
        require(amount in 1..500) { "amount must be between 1 and 500" }
        val p = inventory.restock(sku, amount)
        return "${p.name} now has ${p.stock} in stock"
    }

    @McpResource("inventory://low-stock", "Products running low", "application/json", "Products with fewer than three in stock")
    fun lowStock(): List<Product> = inventory.lowStock()

    @McpPrompt("restock_plan", "Drafts a restock plan from the low-stock list")
    fun restockPlan(): String = "Read inventory://low-stock, then propose an amount for each product and wait for approval before calling restock."
}

@Module(imports = [JacksonJsonModule::class], providers = [Inventory::class, InventoryTools::class])
class InventoryMcpModule

fun inventoryMcpApp(token: String = "tutorial-token"): Container = Kest.create<InventoryMcpModule> {
    import(McpModule.register {
        name = "inventory"
        instructions = "Use find_product before restock. Never restock without the user's approval."
        bearerToken = token
    })
}

/** Mounts the MCP endpoint at /mcp. Other routes are not part of this server. */
fun Container.serveInventoryMcp(adapter: io.kest.http.HttpAdapter): RunningServer {
    val mcp = get(McpServer::class)
    return http(adapter) { useMiddleware(mcp.middleware("/mcp")) }
}
