from gen_pages_lib import *

page("ai/overview", "Overview", "Use language models from your services: chat, tools, agents, search by meaning, and tests.", '''
A **large language model (LLM)** such as Claude takes text and produces text. Your application can use one to summarise a support ticket, answer a customer, extract data from a document, or decide which of your functions to call. The `ai` package gives you the pieces, in the same style as the rest of Kest, with no extra SDK:

| Concept | In plain words | Kest |
|---|---|---|
| **Model** | the LLM you call over HTTP | `ChatModel`: `AnthropicModel`, `OpenAiCompatibleModel` |
| **Tool** | a function of yours the model may ask you to run (look up an order) | `@AiTool` |
| **Agent** | a loop: ask the model, run the tools it requests, ask again, until it answers | `Agent` |
| **Embedding** | text turned into numbers so similar meanings are close | `EmbeddingModel`, `KnowledgeBase` |
| **Test model** | a fake model with scripted replies | `FakeChatModel` |

```mermaid
flowchart LR
  U[User question] --> A[Agent]
  A <--> M["Model (Claude, GPT, a local model)"]
  A -->|"model asks for a tool"| T["@AiTool methods<br/>your code and data"]
  T -->|result| A
  A --> R[Answer]
```

```kotlin
Kest.run<AppModule> {
    import(AiModule.forRoot {
        model = AnthropicModel(apiKey = System.getenv("ANTHROPIC_API_KEY"))                // or OpenAiCompatibleModel(...)
        embeddings = OpenAiEmbeddings(apiKey = System.getenv("OPENAI_API_KEY"))
    })
}

@Injectable class Support(private val ai: AiService) {
    fun answer(q: String): String = ai.chat(q, system = "You are a polite support agent for Acme Shop.")
}
```

`AiService` gives you `chat(prompt, system)`, `agent(...)` (a model that can use your methods as tools) and `knowledgeBase()` (search by meaning).

| Page | |
|---|---|
| [Models](/docs/ai/models) | Anthropic, OpenAI-compatible (OpenAI, Ollama, vLLM, ...) and the `ChatModel` interface |
| [Tools](/docs/ai/tools) | `@AiTool`: let a model call your methods |
| [Agents](/docs/ai/agents) | the loop that runs tools until there is an answer, with limits |
| [Embeddings](/docs/ai/embeddings) | search by meaning, and answering from your own documents |
| [Testing](/docs/ai/testing) | a fake model, so tests need no network and cost nothing |

## Things to know before you build

- **A model answers from text; it does not know your data** unless you give it. Two ways to give it data: **tools** (it asks for what it needs) and **retrieval** (you search your documents first and put the best passages in the prompt).
- **Models make mistakes** and can be fooled by text in the data they read (*prompt injection*). Treat model output as **untrusted input**: validate it, never run it as code or SQL, and limit what tools can do.
- **Cost and speed:** every call costs money and takes seconds. Cache, keep prompts short, use `maxTokens`, and run long work in a [queue](/docs/messaging/queues) rather than inside a web request.
- **Keep the API key in the environment**, never in code.

Everything talks to the providers over plain HTTP. **Streaming responses are not built**: `chat` returns the whole reply.
''' + more(("MCP server", "observability/mcp-server")))

