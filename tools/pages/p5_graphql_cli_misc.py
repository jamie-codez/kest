from gen_pages_lib import *
G = "platform/graphql"
page("graphql/quick-start", "Quick start", "Schema-first GraphQL with annotated resolvers.", head(G) + '''

Start the server, open `/graphql` in a browser for the built-in explorer, and send queries with `POST /graphql`.
''' + more(("Resolvers", "graphql/resolvers"), ("Mutations", "graphql/mutations"), ("Subscriptions", "graphql/subscriptions")))
page("graphql/resolvers", "Resolvers", "Classes that answer the fields of your schema, declared like controllers.", ext(G, "Resolvers are declared like controllers") + more(("Mutations", "graphql/mutations"), ("Authorization", "security/authorization")))
page("graphql/mutations", "Mutations", "Fields that change data.", '''
A mutation is a method marked `@Mutation`. Arguments bind **by name** to the field's arguments, and may be your own classes (decoded with the application's codec, so validation annotations apply):

```graphql
input NewOrder { sku: String!  quantity: Int! }
type Mutation { placeOrder(input: NewOrder!): Order!  cancelOrder(id: ID!): Boolean! }
```

```kotlin
@Resolver
class OrderMutations(private val orders: OrderService) {
    @Authenticated @Mutation fun placeOrder(input: NewOrder): Order = orders.place(input)      // the SDL input type is decoded into NewOrder
    @Authenticated @Roles("admin") @Mutation fun cancelOrder(id: String): Boolean = orders.cancel(id)
}
```

```graphql
mutation { placeOrder(input: { sku: "A1", quantity: 2 }) { id total } }
```

An exception thrown by the method becomes a GraphQL error with a clean message and `extensions.code` (`UNAUTHENTICATED`, `FORBIDDEN`, `BAD_USER_INPUT`, `NOT_FOUND`, `CONFLICT`, `INTERNAL_SERVER_ERROR`); unexpected errors are logged and the client sees a generic message. Wrap writes that must succeed together in `@Transactional`.
''' + more(("Resolvers", "graphql/resolvers"), ("Transactions", "data/transactions")))
page("graphql/subscriptions", "Subscriptions", "Push live events over WebSocket (graphql-transport-ws).", ext(G, "Subscriptions") + more(("WebSocket gateways", "websockets/gateways")))
sec = ext(G, "Types: interfaces, unions, enums and scalars")
page("graphql/scalars", "Scalars", "Dates, big numbers, UUIDs, JSON and your own scalar types.", '''
Declare a scalar in the SDL and Kest wires an implementation by name. Ready-made:

| SDL | Kotlin value | Wire format |
|---|---|---|
| `scalar DateTime` | `Instant` | ISO-8601 string |
| `scalar Date` | `LocalDate` | `"2026-11-12"` |
| `scalar Long` | `Long` | a number beyond 32 bits |
| `scalar BigDecimal` | `BigDecimal` | a string, so no precision is lost |
| `scalar UUID` | `UUID` | a string |
| `scalar JSON` | maps, lists, scalars | any JSON value |

```graphql
scalar DateTime
type Query { now: DateTime  day(on: Date!): Date! }
```

Your own:

```kotlin
useGraphQL {
    schema = SCHEMA
    scalar(GraphQLScalarType.newScalar().name("Money").coercing(object : Coercing<Long, String> {
        override fun serialize(r: Any) = "$" + (r as Long) / 100 + "." + "%02d".format(r % 100)
        override fun parseValue(i: Any) = (i as String).removePrefix("$").replace(".", "").toLong()
        override fun parseLiteral(i: Any) = (i as StringValue).value.removePrefix("$").replace(".", "").toLong()
    }).build())
}
```

A scalar declared in the SDL with no implementation stops start-up with a message naming it. A value that does not parse (`day(on: "not a date")`) is a GraphQL error for that query.
''' + more(("Interfaces", "graphql/interfaces"), ("Unions and Enums", "graphql/unions-and-enums")))
page("graphql/interfaces", "Interfaces", "Several object types that share fields.", '''
```graphql
interface Animal { name: String! }
type Dog implements Animal { name: String! barks: Boolean! }
type Cat implements Animal { name: String! lives: Int! }
type Query { animals: [Animal!]! }
```

```kotlin
interface Animal { val name: String }
data class Dog(override val name: String, val barks: Boolean) : Animal
data class Cat(override val name: String, val lives: Int) : Animal

@Query fun animals(): List<Animal> = listOf(Dog("Rex", true), Cat("Tom", 9))
```

```graphql
{ animals { name ... on Dog { barks } ... on Cat { lives } __typename } }
```

The concrete GraphQL type is found from the object's **class name** (`Dog` is the type `Dog`) or, when you return a map, from its `__typename` entry. If neither matches a type of the schema the query fails with a message saying so.
''' + more(("Unions and Enums", "graphql/unions-and-enums"), ("Scalars", "graphql/scalars")))
page("graphql/unions-and-enums", "Unions and Enums", "One of several types, and a fixed set of values.", '''
## Unions

```graphql
union SearchResult = Product | Category
type Query { search(q: String!): [SearchResult!]! }
```

```kotlin
@Query fun search(q: String): List<Any> = products.find(q) + categories.find(q)       // Product and Category are classes named like the types
```

Clients choose fields with `... on Product { sku }`. The type is found the same way as for [interfaces](/docs/graphql/interfaces).

## Enums

```graphql
enum Mood { CALM ANGRY }
type Query { flip(mood: Mood!): Mood! }
```

```kotlin
enum class Mood { CALM, ANGRY }
@Query fun flip(mood: Mood): Mood = if (mood == Mood.CALM) Mood.ANGRY else Mood.CALM
```

A Kotlin or Java enum travels by its name, both ways. An unknown value is an error for that query.
''' + more(("Interfaces", "graphql/interfaces")))
page("graphql/complexity", "Complexity", "Refuse queries designed to exhaust the server.", ext(G, "Query limits") + more(("Going to production", "reference/production")))
page("graphql/other-features", "Data loaders", "Stop N+1 queries: one batch call per request.", ext(G, "Data loaders: no N+1") + more(("Resolvers", "graphql/resolvers")))

