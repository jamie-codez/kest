from gen_pages_lib import *

page("graphql/directives", "Directives", "Put behaviour on a field from the schema: @upper, @auth(role: ...), @deprecated.", '''
A directive is an annotation in the schema that changes how a field behaves. Declare it in the SDL, put it on fields, and implement it once in `useGraphQL`:

```graphql
directive @upper on FIELD_DEFINITION
directive @auth(role: String!) on FIELD_DEFINITION

type Query {
  greeting: String @upper
  secrets: [String!]! @auth(role: "admin")
}
```

```kotlin
useGraphQL {
    schema = SDL
    directive("upper") { _, _, next -> (next() as String).uppercase() }
    directive("auth") { args, env, next ->
        val user = env.graphQlContext.get<Principal?>("principal") ?: throw UnauthorizedException()
        if (args["role"] !in user.roles) throw ForbiddenException()
        next()
    }
}
```

The handler receives the arguments written at the use site (`args`), the `DataFetchingEnvironment` (`env`), and `next`, which runs the field's own resolver. Not calling `next()` skips the resolver; changing its result changes the response.

`@deprecated(reason: "...")` is built into GraphQL and needs no code.

Use directives when the rule belongs to the **schema** (every client can see `@auth(role: "admin")` in introspection). Use [guards](/docs/concepts/guards) (`@Authenticated`, `@Roles`) when the rule belongs to the **resolver method**.
''' + more(("Field middleware", "graphql/field-middleware"), ("Resolvers", "graphql/resolvers")))

page("graphql/field-middleware", "Field middleware", "Wrap every resolver call: timing, logging, caching.", '''
Middleware wraps **every** resolver method (`@Query`, `@Mutation`, `@Subscription`, `@ResolveField`). It sees the field and decides what happens around `next()`:

```kotlin
useGraphQL {
    schema = SDL
    middleware { env, next ->
        val start = System.nanoTime()
        try { next() }
        finally { log.info("${env.field.name} took ${(System.nanoTime() - start) / 1_000_000} ms") }
    }
}
```

Several `middleware { }` blocks run in the order you add them, the first being outermost. A middleware may change the result, return a cached value without calling `next()`, or throw (the error reaches the client like any resolver error).

It does **not** run for plain property reads (a `name` field on a returned object); only for resolver methods. To affect specific fields only, use a [directive](/docs/graphql/directives).
''' + more(("Directives", "graphql/directives"), ("Plugins", "graphql/plugins")))

page("graphql/plugins", "Plugins", "Hook into query execution with a graphql-java Instrumentation.", '''
A plugin is a graphql-java `Instrumentation`: it is told when a query starts and ends, when parsing and validation run, and when each field is fetched. Use it for tracing, metrics, persisted queries and caching. To wrap each **resolver** rather than the whole query, use [middleware](/docs/graphql/field-middleware) instead.

## Time every query

```kotlin
import graphql.ExecutionResult
import graphql.execution.instrumentation.*
import io.kest.core.Logger

class QueryTimer : SimplePerformantInstrumentation() {
    private val log = Logger("GraphQL")

    override fun beginExecution(p: InstrumentationExecutionParameters, s: InstrumentationState?): InstrumentationContext<ExecutionResult> {
        val started = System.nanoTime()
        return SimpleInstrumentationContext.whenCompleted { _, error ->
            val ms = (System.nanoTime() - started) / 1_000_000
            log.log("query took $ms ms${if (error != null) " and failed: ${error.message}" else ""}: ${p.query.take(60)}")
        }
    }
}
```

## Register it

```kotlin
useGraphQL {
    schema = SDL
    plugin(QueryTimer())
    plugin(TracingInstrumentation())      // graphql-java's tracing: per-field timings in the response
}
```

`TracingInstrumentation` is graphql-java's own, from `graphql.execution.instrumentation.tracing`. Your plugins and the built-in depth and complexity limits ([Complexity](/docs/graphql/complexity)) all run together.

## Add to every response

`responseExtensions` adds entries to the `extensions` of every result, for example a server name or a trace id:

```kotlin
useGraphQL {
    schema = SDL
    responseExtensions = { _ -> mapOf("server" to "orders-1") }
}
```

## Plugin or middleware?

| | Plugin (`plugin`) | Middleware (`middleware`) |
|---|---|---|
| runs around | the whole query: parse, validate, execute | each resolver call |
| typical use | tracing, query metrics, persisted queries | a check or timing around one field |
| sees | the query text and variables, the final result | the field and the value it returns |

## Test it

`DocsGraphQLTest` in `examples/platform-tests/src/test/kotlin/plat/DocsExamplesTest.kt` runs the query timer, `TracingInstrumentation` and `responseExtensions` from this page against a real schema.
''' + more(("Complexity", "graphql/complexity"), ("Field middleware", "graphql/field-middleware")))