page("ai/models", "Models", "Anthropic, OpenAI-compatible providers, and your own.", '''
A model is anything that implements `ChatModel { fun chat(request: ChatRequest): ChatResponse }`. You pick one when you configure the module; the rest of your code does not change.

```kotlin
AnthropicModel(apiKey = System.getenv("ANTHROPIC_API_KEY"), model = "claude-sonnet-5-5")
OpenAiCompatibleModel(apiKey = System.getenv("OPENAI_API_KEY"), model = "gpt-4o")                         // OpenAI
OpenAiCompatibleModel(apiKey = null, model = "llama3", baseUrl = "http://localhost:11434/v1")           // Ollama, vLLM, LM Studio: anything with /chat/completions
```

`OpenAiCompatibleModel` speaks the widely copied `/chat/completions` format, so it also works with many other providers and with **models you run yourself** (no data leaves your network).

## Talk to a model directly

```kotlin
val reply = model.chat(ChatRequest(
    messages = listOf(ChatMessage.user("Summarise this order in one line: $orderJson")),
    system = "Be brief. Answer in English.",      // standing instructions
    maxTokens = 200,                              // the longest answer you will pay for
    temperature = 0.2,                            // 0 = predictable, higher = more varied
)).message.content
```

| Part | Meaning |
|---|---|
| `messages` | the conversation so far: `ChatMessage.user(...)`, `assistant(...)`, `tool(...)` |
| `system` | instructions that frame every answer (role, tone, rules) |
| `maxTokens` | a cap on the length of the answer (a *token* is roughly three quarters of a word) |
| `temperature` | randomness; use low values for extraction and classification |
| `tools` | functions the model may request (set for you by agents) |

A `ChatResponse` has the `message` (text, and `toolCalls` when the model wants a tool), a `stopReason` and `usage` (input and output tokens, for **cost tracking**: log it or export it as a [metric](/docs/platform/metrics)).

## Errors

A bad key, a rate limit (the provider says "slow down") or an unreachable host becomes an `AiException` with the HTTP status. Wrap model calls in [resilience](/docs/reliability/resilience): a time limit, retries with jitter for 429 and 5xx, a circuit breaker, and a fallback ("our assistant is busy, try again").

## Your own provider

Implement `ChatModel`: turn `ChatRequest` into the provider's request and its answer into `ChatResponse`. Everything else (agents, tools, tests) works unchanged.

**Verified** against fake provider servers in the test suite; not run against the live Anthropic or OpenAI APIs from the repository (that needs your keys), so make a first real call in a small test of your own.
''' + more(("Tools", "ai/tools"), ("Testing", "ai/testing"), ("Resilience", "reliability/resilience")))

page("ai/tools", "Tools", "Let a model call your methods.", '''
On its own a model cannot look up an order or check stock. A **tool** is a method of yours that the model may **ask you to run**. You describe the tool (name, what it does, its inputs); the model decides when it is useful and replies "please call `find_order` with `id = 1042`"; Kest runs it and gives the result back; the model then answers using it.

```mermaid
sequenceDiagram
  participant U as User
  participant A as Agent
  participant M as Model
  participant T as Your @AiTool method
  U->>A: "Where is order 1042?"
  A->>M: question + the list of tools
  M-->>A: call find_order(id = "1042")
  A->>T: find("1042")
  T-->>A: Order(shipped, tracking ABC)
  A->>M: the result
  M-->>A: "Order 1042 shipped#59; tracking ABC"
  A-->>U: the answer
```

Mark a method with `@AiTool`. Its **parameter names and types** become the JSON schema the model sees; the **return value** goes back as text (JSON for objects):

```kotlin
@Injectable
class OrderTools(private val orders: OrderRepository) {

    @AiTool("find_order", "Looks an order up by its id. Returns null when there is none.")
    fun find(id: String): Order? = orders.findById(id)

    @AiTool("cancel_order", "Cancels an order that has not shipped. Only call when the customer clearly asks.")
    fun cancel(id: String, reason: String?): String = orders.cancel(id, reason)
}
```

- A **non-nullable** parameter is required; make a parameter nullable (`String?`) to make it optional. (Kotlin default values are not visible to the framework.)
- A tool that **throws** is reported to the model as an error, so it can correct itself (a wrong id, a missing argument) and try again.
- The same method can also be `@McpTool`, to serve it to outside assistants ([MCP](/docs/observability/mcp-server)).
- Add tools by hand: `registry.add("now", "The current date and time") { Instant.now().toString() }`.

## Write good tools

- **The description is the instruction.** Say what it does, what it returns, and when **not** to use it. Models follow descriptions closely.
- **Small, focused tools** beat one giant tool. Prefer `find_order` + `list_orders` over `orders(action, ...)`.
- **Return only what the model needs** (not whole database rows).
- Validate inputs inside the tool as you would for an HTTP endpoint: the model can send wrong values.

## Safety: the model is not your user

What an agent can do is **exactly the tools you give it**.

- Do not give a model a tool you would not give an anonymous caller. **Check permissions inside the tool** against the *real signed-in user* (passed by you), never against something the model says.
- Make **destructive or costly** actions (cancel, refund, send email) require a confirmation step in your own code, or leave them out.
- Text the model reads (a customer's message, a web page) can contain instructions meant to trick it (*prompt injection*). Tools must be safe even if the model is tricked.
- Put **limits** in the tool itself (a refund of at most 50 without a human).
''' + more(("Agents", "ai/agents"), ("MCP server", "observability/mcp-server"), ("Authorization", "security/authorization")))

