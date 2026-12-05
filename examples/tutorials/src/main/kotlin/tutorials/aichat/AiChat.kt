package tutorials.aichat

import io.kest.ai.AgentStep
import io.kest.ai.AiModule
import io.kest.ai.AiService
import io.kest.ai.AiTool
import io.kest.ai.ChatMessage
import io.kest.ai.ChatModel
import io.kest.ai.Role
import io.kest.core.Container
import io.kest.core.Controller
import io.kest.core.Injectable
import io.kest.core.Kest
import io.kest.core.Module
import io.kest.http.*
import io.kest.json.jackson.JacksonJsonModule
import io.kest.validation.*
import java.util.concurrent.ConcurrentHashMap

// NestJS "AI chat backend": a chat endpoint that keeps each conversation's history, and an agent that may call
// tools (here: an order lookup) before it answers. The model is a ChatModel: AnthropicModel in production, a scripted fake in tests.

data class ChatDto(@NotBlank @MaxLength(2000) val message: String)
data class ChatReply(val reply: String, val toolsUsed: List<String>, val stoppedBy: String)

data class Order(val id: String, val status: String, val eta: String?)

@Injectable
class Orders {
    private val orders = mapOf(
        "A-100" to Order("A-100", "shipped", "tomorrow"),
        "A-101" to Order("A-101", "processing", null),
    )
    fun find(id: String): Order? = orders[id]
}

/** The tools the model may call. Their descriptions are what the model reads to decide when to use them. */
@Injectable
class OrderTools(private val orders: Orders) {
    @AiTool(name = "order_status", description = "Looks up the status of a customer's order by its id, such as A-100.")
    fun orderStatus(orderId: String): String {
        val o = orders.find(orderId) ?: return "No order $orderId"
        return "Order ${o.id} is ${o.status}" + (o.eta?.let { ", arriving $it" } ?: "")
    }
}

/** Each conversation keeps its messages, so the model sees what was said before. */
@Injectable
class Conversations {
    private val histories = ConcurrentHashMap<String, List<ChatMessage>>()
    fun history(id: String): List<ChatMessage> = histories[id].orEmpty()
    fun save(id: String, messages: List<ChatMessage>) { histories[id] = messages }
}

@Controller("/conversations")
class ChatController(private val ai: AiService, private val conversations: Conversations) {
    private val system = "You are a shop assistant. Use the tools to look up orders; never guess an order's status."

    @Post("/{id}/messages")
    fun send(@PathParam("id") id: String, @Body dto: ChatDto): ChatReply {
        val result = ai.agent(system, maxSteps = 4).run(dto.message, conversations.history(id))
        conversations.save(id, result.messages)
        val tools = result.steps.flatMap { step: AgentStep -> step.toolCalls.map { it.name } }
        return ChatReply(result.text, tools, result.stoppedBy)
    }

    @Get("/{id}/messages")
    fun transcript(@PathParam("id") id: String): List<Map<String, String>> =
        conversations.history(id).filter { it.role != Role.TOOL }.map { m: ChatMessage -> mapOf("role" to m.role.name.lowercase(), "content" to m.content) }
}

@Module(
    imports = [JacksonJsonModule::class, ValidationModule::class],
    controllers = [ChatController::class],
    providers = [Orders::class, OrderTools::class, Conversations::class],
)
class AiChatModule

/** The application with its model. Production: `AnthropicModel(env("ANTHROPIC_API_KEY"))`. */
fun aiChatApp(model: ChatModel): Container = Kest.create<AiChatModule> {
    import(AiModule.forRoot { this.model = model })
}

fun Container.serveAiChat(adapter: io.kest.http.HttpAdapter): RunningServer = http(adapter) {
    usePipes(ValidationPipe::class)
}