page("graphql/extensions", "Extensions", "Add your own data to the response's extensions.", '''
A GraphQL response may carry an `extensions` object next to `data` and `errors`. Set `responseExtensions` to compute it for every result:

```kotlin
useGraphQL {
    schema = SDL
    responseExtensions = { result -> mapOf("requestId" to RequestContext.current()?.requestId, "errors" to result.errors.size) }
}
```

```json
{ "data": { "greeting": "hello" }, "extensions": { "requestId": "9f1c", "errors": 0 } }
```

Errors already carry `extensions.code` and `extensions.status` (see [Resolvers](/docs/graphql/resolvers)); your entries are merged with whatever the engine adds.
''' + more(("Plugins", "graphql/plugins"), ("Resolvers", "graphql/resolvers")))

page("graphql/generating-sdl", "Generating SDL", "Code-first: leave the schema out and Kest writes it from your resolvers and classes.", '''
You may write the schema by hand (schema-first) or **leave it out** and let Kest generate it from the resolver methods and the classes they use (code-first):

```kotlin
data class Product(val id: String, val name: String, val price: Long?)
data class NewProduct(val name: String, val price: Long)

@Resolver
class CatalogResolver {
    @Query fun product(id: String): Product? = ...
    @Query fun products(tag: String?): List<Product> = ...
    @Mutation fun addProduct(input: NewProduct): Product = ...
    @ResolveField("Product") fun reviews(product: Product): List<Review> = ...
}

useGraphQL { }          // no schema: it is generated
```

That produces:

```graphql
type Query { product(id: ID!): Product  products(tag: String): [Product!]! }
type Mutation { addProduct(input: NewProductInput!): Product! }
type Product { id: ID!  name: String!  price: Long  reviews: [Review!]! }
input NewProductInput { name: String!  price: Long! }
```

| Kotlin | GraphQL |
|---|---|
| `String`, `Int`, `Boolean`, `Double` | `String!`, `Int!`, `Boolean!`, `Float!` |
| `Long`, `Instant`, `LocalDate`, `BigDecimal`, `UUID`, `Map` | the ready-made scalars `Long`, `DateTime`, `Date`, `BigDecimal`, `UUID`, `JSON` |
| a property or argument called `id` | `ID` |
| `T?` | nullable |
| `List<T>` | `[T!]!` |
| `enum class` | `enum` |
| data class | `type` (or `input` when used as an argument, named `...Input`) |
| `Page<T>` | `TPage` with `items`, `page`, `size`, `total`, `pages`, `hasNext`, `hasPrevious` |

Print the result to review or commit it: `println(SdlGenerator.generate(container))`.

**Not generated:** interfaces and unions (write those in an SDL schema), field descriptions, and directives. If you need any of them, write the SDL by hand. Both styles use the same resolvers.
''' + more(("Sharing models", "graphql/sharing-models"), ("Quick start", "graphql/quick-start")))

page("graphql/sharing-models", "Sharing models", "One Kotlin class for REST, validation and GraphQL.", '''
Because the schema can be generated from your classes, one class can serve every layer:

```kotlin
data class NewProduct(
    @field:NotBlank val name: String,
    @field:Min(0) val price: Long,
)

@Controller("/products") class ProductsController(private val svc: ProductService) {
    @Post fun create(@Body input: NewProduct) = svc.create(input)       // REST: validated, documented in OpenAPI
}
@Resolver class ProductsResolver(private val svc: ProductService) {
    @Mutation fun addProduct(input: NewProduct) = svc.create(input)     // GraphQL: the same class, the same validation
}
```

There is no separate mapped-types layer (`PartialType`, `PickType`): in Kotlin, write a second data class or use `copy`. For a partial update make the properties nullable.
''' + more(("Generating SDL", "graphql/generating-sdl"), ("Validation", "http/validation")))

page("graphql/federation", "Federation", "Serve this application as an Apollo Federation subgraph.", '''
Federation lets several GraphQL services (subgraphs) form one graph behind a gateway. Switch it on, mark shared types with `@key`, and tell Kest how to load an entity from its key:

```kotlin
useGraphQL {
    federation = true
    schema = """
        type Product @key(fields: "id") { id: ID!  name: String! }
        type Query { topProducts: [Product!]! }
    """
}

@Resolver
class ProductsResolver(private val products: ProductRepository) {
    @Query fun topProducts(): List<Product> = products.top()
    @ResolveReference("Product") fun reference(id: String): Product? = products.find(id)
}
```

Kest adds the federation fields to the schema: `_service { sdl }`, which the gateway reads to learn your schema, and `_entities(representations: [_Any!]!)`, which the gateway calls with `{ __typename: "Product", id: "42" }`. The `@ResolveReference("Product")` method receives the key fields by name and returns the entity (or `null`).

The federation directives (`@key`, `@extends`, `@external`, `@requires`, `@provides`, `@shareable`) are declared for you.

**Limits.** This is the subgraph side only, tested against Kest's own queries, not against a real Apollo gateway or Router. Entity batching is one call per representation.
''' + more(("Quick start", "graphql/quick-start"), ("Data loaders", "graphql/other-features")))