page("ai/agents", "Agents", "A model that uses tools until it has an answer.", '''
An **agent** is the loop that connects a model to your tools. It asks the model; if the model asks for a tool, the agent runs it, shows the model the result and asks again; when the model answers **without** asking for a tool, that is the final answer.

```kotlin
val agent = ai.agent(system = "You help customers with their orders. Be brief.", maxSteps = 6)
val result = agent.run("Where is order 1042?")

result.text            // the final answer
result.steps           // each step: what the model said, which tools it called, what they returned
result.usage           // tokens used in total
result.stoppedBy       // why it stopped: the model answered, or the step limit
```

```mermaid
flowchart TD
  S[Start: user message] --> Q[Ask the model]
  Q --> D{Did it request tools?}
  D -->|yes| R[Run the tools, add results to the conversation] --> L{Step limit reached?}
  L -->|no| Q
  L -->|yes| X[Stop: stoppedBy = limit]
  D -->|no| F[Final answer]
```

## A conversation

Continue where you left off by passing the earlier messages:

```kotlin
val first = agent.run("Where is order 1042?")
val second = agent.run("And order 1043?", history = first.messages)      // the agent remembers the conversation you pass in
```

Kest keeps no memory by itself: **you** store `result.messages` (in a session or a database) and pass them back. Trim old messages to keep prompts short and cheap.

## Limits are essential

A model can loop, or ask for hundreds of calls. Limits keep cost and risk bounded:

| Limit | Default | Stops |
|---|---|---|
| `maxSteps` | 10 | a model that keeps calling tools forever |
| `maxToolCallsPerStep` | 8 | one that asks for hundreds of calls at once |
| `maxTokens` | provider default | very long answers |

`stoppedBy` tells you which limit was reached; treat it as "no good answer" and respond accordingly.

## Where to run it

The loop is **synchronous** and runs in the caller's thread, and each step is a network call: a request may take many seconds. For anything long, run the agent from a [queue](/docs/messaging/queues) job or a [workflow](/docs/reliability/durable-workflows) and notify the user when done. Put a [time limit and circuit breaker](/docs/reliability/resilience) around the model call.

## Look inside

`result.steps` lists every tool call and its result, which is exactly what you need to **audit** what the agent did and to debug a wrong answer. Log it (without private data) and consider storing it for support.

There is no built-in memory beyond the `history` you pass, and no streaming.
''' + more(("Tools", "ai/tools"), ("Testing", "ai/testing"), ("Durable workflows", "reliability/durable-workflows")))