# ---- CLI
page("cli/usage", "Usage", "Install the CLI and create a project.", ext("cli", "Install") + "\n\n## Create a project\n\n" + ext("cli", "kest new") + more(("Generating code", "recipes/crud-generator"), ("Libraries", "cli/libraries")))
page("cli/libraries", "Libraries", "Split code into reusable Gradle subprojects.", '''
```bash
kest g library billing-core        # creates libs/billing-core, includes it in settings.gradle.kts, adds it to your build
```

A library is a Gradle subproject under `libs/` with its own `build.gradle.kts` and sources. Put shared modules, entities and providers there and depend on them from any application in the repository (`implementation(project(":libs:billing-core"))`). The Kotlin Symbol Processing plugin runs in each subproject, so a library's `@Module` classes are checked and wired where they are declared. This is the Gradle form of NestJS libraries and workspaces.
''' + more(("Workspaces", "cli/workspaces"), ("Usage", "cli/usage")))
page("recipes/crud-generator", "CRUD generator", "Generate a whole resource with one command.", ext("cli", "kest generate") + "\n\n" + '''
`kest g resource orders` writes a module, controller, service, model and Create/Update DTOs, wired together: a CRUD API you can run immediately.
''' + more(("Usage", "cli/usage")))

# ---- OpenAPI
page("openapi/types-and-parameters", "Types and Parameters", "Request and response models, with examples.", '''
The reference reads your handlers' **types** at build time: request bodies, parameters and results, including nested objects, lists, enums and the validation constraints (`@Size(min = 2)` appears as `minLength`, `@Pattern` as `pattern`). Annotations add descriptions and examples:

| Annotation | On | Adds |
|---|---|---|
| `@ApiProperty(description, example)` | a DTO property | text and an example in the model |
| `@ApiParam(description, example)` | a path, query or header parameter | text and an example |
| `@ApiBody(description, example)` | the body parameter | text and an example |

```kotlin
data class CreateOrder(@ApiProperty("Product code", example = "A1") @NotBlank val sku: String, @ApiProperty("How many", example = "2") @Min(1) val quantity: Int)
```

Errors share one `ErrorResponse` shape. Nothing needs annotating for the reference to be correct; annotations only make it friendlier.
''' + more(("Operations", "openapi/operations"), ("Validation", "http/validation")))
page("openapi/operations", "Operations", "Group, name and describe endpoints.", '''
| Annotation | On | Adds |
|---|---|---|
| `@ApiTag(name, description)` | controller | the section of the sidebar |
| `@ApiOperation(summary, description, deprecated)` | handler | a title and text; a KDoc comment on the handler is used when there is none |
| `@ApiResponse(status, description, type)` | handler | another documented response (repeatable) |

```kotlin
@Controller("/orders") @ApiTag("Orders", "Place and track orders")
class OrdersController {
    @ApiOperation("Place an order", "Reserves stock and charges the card.") @ApiResponse(409, "Out of stock")
    @Post fun place(@Body order: CreateOrder): Order = ...
}
```

Open `/docs` for the site with a **Try it** panel on every endpoint, `/docs/openapi.json` for the OpenAPI 3 export.
''' + more(("Introduction", "platform/api-docs"), ("Decorators", "openapi/decorators")))
page("openapi/decorators", "Decorators", "Mark endpoints as secured or hidden.", '''
| Annotation | On | Effect |
|---|---|---|
| `@ApiBearerAuth` | controller or handler | marks it as needing a bearer token; the **Authorize** button in the reference then sends it |
| `@ApiHidden` | controller or handler | leaves it out of the reference and the export |

```kotlin
@Controller("/admin") @ApiBearerAuth @ApiHidden class InternalController { ... }
```
''' + more(("Operations", "openapi/operations"), ("Authentication", "security/authentication")))
page("openapi/grpc-docs", "gRPC docs", "The same kind of reference site for gRPC services.", ext("messaging/grpc", "gRPC docs: a reference site and sandbox from your .proto files") + more(("gRPC", "messaging/grpc"), ("Introduction", "platform/api-docs")))