page("ai/embeddings", "Embeddings", "Find texts by meaning, and answer questions from your own documents.", '''
Searching with keywords misses *"how long do refunds take?"* when your document says *"money is returned within 5 working days"* (no shared words). An **embedding** turns a text into a list of numbers so that texts with **similar meaning are close together**. Then "search" is "find the stored texts closest to the question".

`KnowledgeBase` stores texts with their embeddings and searches them:

```kotlin
val kb = ai.knowledgeBase()                           // needs AiModule.forRoot { embeddings = ... }
kb.add("refunds", "Refunds are paid back within 5 working days.", metadata = mapOf("lang" to "en"))
kb.addAll(mapOf("shipping" to "Orders ship within 24 hours.", "returns" to "You can return items within 30 days."))

val hits = kb.search("how long do refunds take?", k = 3) { it["lang"] == "en" }      // the 3 closest, only English ones
hits.first().text        // "Refunds are paid back within 5 working days."
hits.first().score       // cosine similarity, 0..1 (higher = closer)
```

```mermaid
flowchart LR
  subgraph store[Once: index your documents]
    D1[Doc 1] --> E1[embed] --> V[(Vector store)]
    D2[Doc 2] --> E2[embed] --> V
  end
  Q[Question] --> E3[embed] --> S[nearest vectors] --> V
  S --> T[The best passages]
```

## Answer from your own documents (RAG)

*Retrieval-augmented generation*: search first, then give the best passages to the model as context, so it answers from **your** facts instead of guessing:

```kotlin
fun answer(question: String): String {
    val context = kb.search(question, 4).joinToString("\\n") { it.text }
    return ai.chat(
        "Answer using ONLY this information. If it is not there, say you do not know.\\n\\n$context\\n\\nQuestion: $question",
        system = "You are a support assistant.",
    )
}
```

## Tips

- **Split documents into passages** of a few sentences to a paragraph before adding them; one giant embedding is too vague.
- Store **metadata** (language, product, source) and filter by it.
- Re-index when documents change (`add` with the same id replaces it).
- Show **sources** to the user (the `id` of each hit) so answers can be checked.

## Stores and models

`InMemoryVectorStore` (the default) suits thousands to low hundreds of thousands of texts in one process and **loses them on restart**: re-index at start-up, or implement `VectorStore` (`add`, `remove`, `search`, `size`) over a vector database for more or for persistence. `OpenAiEmbeddings` works with OpenAI and any compatible server (set `baseUrl`); implement `EmbeddingModel` for another provider.
''' + more(("Models", "ai/models"), ("Agents", "ai/agents")))

page("ai/testing", "Testing", "Test AI code without a network or a bill.", '''
Real models are **slow, cost money and give slightly different answers each time**: poor material for unit tests. `FakeChatModel` returns replies **you script** and records every request it received, so tests are fast, free and exact.

```kotlin
val model = FakeChatModel.scripted(
    FakeChatModel.call("find_order", mapOf("id" to "1042")),            // first the "model" asks for a tool
    FakeChatModel.text("Order 1042 ships tomorrow."),                  // then it answers
)
val module = Testing.createModule<AppModule> { import(AiModule.forRoot { this.model = model }) }

val result = module.get<AiService>().agent().run("Where is order 1042?")
assertEquals("Order 1042 ships tomorrow.", result.text)
assertEquals(1, result.steps.first().toolCalls.size)               // the real @AiTool method ran
assertTrue("1042" in model.requests.last().messages.joinToString { it.content })     // the tool result reached the model
```

`FakeChatModel { request -> ... }` computes a reply from the request instead of a fixed script.

## What this tests, and what it does not

It tests **your** code: that the tools work, that prompts contain what they should, that the loop's limits hold, that errors are handled. It does **not** tell you whether a real model gives *good* answers. For that:

- keep a small set of **real** example questions and run them occasionally (not in the normal build), reading the answers;
- assert on **structure** rather than exact wording (the answer mentions the order id; the right tool was called).

## Things to test

- a tool throwing makes the agent recover (script: tool call, then a corrected tool call);
- the step limit stops a looping model (script endless tool calls and expect `stoppedBy`);
- a refusing permission check inside a tool is respected;
- your prompt building, by asserting on `model.requests`.
''' + more(("Tools", "ai/tools"), ("Agents", "ai/agents"), ("Testing", "platform/testing")))

page("mcp/overview", "Overview", "Serve your application to AI assistants with the Model Context Protocol.", '''
The **Model Context Protocol (MCP)** is an open standard that lets AI assistants (Claude, IDE agents, your own agents) use tools and data that *you* provide, in one common way. Instead of each assistant needing custom code for your app, your app serves MCP once and every compatible assistant can use it.

```mermaid
flowchart LR
  subgraph clients[AI assistants]
    C1[Claude] ; C2[IDE agent] ; C3[Your agent]
  end
  clients -- "MCP over HTTP" --> K["Your Kest app<br/>tools, resources, prompts"]
  K --> DB[(Your data and services)]
```

| MCP offers | Meaning | Kest |
|---|---|---|
| **Tools** | actions the assistant can call | `@McpTool` |
| **Resources** | data it can read | `@McpResource` |
| **Prompts** | ready-made questions | `@McpPrompt` |

```kotlin
@Injectable class Inventory {
    @McpTool("find_product", "Looks a product up by SKU", readOnly = true) fun find(sku: String): Product? = ...
    @McpResource("inventory://low-stock", "Low stock") fun lowStock() = ...
    @McpPrompt("restock_plan", "Drafts a plan") fun plan(category: String) = "Plan a restock for $category."
}
Kest.run<AppModule> { import(McpModule.forRoot { name = "inventory"; bearerToken = System.getenv("MCP_TOKEN") }) }
startHttp(NettyHttpAdapter(8080)) { useMiddleware(mcp.middleware("/mcp")) }
```

Parameter names and types become the tool's input schema. A tool that throws is reported to the model as `isError`, not as a protocol error, so it can recover.

## MCP or the `ai` package?

| You want | Use |
|---|---|
| **other** assistants (Claude, an IDE) to use your app | an **MCP server** (this section) |
| **your** application to call a model and let it use your methods | [AI](/docs/ai/overview) and `@AiTool` |

The same method can be both `@McpTool` and `@AiTool`.

Read [MCP server](/docs/observability/mcp-server) for a full walk-through, [Primitives](/docs/mcp/primitives), [Transports](/docs/mcp/transports) and [Testing](/docs/mcp/testing).

Tools without annotations: `tool("echo", "Repeats text", mapOf("text" to "string")) { args -> args["text"] }`. Supported: initialize, ping, tools, resources (fixed URIs), prompts, batches. Not supported: stdio transport, server-sent streaming, resource templates and subscriptions, OAuth.
''' + more(("MCP server", "observability/mcp-server"), ("Primitives", "mcp/primitives"), ("AI", "ai/overview")))

page("mcp/primitives", "Primitives", "Tools, resources and prompts.", '''
MCP has three building blocks. Choosing the right one makes your server easy for an assistant to use.

| Primitive | Annotation | What it is | Think of it as |
|---|---|---|---|
| **Tool** | `@McpTool(name, description, readOnly, destructive)` | an action the assistant can call, with typed arguments | a function call |
| **Resource** | `@McpResource(uri, name, mimeType, description)` | data the assistant can read, at a fixed URI | a document |
| **Prompt** | `@McpPrompt(name, description)` | a reusable prompt template, with arguments | a saved question |

```kotlin
@Injectable
class Inventory(private val repo: ProductRepository) {

    @McpTool("restock", "Adds stock to a product. Changes data.", destructive = false)
    fun restock(sku: String, amount: Int, note: String?): String { repo.add(sku, amount); return "restocked $sku by $amount" }

    @McpTool("find_product", "Looks a product up by SKU", readOnly = true)
    fun find(sku: String): Product? = repo.findBySku(sku)

    @McpResource("inventory://low-stock", "Low stock", "application/json", "Products with fewer than 10 left")
    fun lowStock(): List<Product> = repo.lowStock()

    @McpPrompt("restock_plan", "Drafts a restock plan")
    fun plan(category: String) = "Plan a restock for $category using the inventory://low-stock resource."
}
```

## Tools

Parameter names and types become the tool's **JSON schema**; **non-nullable parameters are required** (make one nullable, `note: String?`, to make it optional: Kotlin defaults are not visible), enums list their values, lists become arrays. A tool's return value is sent as text (JSON for objects). A tool that throws is reported as `isError`.

Set the hints honestly: `readOnly = true` for lookups, `destructive = true` for deletes or irreversible changes. Assistants use them to decide when to ask the human first.

## Resources

Data the assistant **reads** rather than calls: a document, a report, a config. Each has a fixed **URI** (`inventory://low-stock`) and a MIME type (`application/json` by default). Use resources for reference data that does not need arguments.

## Prompts

A **prompt** is a template the *user* picks in their assistant ("Restock plan for ..."). It returns text (a plain `String` becomes one user message) or several `PromptMessage(role, text)` messages. They guide the assistant to use your tools and resources well.

## Which to choose

- Needs **arguments** or **changes something** → tool.
- A fixed piece of **data** to read → resource.
- A **starting question** for people → prompt.

Not supported: resource templates (URIs with parameters) and subscriptions.
''' + more(("Overview", "mcp/overview"), ("MCP server", "observability/mcp-server"), ("Transports", "mcp/transports")))