# ---- Recipes
page("recipes/serve-static", "Serve static", "Serve a directory of files, such as a front end build.", '''
```kotlin
app.http(adapter) { serveStatic("/assets", "public", index = "index.html", maxAgeSeconds = 3600) }
```

Files under `public/` are served below `/assets` with an `ETag` and `Cache-Control`; a directory request returns its `index.html`. Paths cannot escape the directory. Static files are served before routing, so they do not pass through guards: do not put private files there. For a single-page app put the build output in the directory and serve `index.html` for client-side routes with a catch-all controller.
''' + more(("File upload and streaming", "http/files-streaming"), ("Compression", "http/compression")))

# ---- Data
page("data/pagination", "Pagination", "Page, slice and sort results safely.", ext("data/orm", "Pagination") + more(("TypeORM (ORM basics)", "data/orm"), ("Going to production", "reference/production")))

# ---- MCP
M = "platform/reliability"
page("mcp/overview", "Overview", "Expose your application to AI assistants with the Model Context Protocol.", ext(M, "MCP server (`mcp`)").split("```kotlin")[0] + "\nAn MCP server lets an AI assistant (Claude, an IDE agent) call into your application: look things up, run actions, read data. Kest serves the protocol from the same container as your HTTP API, so tools are ordinary provider methods.\n\n" + '''
```kotlin
@Injectable class Inventory(private val repo: ProductRepository) {
    @McpTool("find_product", "Looks a product up by SKU", readOnly = true) fun find(sku: String): Product? = repo.findBySku(sku)
}
Kest.run<AppModule> { import(McpModule.forRoot { name = "inventory"; bearerToken = System.getenv("MCP_TOKEN") }) }
app.http(NettyHttpAdapter(8080)) { useMiddleware(mcp.middleware("/mcp")) }
```
''' + more(("Primitives", "mcp/primitives"), ("Transports", "mcp/transports")))
page("mcp/primitives", "Primitives", "Tools, resources and prompts.", '''
| Primitive | Annotation | What it is |
|---|---|---|
| **Tool** | `@McpTool(name, description, readOnly, destructive)` | an action the assistant can call, with typed arguments |
| **Resource** | `@McpResource(uri, name, mimeType, description)` | data the assistant can read, at a fixed URI |
| **Prompt** | `@McpPrompt(name, description)` | a reusable prompt template, with arguments |

```kotlin
@McpTool("restock", "Adds stock") fun restock(sku: String, amount: Int, level: Level = Level.LOW, note: String?): String = ...
@McpResource("inventory://low-stock", "Low stock") fun lowStock(): List<Product> = repo.lowStock()
@McpPrompt("restock_plan", "Drafts a plan") fun plan(category: String) = "Plan a restock for $category."
```

Parameter names and types become the tool's JSON schema; **non-nullable parameters are required**, enums list their values, lists become arrays. A tool's return value is sent as text (JSON for objects). A tool that **throws** is reported to the model as an error result (`isError`), not as a protocol error, so the assistant can read the message and try again. A tool without an annotated method: `tool("echo", "Repeats text", mapOf("text" to "string")) { args -> args["text"] }`. Mark tools that only read with `readOnly = true` and dangerous ones `destructive = true`: assistants use the hints to decide whether to ask the user first.
''' + more(("Overview", "mcp/overview"), ("Transports", "mcp/transports")))
page("mcp/transports", "Transports", "How a client reaches the server.", '''
The server speaks JSON-RPC 2.0 (MCP revisions 2025-06-18, 2025-03-26 and 2024-11-05) over **HTTP POST** to one endpoint, the "Streamable HTTP" transport without server-sent streaming. Mount it on your HTTP server:

```kotlin
app.http(NettyHttpAdapter(8080)) { useMiddleware(mcp.middleware("/mcp")) }
```

- Single messages and **batches** are accepted; notifications get `202` with no body.
- **Authentication:** `bearerToken = "..."` requires `Authorization: Bearer ...`; `authorize = { request -> ... }` is your own check. `allowedOrigins` rejects browser requests from other origins (protects a local server from DNS-rebinding).
- Supported methods: `initialize`, `ping`, `tools/list`, `tools/call`, `resources/list`, `resources/read`, `prompts/list`, `prompts/get`.

Not supported: the **stdio** transport, server-sent streaming, resource templates and subscriptions, and OAuth for the MCP endpoint. A client that needs stdio can run a small bridge to the HTTP endpoint.
''' + more(("Overview", "mcp/overview"), ("Primitives", "mcp/primitives")))
print("p5 done")