page("mcp/transports", "Transports", "How an assistant reaches your server.", '''
A **transport** is how the assistant's messages reach your application. Kest serves MCP over **HTTP**: the assistant POSTs JSON-RPC messages to one URL.

```kotlin
app.http(NettyHttpAdapter(8080)) { useMiddleware(mcp.middleware("/mcp")) }       // https://your-host/mcp
```

The server speaks JSON-RPC 2.0 (MCP revisions 2025-06-18, 2025-03-26 and 2024-11-05) over **HTTP POST** to one endpoint, the "Streamable HTTP" transport without server-sent streaming.

- Single messages and **batches** are accepted; notifications get `202` with no body.
- Supported methods: `initialize`, `ping`, `tools/list`, `tools/call`, `resources/list`, `resources/read`, `prompts/list`, `prompts/get`.

## Security

An MCP endpoint can run actions in your system, so **protect it**:

| Setting | |
|---|---|
| `bearerToken = "..."` | requires `Authorization: Bearer ...` (a wrong or missing token is `401`) |
| `authorize = { request -> ... }` | your own check, run after the token check (a team header, an IP allow-list) |
| `allowedOrigins` | rejects **browser** requests from other origins (protects a local server from other websites; empty allows any) |

Serve it over **HTTPS**, give each client its own token if you can, and offer only the tools you want exposed.

```mermaid
sequenceDiagram
  participant A as Assistant
  participant K as /mcp
  A->>K: POST initialize
  K-->>A: capabilities + instructions
  A->>K: POST tools/call find_product
  K-->>A: result
```

## Not supported

The **stdio** transport (an assistant starting your program and talking over standard input), server-sent streaming, resource templates and subscriptions, and OAuth for the MCP endpoint. A client that needs stdio can run a small bridge that forwards to the HTTP endpoint.
''' + more(("Overview", "mcp/overview"), ("Primitives", "mcp/primitives"), ("Testing", "mcp/testing")))

page("mcp/testing", "Testing", "Test tools, resources and prompts without HTTP.", '''
`McpTestClient` calls the server **in-process** and shows what an AI client would see, so you can test your tools like normal code:

```kotlin
val module = Testing.createModule<AppModule> { import(McpModule.forRoot { name = "inventory" }) }
val mcp = McpTestClient(module.get<McpServer>())

assertTrue(mcp.tools().map { it["name"] }.contains("find_product"))
assertEquals("7", mcp.call("find_product", mapOf("sku" to "A1")).text)
assertTrue(mcp.call("explode").isError)                                   // a tool that throws reports an error to the model
assertTrue("B2" in mcp.read("inventory://low-stock"))
assertEquals("user" to "Plan a restock for tools.", mcp.prompt("restock_plan", mapOf("category" to "tools")).single())
assertFailsWith<McpServer.McpError> { mcp.call("no_such_tool") }          // a protocol error carries its JSON-RPC code
```

| Method | Returns |
|---|---|
| `initialize()` | the server's name, version and capabilities |
| `tools()`, `resources()`, `prompts()` | what is offered (so you can check descriptions and schemas) |
| `call(tool, arguments)` | `McpToolResult(text, isError)` |
| `read(uri)` | the resource's text |
| `prompt(name, arguments)` | the messages as role/text pairs |
| `request(method, params)` | any JSON-RPC method; the `result` |

## What to test

- **Schema:** a required argument is required; an optional (nullable) one can be omitted.
- **Errors:** a failing tool gives `isError = true` with a message a model can act on.
- **Permissions:** a tool refuses what the caller may not do.
- **Descriptions:** the list contains the tools you expect (a renamed method silently changes the tool's name).

To test the HTTP layer too (the bearer token, origin checks), post JSON-RPC to the mounted endpoint with `TestServer`.
''' + more(("Overview", "mcp/overview"), ("MCP server", "observability/mcp-server"), ("Testing", "platform/testing")))
