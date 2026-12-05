from gen_pages_lib import *

page("graphql/quick-start", "Quick start", "GraphQL from zero: what it is, and a working API in five minutes.", '''
## What is GraphQL?

With a normal **REST** API the *server* decides what each URL returns. To show a book with its author and reviews you often make three calls (`/books/1`, `/authors/7`, `/books/1/reviews`) and receive fields you did not need. With **GraphQL** there is **one URL**, and the *client* sends a **query** that describes exactly the data it wants. The server answers with exactly that shape, in one round trip.

```mermaid
flowchart LR
  subgraph REST
    C1[Client] -->|GET /books/1| S1[Server]
    C1 -->|GET /authors/7| S1
    C1 -->|GET /books/1/reviews| S1
  end
  subgraph GraphQL
    C2[Client] -->|"POST /graphql<br/>{ book(id:1) { title author { name } reviews { text } } }"| S2[Server]
  end
```

Everything in GraphQL is described by a **schema**: the list of types and what you can ask for. There are three kinds of operation:

| Operation | Like REST's | Purpose |
|---|---|---|
| **query** | GET | read data |
| **mutation** | POST / PUT / DELETE | change data |
| **subscription** | WebSocket | receive live updates |

## Build a small API

**1. The schema.** It lists the types and the entry points (`Query`, `Mutation`):

```kotlin
val SCHEMA = """
  type Author { id: ID!  name: String! }
  type Book   { id: ID!  title: String!  author: Author }
  type Query    { books: [Book!]!   book(id: ID!): Book }
  type Mutation { addBook(title: String!, authorId: ID!): Book! }
"""
```

`String!` means "never null"; `[Book!]!` means "a list that is never null, of books that are never null"; `ID` is an identifier.

**2. The resolvers.** A *resolver* is the code that answers a field. In Kest it is a class marked `@Resolver`, declared **exactly like a controller**: no `@Injectable`, and it is listed in the module's `controllers`:

```kotlin
data class Author(val id: String, val name: String)
data class Book(val id: String, val title: String, val authorId: String)

@Resolver
class LibraryResolver(private val library: LibraryService) {
    @Query fun books(): List<Book> = library.allBooks()
    @Query fun book(id: String): Book? = library.find(id)                          // parameters bind BY NAME to the field's arguments
    @Mutation fun addBook(title: String, authorId: String): Book = library.add(title, authorId)

    @ResolveField("Book") fun author(book: Book): Author? = library.author(book.authorId)     // fills Book.author when asked for
}

@Module(controllers = [LibraryResolver::class]) class LibraryModule
```

**3. Switch it on:**

```kotlin
app.http(NettyHttpAdapter(8080)) { useGraphQL { schema = SCHEMA } }
```

**4. Ask.** Open `http://localhost:8080/graphql` in a browser for a small explorer, or send a query:

```
curl -X POST localhost:8080/graphql -H 'content-type: application/json' \\
  -d '{"query": "{ book(id: \\"1\\") { title author { name } } }"}'
```

```json
{ "data": { "book": { "title": "Dune", "author": { "name": "Frank Herbert" } } } }
```

Ask for less and you get less: `{ books { title } }` returns only titles, and `author` is **never even loaded** (the `author` resolver only runs when the query selects it). That is the point of GraphQL, and why `@ResolveField` exists.

## How a request is answered

```mermaid
sequenceDiagram
  participant C as Client
  participant G as /graphql
  participant R as Resolvers
  C->>G: { book(id:"1") { title author { name } } }
  G->>G: parse and validate against the schema, check depth and cost limits
  G->>R: book(id = "1")
  R-->>G: Book(1, Dune, authorId=7)
  G->>R: author(book)   (only because the query asked for it)
  R-->>G: Author(7, Frank Herbert)
  G-->>C: { "data": { "book": { "title": "Dune", "author": { "name": "Frank Herbert" } } } }
```

## Variables

Never paste values into the query text. Send them separately, so the query stays the same and is safe:

```json
{ "query": "query($id: ID!) { book(id: $id) { title } }", "variables": { "id": "1" }, "operationName": null }
```

You can also `GET /graphql?query=...`. A browser `GET` without a query shows the explorer (`explorer = false` turns it off in production).

## What to read next

1. [Resolvers](/docs/graphql/resolvers): arguments, security, errors.
2. [Mutations](/docs/graphql/mutations) and [Subscriptions](/docs/graphql/subscriptions).
3. [Data loaders](/docs/graphql/other-features): avoid the "N+1" trap.
4. [Generating SDL](/docs/graphql/generating-sdl): skip writing the schema by hand (code-first).
5. [Complexity](/docs/graphql/complexity): protect a public API.

<Callout type="note" title="Tested">
Queries, mutations, subscriptions over WebSocket, variables, errors, guards, data loaders and the limits are exercised by automated tests against a running server.
</Callout>
''' + more(("Resolvers", "graphql/resolvers"), ("Generating SDL", "graphql/generating-sdl")))

page("graphql/resolvers", "Resolvers", "The classes that answer your schema's fields, declared like controllers.", '''
A **resolver** is a class marked `@Resolver`. Each method answers one field of your schema. It is declared **just like an HTTP controller**: no `@Injectable`, listed under the module's `controllers`, and it can take any provider in its constructor:

```kotlin
@Resolver
class OrderResolver(private val orders: OrderService) {
    @Query fun order(id: String): Order? = orders.find(id)                  // Query.order(id: ID!)
    @Query("myOrders") fun mine(status: String?): List<Order> = ...           // the field name can differ from the method name
    @Mutation fun cancel(id: String): Order = orders.cancel(id)              // Mutation.cancel
    @ResolveField("Order") fun customer(order: Order): Customer = ...       // Order.customer
}

@Module(controllers = [OrderController::class, OrderResolver::class])        // REST and GraphQL entry points together
class OrdersModule
```

| Annotation | Answers |
|---|---|
| `@Query` | a field of `type Query` |
| `@Mutation` | a field of `type Mutation` |
| `@Subscription` | a field of `type Subscription` (returns a stream) |
| `@ResolveField("Type")` | a field of any other type, computed when asked for |
| `@BatchLoader("name")` | a batched lookup, see [Data loaders](/docs/graphql/other-features) |

## Arguments

Method parameters bind **by name** to the field's arguments, and are decoded with the application's JSON codec, so they can be numbers, enums, lists, or your own classes (input types):

```graphql
input OrderFilter { status: String  minTotal: Int }
type Query { orders(filter: OrderFilter, limit: Int): [Order!]! }
```

```kotlin
data class OrderFilter(val status: String?, val minTotal: Int?)

@Query fun orders(filter: OrderFilter?, limit: Int?): List<Order> = orders.search(filter, limit ?: 20)
```

A parameter whose type is nullable (`Int?`) is optional. A handler may also take the `DataFetchingEnvironment` (to read the selection set or the request) and, for `@ResolveField`, the parent object as the first parameter.

## Field resolvers: do work only when asked

`@ResolveField("Order") fun customer(order: Order)` runs **only when a query selects `customer`**, once per order in the result. That is great for things that cost something (a database call), and the reason to use [data loaders](/docs/graphql/other-features) when the result is a list.

```mermaid
flowchart LR
  Q["{ orders { id customer { name } } }"] --> O[orders resolver: 1 call]
  O --> L[(50 orders)]
  L --> C["customer resolver: once per order = 50 calls<br/>(use a data loader to make it 1)"]
```

## Security

`@Authenticated`, `@Roles`, `@Role`, `@Public` and your own guards behave **exactly as on controllers** (see [Authorization](/docs/security/authorization)). They run before the resolver method, for queries, mutations, fields and subscriptions, on the class or on single methods:

```kotlin
@Resolver @Authenticated                                    // every field of this resolver needs a login
class AdminResolver {
    @Query fun users(): List<User> = ...
    @Public @Query fun teaser(): String = "..."              // except this one
    @Roles("admin") @Mutation fun purge(): Boolean = ...     // and this one also needs a role
}
```

The GraphQL endpoint itself skips the global guards by default (some fields are public). Set `applyGlobalGuards = true` to protect the whole endpoint, or guard individual resolvers. Remember that **authorization belongs on the data, not the entry point**: a `{ user(id) { email } }` field must check who is asking, even if the query is "authenticated".

## Errors

An exception in a resolver does not fail the whole response. GraphQL returns what it could, plus an `errors` entry:

```json
{ "data": { "order": null }, "errors": [{ "message": "Order 9 not found", "path": ["order"], "extensions": { "code": "NOT_FOUND", "status": 404 } }] }
```

| Your code throws | Client sees `extensions.code` |
|---|---|
| `UnauthorizedException` (401) | `UNAUTHENTICATED` |
| `ForbiddenException` (403) | `FORBIDDEN` |
| `BadRequestException`, validation (400, 422) | `BAD_USER_INPUT` (with `details`) |
| `NotFoundException` | `NOT_FOUND` |
| `ConflictException` | `CONFLICT` |
| anything else | `INTERNAL_SERVER_ERROR`, with the generic message "Internal server error": the real cause is logged and sent to [error monitoring](/docs/observability/error-monitoring), never to the client |

Throw the same HTTP exceptions you use in controllers; they are translated. A field declared non-null (`String!`) that fails makes its **parent** null, and so on upward, so declare fields nullable when failure is normal.

## Testing

Post a query to the endpoint with the test server and assert the JSON, or call the resolver class directly: it is a plain class with plain methods.
''' + more(("Mutations", "graphql/mutations"), ("Data loaders", "graphql/other-features"), ("Authorization", "security/authorization")))

page("graphql/object-types", "Object types and fields", "The NestJS DTO decorators in Kest: object types, input types, argument types, field types and nullability.", '''
NestJS describes a GraphQL schema with classes: `@ObjectType()` for output types, `@InputType()` for input types, `@ArgsType()` for a set of arguments, and `@Field` for each property. Kest does the same, and it takes the NestJS names. Each one is the Kest annotation it names, so the schema comes from the same code as the rest of the GraphQL support.

| NestJS | Kest | Meaning |
|---|---|---|
| `@ObjectType()` | `@ObjectType` (or `@GqlType`) | the class is an output type |
| `@InputType()` | `@InputType` (or `@GqlInput`) | the class is an input type, named exactly as the class |
| `@ArgsType()` | `@ArgsType` (or `@GqlArgs`) | the class's fields are the arguments of the method that takes it |
| `@Field(type => Int)` | `@Field(type = "Int")` (or `@GqlField`) | the GraphQL type of the field |
| `@Field({ nullable: true })` | `@Field(nullable = true)`, or a Kotlin `?` | the field may be null |
| `@Field({ description, deprecationReason })` | `@Field(description = "...", deprecated = "...")` | documentation and deprecation |
| `@Field(type => [Post])` | a Kotlin `List<Post>`, with no annotation | a list of non-null posts |
| `@Args('id')` | `@Args("id")` (or `@GqlArg`) | a named argument |
| `@Args('id', { type: () => Int })` | `@Args("id", type = "Int")` | a named argument with its type |
| `@Parent()` | the first parameter of a `@ResolveField` method | the object the field belongs to |
| `@Context()`, `@Info()` | a parameter of type `DataFetchingEnvironment` | the request context and the field being resolved |
| `@HideField()` | `@GqlIgnore` | keep a property out of the schema |

## Object types

A class annotated `@ObjectType` is a GraphQL object type with its name. Its constructor properties are its fields, in order.

```kotlin
@ObjectType
data class Post(@Field(type = "Int") val id: Int, @Field val title: String)

@ObjectType
data class Author(
    @Field(type = "Int") val id: Int,
    @Field(nullable = true) val firstName: String,
    @Field val lastName: String,
    val posts: List<Post>,
)
```

Kest writes this schema:

```graphql
type Author {
  id: Int!
  firstName: String
  lastName: String!
  posts: [Post!]!
}

type Post {
  id: Int!
  title: String!
}
```

`posts` needs no annotation: a `List<Post>` is `[Post!]!`. Use `@Field(type = ...)` only when the type needs to be something other than the one Kest would infer.

## How the type of a field is decided

1. **The Kotlin type.** `Int` is `Int`, `String` is `String`, `List<T>` is `[T!]!`, and a `?` makes the field nullable.
2. **`@Field(type = "...")` names the GraphQL type.** The field is non-null (`!`) unless it is nullable. Write `!` yourself and the string is used as written: `@Field(type = "[Int!]!")`.
3. **`@Field(nullable = true)` makes the field nullable** in the schema, even when the Kotlin type is not.
4. **`@Args("name", type = "...")`** does the same for an argument.

```kotlin
@ObjectType data class Stats(@Field(type = "Int") val views: Long, @Field(type = "Float") val rating: Int)
```

```graphql
type Stats {
  views: Int!
  rating: Float!
}
```

## Input types

A class used as an argument is an input type. Kest names it `<Name>Input`, so it cannot clash with the output type of the same name. `@InputType` names it exactly as the class, as NestJS does.

```kotlin
@InputType
data class NewAuthor(@Field val firstName: String, @Field val lastName: String?)

@Resolver
class AuthorResolver {
    @Mutation fun createAuthor(@Args("input") input: NewAuthor): Author = ...
}
```

```graphql
input NewAuthor {
  firstName: String!
  lastName: String
}

type Mutation {
  createAuthor(input: NewAuthor!): Author!
}
```

## Argument types

`@ArgsType` puts a set of arguments in one class. A resolver parameter of that type contributes the class's fields as its own arguments, so the resolver takes one object and the caller passes its fields one by one. A field with a default value is optional in the schema. A field the caller leaves out takes its default.

```kotlin
@ArgsType
data class RecipesArgs(
    @Field(type = "Int") val skip: Int = 0,
    @Field(type = "Int") val take: Int? = null,
    @Field val search: String? = null,
)

@Resolver
class RecipeResolver {
    @Query fun recipes(@Args args: RecipesArgs): List<Post> = ...
}
```

```graphql
type Query {
  recipes(skip: Int, take: Int, search: String): [Post!]!
}
```

```graphql
query { recipes(take: 2) { title } }      # skip is 0 here: the default
```

## Resolvers

A resolver is a `@Resolver` class, as on the [resolvers](/graphql/resolvers) page. `@Query`, `@Mutation` and `@ResolveField` are the same annotations, and they take the NestJS arguments as well: `@Args("id")` names the argument and the parameter receives it.

```kotlin
@Resolver
class AuthorResolver {
    @Query fun author(@Args("id") id: Int): Author? = authors.find(id)
    @Mutation fun createAuthor(@Args("input") input: NewAuthor): Author = authors.add(input)
}
```

```graphql
query { author(id: 1) { firstName posts { title } } }
mutation { createAuthor(input: { firstName: "Lin" }) { firstName } }
```

## Where to see the schema

Kest serves an explorer page on the GraphQL path, so you can browse the schema and run queries in the browser. Set `autoSchemaFile` to write the generated schema to a file when the application starts, so you can review it or commit it. See [generating SDL](/graphql/generating-sdl).

## Testing

The schema is an ordinary string: `SdlGenerator.generate(container)` returns it, and a test can assert on it, as the examples in this page are tested.
''' + more(("Resolvers", "graphql/resolvers"), ("Mutations", "graphql/mutations"), ("Generating SDL", "graphql/generating-sdl"), ("Scalars", "graphql/scalars")))

page("graphql/mutations", "Mutations", "Change data, and return what changed.", '''
A **query** reads; a **mutation** changes data. Technically a mutation is a query that you promise has side effects: GraphQL runs several mutations in a request **one after the other**, queries may run in parallel.

```graphql
input NewOrder { sku: String!  quantity: Int! }
type Mutation {
  placeOrder(input: NewOrder!): Order!
  cancelOrder(id: ID!): Order!
}
```

```kotlin
data class NewOrder(@field:NotBlank val sku: String, @field:Min(1) val quantity: Int)

@Resolver
class OrderMutations(private val orders: OrderService) {
    @Authenticated @Mutation
    fun placeOrder(input: NewOrder): Order = orders.place(input)       // the SDL input type is decoded into NewOrder, and validated

    @Authenticated @Roles("admin") @Mutation
    fun cancelOrder(id: String): Order = orders.cancel(id)
}
```

```graphql
mutation { placeOrder(input: { sku: "A1", quantity: 2 }) { id total status } }
```

## Design rules that save pain later

- **One input object per mutation** (`input: NewOrder!`) rather than a long list of arguments: adding a field later does not break clients.
- **Return the changed object**, so the client can update its screen from the response without asking again.
- **Name by action** (`placeOrder`, `cancelOrder`), not `updateOrder` for everything.
- **Validation** works as on controllers: annotations on the input class are checked and a failure is a `BAD_USER_INPUT` error with details.
- **Group writes that must succeed together** in `@Transactional` ([Transactions](/docs/data/transactions)); announce them with the [outbox](/docs/reliability/transactional-outbox).
- Make mutations that clients may retry **idempotent**: accept a client-chosen id, or an idempotency key.

## Errors in mutations

Throw the usual exceptions; they become GraphQL errors with a `code` ([Resolvers](/docs/graphql/resolvers#errors)). For *expected* outcomes (an out-of-stock item) consider returning a **union** instead, so the client handles it like data:

```graphql
union PlaceOrderResult = Order | OutOfStock
type OutOfStock { sku: String!  available: Int! }
```

See [Interfaces](/docs/graphql/interfaces) and [Unions and Enums](/docs/graphql/unions-and-enums).
''' + more(("Resolvers", "graphql/resolvers"), ("Transactions", "data/transactions"), ("Validation", "http/validation")))

page("graphql/subscriptions", "Subscriptions", "Push live updates to clients over a WebSocket.", '''
A **subscription** is a query that stays open: the server sends a result **every time something happens**. Use it for live dashboards, chat, order tracking, notifications.

```mermaid
sequenceDiagram
  participant C as Client
  participant S as Server
  C->>S: subscribe { orderCreated { id item } }   (over WebSocket)
  Note over S: stays open
  S-->>C: next { id: "o1", item: "boots" }
  S-->>C: next { id: "o2", item: "hat" }
  C->>S: complete   (or close the socket)
```

## Declare and publish

```kotlin
val SCHEMA = """
  type Order { id: ID!  item: String }
  type Query { ping: String }
  type Subscription { orderCreated: Order   counter(upTo: Int!): Int! }
"""

@Resolver
class LiveResolvers(private val topics: Topics) {
    @Subscription fun orderCreated(): Publisher<OrderEvent> = topics.publisher("orders")      // a live stream of events
    @Subscription fun counter(upTo: Int): Publisher<Int> = ...                                 // any reactive-streams Publisher, here a finite one
}

// anywhere in your application, when an order is created:
topics.publish("orders", OrderEvent("o1", "boots"))
```

A subscription method returns a **`Publisher`** (the standard reactive-streams type). `Topics` is a ready-made in-process publisher per topic name: `topics.publisher("orders")` for subscribers, `topics.publish("orders", event)` for producers. Each event is shaped by the **selection set** of that subscriber, so one client can ask for `{ id }` and another for `{ id item }`.

## Connecting from a client

Clients open a **WebSocket** to the same path as the endpoint (`ws://host:8080/graphql`) and speak the `graphql-transport-ws` protocol (the standard one used by `graphql-ws` in JavaScript):

```javascript
import { createClient } from "graphql-ws";
const client = createClient({ url: "ws://localhost:8080/graphql" });
client.subscribe({ query: "subscription { orderCreated { id item } }" },
  { next: (e) => console.log(e.data.orderCreated), error: console.error, complete: () => {} });
```

The protocol: `connection_init`, then `subscribe` with `{query, variables, operationName}`, then one `next` per event and finally `complete`. `complete` from the client cancels one subscription, closing the socket cancels all, `ping` is answered with `pong`, and a bad query is one `error` message. Subscriptions need the Netty engine (`subscriptions = true` is the default).

## Security

Guards on the resolver (`@Authenticated`, `@Roles`) run when the subscription starts, using the connection's handshake (headers, cookies, query string). The `connection_init` payload is acknowledged but **not read**, so send credentials the way you would for any WebSocket: a cookie or header at connection time, or `?token=...` in the URL.

## Several instances

`Topics` lives **inside one process**: a publish reaches only subscribers connected to the *same* instance. With a load balancer and several instances, publish to a broker ([Redis, NATS, Kafka](/docs/microservices/redis)) and let each instance's consumer call `topics.publish(...)` locally, so every instance relays the event to its own clients.

```mermaid
flowchart LR
  P[Instance A: order created] -->|publish| B[(Redis / NATS / Kafka)]
  B --> A2[Instance A consumer] --> T1[Topics.publish] --> C1[clients on A]
  B --> B2[Instance B consumer] --> T2[Topics.publish] --> C2[clients on B]
```

The older `graphql-ws` sub-protocol (the pre-2020 one) is not implemented.
''' + more(("WebSocket gateways", "websockets/gateways"), ("Resolvers", "graphql/resolvers")))

page("graphql/other-features", "Data loaders", "Stop the N+1 problem: one batch call instead of fifty.", '''
## The N+1 problem

Ask for 50 books and their authors:

```graphql
{ books { title author { name } } }
```

The `books` resolver makes **1** database call. Then GraphQL calls the `author` resolver **once per book**: **50** more calls. That is "N+1", and it makes GraphQL APIs slow and databases busy.

```mermaid
flowchart LR
  subgraph Without[Without a loader: 51 queries]
    B1[books] --> A1[author 1] & A2[author 2] & A3[author 3] & A4[... 47 more]
  end
  subgraph With[With a loader: 2 queries]
    B2[books] --> L[loader collects 50 author ids] --> One["ONE call: findByIdIn(ids)"]
  end
```

## The fix: a batch loader

A **batch loader** collects the keys asked for *during one request*, then answers them **all at once**:

```kotlin
@Resolver
class BookResolvers(private val repo: AuthorRepository) {

    // 1. The loader: receives ALL the ids at once, returns one value per id, IN THE SAME ORDER
    @BatchLoader("authors")
    fun authors(ids: List<String>): List<Author?> {
        val found = repo.findByIdIn(ids)                                   // one query for every author
        return ids.map { id -> found.firstOrNull { it.id == id } }
    }

    // 2. The resolver asks for it with a parameter NAMED after the loader
    @ResolveField("Book")
    fun author(book: Book, authors: DataLoader<String, Author?>) = authors.load(book.authorId)
}
```

`authors.load(key)` does not call the database: it records the key and returns a promise. When the resolvers for all 50 books have asked, the loader runs **once** with the 50 keys (duplicates folded, so 3 distinct authors means 3 keys), and each promise is completed.

Rules:

- The loader must return **one value per key, in the same order** (use `null` for a missing one), or a `Map<key, value>`.
- **Each request has its own loaders**, so values are never cached across users. (This is also why a loader is safe for data that depends on who is asking.)
- A loader runs on a virtual thread, so it can do blocking work.
- Use a loader whenever a field resolver does a lookup **by an id that varies per parent**. A field that is the same for everyone (a constant) does not need one.

<Callout type="note" title="Tested">
Six posts with three distinct authors made one call to the loader with three keys, and a second request batched again independently.
</Callout>
''' + more(("Resolvers", "graphql/resolvers"), ("Relations", "data/relations")))

page("graphql/scalars", "Scalars", "Dates, big numbers, ids, JSON and your own value types.", '''
A **scalar** is a leaf value: it has no fields inside. GraphQL has five built in: `Int`, `Float`, `String`, `Boolean`, `ID`. Real applications need more: dates, 64-bit numbers, money. Declare them in the schema and Kest wires them.

```graphql
scalar DateTime
scalar Date
scalar Long
scalar BigDecimal
scalar UUID
scalar JSON

type Order { id: UUID!  placedAt: DateTime!  deliverOn: Date  total: BigDecimal!  items: Long!  meta: JSON }
```

| Scalar | Kotlin type | Travels as |
|---|---|---|
| `DateTime` | `Instant`, `OffsetDateTime` | `"2026-11-12T10:15:30Z"` |
| `Date` | `LocalDate` | `"2026-11-12"` |
| `Long` | `Long` | a number (GraphQL's `Int` is only 32 bits) |
| `BigDecimal` | `BigDecimal` | exact decimal (never a float, for money) |
| `UUID` | `UUID` | `"123e4567-e89b-12d3-a456-426614174000"` |
| `JSON` | `Map`, `List`, anything | any JSON value |

Use them as you would any type; for arguments too: `day(on: Date!)` calls `fun day(on: LocalDate)`.

## Your own scalar

Say you want a `Money` scalar that sends `1999` as `"$19.99"`:

```kotlin
val Money = GraphQLScalarType.newScalar().name("Money").coercing(object : Coercing<Long, String> {
    override fun serialize(r: Any): String = "$" + (r as Long) / 100 + "." + "%02d".format(r % 100)      // value -> response
    override fun parseValue(i: Any): Long = parse(i.toString())                                          // variable -> value
    override fun parseLiteral(i: Any): Long = parse((i as StringValue).value)                            // text in the query -> value
}).build()

useGraphQL { schema = SCHEMA; scalar(Money) }
```

A scalar declared in the schema **without** an implementation stops start-up with a message naming it, so you find the mistake at once, not at the first query.

## Choosing

- **Money:** never `Float`. Use `Long` (cents) or `BigDecimal`.
- **Ids:** `ID` for opaque ids (it is always sent as a string), `UUID` when it must be a valid UUID.
- **Timestamps:** `DateTime` in UTC; `Date` for a calendar day without a time.
- **`JSON`** is an escape hatch: the client cannot know the shape, and the schema cannot validate it. Use it for genuinely free-form data only.
''' + more(("Resolvers", "graphql/resolvers"), ("Interfaces", "graphql/interfaces")))

page("graphql/interfaces", "Interfaces", "Several types that share fields.", '''
An **interface** is a list of fields that several types promise to have. Ask for the shared fields on the interface, and for the specific ones with a **fragment** (`... on Dog`).

```graphql
interface Animal { name: String! }
type Dog implements Animal { name: String!  barks: Boolean! }
type Cat implements Animal { name: String!  lives: Int! }

type Query { animals: [Animal!]! }
```

```kotlin
interface Animal { val name: String }
data class Dog(override val name: String, val barks: Boolean) : Animal
data class Cat(override val name: String, val lives: Int) : Animal

@Resolver class ZooResolver {
    @Query fun animals(): List<Animal> = listOf(Dog("Rex", true), Cat("Tom", 9))
}
```

```graphql
{ animals { __typename name ... on Dog { barks } ... on Cat { lives } } }
```

```json
{ "data": { "animals": [ { "__typename": "Dog", "name": "Rex", "barks": true }, { "__typename": "Cat", "name": "Tom", "lives": 9 } ] } }
```

## How Kest knows which type an object is

When a field returns an interface (or a [union](/docs/graphql/unions-and-enums)), GraphQL must know the **concrete type** of each object. Kest decides from:

1. the object's **class name**: a `Dog` object is the GraphQL type `Dog` (or the name given by `@GqlType(name = "...")` when generating the schema); or
2. a **`__typename` entry**, when you return a map: `mapOf("__typename" to "Dog", "name" to "Rex")`.

Anything else fails the query with a clear message saying to name the class after the type.

## Code-first

You can generate these from annotations instead of writing the SDL: `@GqlInterface` on the Kotlin interface, see [Generating SDL](/docs/graphql/generating-sdl#interfaces-and-unions).

## When to use one

Use an interface when types **share behaviour a client cares about** (every `Node` has an `id`, every `Animal` a `name`, every `Event` a `timestamp`). If the types share nothing, use a union.
''' + more(("Unions and Enums", "graphql/unions-and-enums"), ("Generating SDL", "graphql/generating-sdl")))

page("graphql/unions-and-enums", "Unions and Enums", "One of several different types, and a fixed set of values.", '''
## Unions

A **union** says "this field returns one of these types", and the types need **nothing in common**. Perfect for search results and for "result or error":

```graphql
type Book   { title: String!  isbn: String! }
type Author { name: String!   born: Int }
union SearchResult = Book | Author

type Query { search(q: String!): [SearchResult!]! }
```

```kotlin
@Query fun search(q: String): List<Any> = books.matching(q) + authors.matching(q)       // Book and Author objects
```

```graphql
{ search(q: "herbert") { __typename ... on Book { title } ... on Author { name born } } }
```

Because members share no fields you must always use fragments (`... on Book`) to read anything, and `__typename` tells the client which one it got. The concrete type is found like for [interfaces](/docs/graphql/interfaces#how-kest-knows-which-type-an-object-is).

**Results that can fail** are a good use:

```graphql
union PlaceOrderResult = Order | OutOfStock | PaymentDeclined
```

The client switches on `__typename`: expected outcomes are data, not errors.

## Enums

An **enum** is a fixed set of allowed values:

```graphql
enum OrderStatus { PENDING PAID SHIPPED CANCELLED }
type Order { id: ID!  status: OrderStatus! }
type Query { orders(status: OrderStatus): [Order!]! }
```

```kotlin
enum class OrderStatus { PENDING, PAID, SHIPPED, CANCELLED }
@Query fun orders(status: OrderStatus?): List<Order> = ...           // a Kotlin or Java enum travels by NAME
```

An unknown value (`orders(status: SLEEPING)`) is rejected by GraphQL **before your code runs**, with an error listing the valid values, so you never validate it yourself. Add a value in the schema and the enum **together**: the names must match exactly.

## Code-first

`@GqlUnion` and an `enum class` generate these for you: [Generating SDL](/docs/graphql/generating-sdl#interfaces-and-unions).
''' + more(("Interfaces", "graphql/interfaces"), ("Generating SDL", "graphql/generating-sdl")))

page("graphql/complexity", "Complexity", "Refuse queries designed to exhaust your server.", '''
GraphQL lets the client choose the query, which is powerful and dangerous. On a public API, someone can send a query that is **very deep** or **very wide** and costs your server dearly:

```graphql
{ author(id: 1) { books { author { books { author { books { author { name } } } } } } } }     # loops back on itself
```

Kest stops such queries **before they run**:

```kotlin
useGraphQL {
    schema = SCHEMA
    maxDepth = 12            // the longest chain of nested fields (the default)
    maxComplexity = 1000     // the total number of fields selected, each counts 1 (the default)
}                            // 0 switches a limit off
```

A query over either limit is answered with a GraphQL error naming the limit and does not execute:

```json
{ "errors": [{ "message": "maximum query depth exceeded 15 > 12" }] }
```

| Setting | Protects against | Typical value |
|---|---|---|
| `maxDepth` | circular and deeply nested queries | 8 to 12 |
| `maxComplexity` | wide queries that select thousands of fields | 500 to 2000 |

## Defence in depth

Limits are one layer. A public GraphQL API should also have:

- **Authentication** on resolvers (`@Authenticated`), see [Resolvers](/docs/graphql/resolvers#security);
- **Rate limiting** per client ([Rate limiting](/docs/security/rate-limiting)), because a cheap query repeated 10,000 times is also an attack;
- **Pagination** on every list field, with a maximum size ([Pagination](/docs/data/pagination)): never `books: [Book!]!` that returns a whole table;
- **Data loaders** so a legitimate query does not turn into hundreds of database calls ([Data loaders](/docs/graphql/other-features));
- **No explorer in production** (`explorer = false`) if the API is private.

Set the limits from what your real clients need: look at your biggest legitimate query and add some room.
''' + more(("Resolvers", "graphql/resolvers"), ("Rate limiting", "security/rate-limiting"), ("Pagination", "data/pagination")))

page("graphql/generating-sdl", "Generating SDL", "Code-first: write Kotlin classes and let Kest write the schema.", '''
There are two ways to define a GraphQL API:

| Style | You write | Good for |
|---|---|---|
| **Schema-first** | the SDL by hand, then resolvers | designing the API as a contract first, a team that thinks in schema |
| **Code-first** | Kotlin classes and resolvers; the schema is **generated** | one source of truth, no schema/code drift, REST and GraphQL sharing classes |

Both use the same resolvers. To go code-first, **leave out the schema**:

```kotlin
data class Product(val id: String, val name: String, val price: Long?)
data class NewProduct(val name: String, val price: Long)

@Resolver
class CatalogResolver(private val catalog: Catalog) {
    @Query fun product(id: String): Product? = catalog.find(id)
    @Query fun products(tag: String?): List<Product> = catalog.byTag(tag)
    @Mutation fun addProduct(input: NewProduct): Product = catalog.add(input)
    @ResolveField("Product") fun reviews(product: Product): List<Review> = catalog.reviews(product.id)
}

useGraphQL { }          // no schema given: it is generated from the resolvers and the classes they use
```

Kest produces:

```graphql
scalar Long

type Query { product(id: ID!): Product  products(tag: String): [Product!]! }
type Mutation { addProduct(input: NewProductInput!): Product! }
type Product { id: ID!  name: String!  price: Long  reviews: [Review!]! }
input NewProductInput { name: String!  price: Long! }
```

Print it any time to review or commit it: `println(SdlGenerator.generate(container))`.

## How Kotlin maps to GraphQL

| Kotlin | GraphQL |
|---|---|
| `String`, `Int`, `Boolean`, `Double` | `String!`, `Int!`, `Boolean!`, `Float!` |
| `T?` | nullable (no `!`) |
| a property or argument named `id` | `ID` |
| `Long`, `Instant`, `LocalDate`, `BigDecimal`, `UUID`, `Map` | the ready-made scalars `Long`, `DateTime`, `Date`, `BigDecimal`, `UUID`, `JSON` |
| `List<T>` | `[T!]!` |
| `enum class` | `enum` |
| data class used as a result | `type` |
| the same data class used as an **argument** | `input`, named `...Input` |
| `Page<T>` | `TPage` with `items`, `page`, `size`, `total`, `pages`, `hasNext`, `hasPrevious` |
| a `Publisher<T>` returned by `@Subscription` | the field's type is `T` |

## Describing and shaping the schema

Annotations (all optional) refine what is generated:

```kotlin
@GqlType(description = "A product in the catalogue")
data class Product(
    val id: String,
    val name: String,
    @GqlField(description = "Price in cents", deprecated = "use priceMinor") val price: Long?,
    @GqlIgnore val internalCost: Long,                       // never appears in the schema
)
```

| Annotation | On | Effect |
|---|---|---|
| `@GqlType(name, description)` | a class | rename the type, add a description |
| `@GqlField(name, description, deprecated)` | a property | rename it in the schema; describe it; mark it `@deprecated(reason: ...)` |
| `@GqlArg(name)` | a resolver parameter | rename the argument in the schema |
| `@GqlIgnore` | a property | leave it out |
| `@GqlInterface(implementations, description)` | an interface | a GraphQL `interface` |
| `@GqlUnion(members, description)` | a class or interface | a GraphQL `union` |

Descriptions show up in the explorer and in tools, and `deprecated` warns clients before you remove a field.

## Custom names

Any name the schema shows can differ from the Kotlin name, so the API can follow its own conventions (snake_case fields, a short query name) and your code keeps its own:

```kotlin
data class Customer(@GqlField(name = "full_name") val name: String, @GqlField(name = "ext_id") val externalId: String)
data class NewCustomer(@GqlField(name = "full_name") val name: String, @GqlField(name = "ext_id") val externalId: String)

@Resolver class CustomerResolver {
    @Query("customerById") fun byId(@GqlArg("customer_id") id: String): Customer?       // customerById(customer_id: String!): Customer
    @Query("customers") fun list(@GqlArg("page_size") size: Int?): List<Customer>        // customers(page_size: Int): [Customer!]!
    @Mutation("createCustomer") fun create(@GqlArg("customer") input: NewCustomer): Customer
    @ResolveField(type = "Customer", field = "greeting") fun greeting(c: Customer): String
}
```

| You name | With | The schema shows |
|---|---|---|
| a query, mutation or subscription | `@Query("name")`, `@Mutation("name")`, `@Subscription("name")` | the given name (default: the method name) |
| a field added to a type | `@ResolveField(type, field = "name")` | the given name |
| a field of a class | `@GqlField(name = "...")` on the property | the given name, for output and input fields alike |
| an argument | `@GqlArg("name")` on the parameter | the given name; the Kotlin parameter still receives the value |
| a type | `@GqlType(name = "...")` on the class | the given name |

A renamed input field is read into the Kotlin property of the same class, nested inputs included, so `createCustomer(customer: { full_name: "Bob" })` arrives as `NewCustomer(name = "Bob", ...)`. The Kotlin names are not part of the API: `customerById(id: ...)` and `byId(...)` are unknown to clients.

## Choosing the resolvers, and saving the schema

By default the generated schema covers every resolver in the application. Like NestJS's `GraphQLSchemaFactory.create([...])`, you can build it from only some of them, and have it written to a file (NestJS's `autoSchemaFile`) so you can review or commit it:

```kotlin
val sdl = SdlGenerator.generate(container, listOf(CatalogResolver::class))   // only these resolvers, and the types they use

useGraphQL {
    resolvers = listOf(CatalogResolver::class)     // the generated schema uses only these
    autoSchemaFile = "build/schema.graphql"        // written at start-up, when Kest generates the schema
}
```

Queries from other resolvers are not in a schema built this way, so calling them is an error.

## Interfaces and unions

```kotlin
@GqlInterface(implementations = [Dog::class, Cat::class], description = "Something with a name")
interface Pet { val name: String }

data class Dog(override val name: String, val barks: Boolean) : Pet
data class Cat(override val name: String, val lives: Int) : Pet

@GqlUnion sealed interface SearchResult                      // sealed: the subclasses ARE the members
data class Book(val title: String) : SearchResult
@GqlType(name = "Writer") data class Author(val name: String) : SearchResult

@Resolver class ZooResolver {
    @Query fun pets(): List<Pet> = listOf(Dog("Rex", true), Cat("Tom", 9))
    @Query fun search(q: String): List<SearchResult> = ...
}
```

Generates:

```graphql
"Something with a name"
interface Pet { name: String! }
type Dog implements Pet { name: String!  barks: Boolean! }
type Cat implements Pet { name: String!  lives: Int! }
union SearchResult = Book | Writer
```

An interface needs its implementations listed (or to be `sealed`) so they are in the schema even when no query returns them directly. At run time Kest finds an object's type from its class (or its `@GqlType` name).

## Limits and when to go schema-first

- Directives, and descriptions on arguments, are not generated: write the SDL when you need them.
- A class that is both returned and taken as an argument becomes a `type` **and** an `input`, which is correct but doubles it: use a separate input class when they differ.

Both styles can be mixed during a migration: a schema given in `schema = ...` is used as is, and the generator is used only when it is blank.
''' + more(("Sharing models", "graphql/sharing-models"), ("Quick start", "graphql/quick-start"), ("Interfaces", "graphql/interfaces")))

page("graphql/directives", "Directives", "Put a rule or behaviour on a field, right in the schema.", '''
A **directive** is an annotation in the schema that changes how a field behaves, written with `@`. You have already seen one: `@deprecated`. You can make your own: *this field is upper-cased*, *this field needs the admin role*, *this field is cached*.

```graphql
directive @upper on FIELD_DEFINITION
directive @auth(role: String!) on FIELD_DEFINITION

type Query {
  greeting: String @upper
  secrets: [String!]! @auth(role: "admin")
}
```

You **declare** the directive in the schema (its name, arguments and where it may be used), **use** it on fields, and **implement** it once in Kotlin:

```kotlin
useGraphQL {
    schema = SDL
    directive("upper") { _, _, next -> (next() as String).uppercase() }

    directive("auth") { args, env, next ->
        val http = env.graphQlContext.get<HttpContext>("kest.http")            // the HTTP request this query came in on
        val user = http?.principal ?: throw UnauthorizedException("Sign in first")
        if (args["role"] !in user.roles) throw ForbiddenException("Needs the ${args["role"]} role")
        next()                                              // run the field's own resolver
    }
}
```

The handler receives:

| | |
|---|---|
| `args` | the arguments written where the directive is used (`@auth(role: "admin")` gives `{role: "admin"}`) |
| `env` | the `DataFetchingEnvironment`: the field, its arguments, the parent object, the request context |
| `next` | a function that **runs the field's own resolver**. Not calling it skips the resolver; changing its result changes the response |

```mermaid
flowchart LR
  Q[query: secrets] --> D["@auth directive:<br/>check the role"] -->|allowed: next| R[secrets resolver] --> D2[return value] --> C[client]
  D -->|denied| E[error FORBIDDEN]
```

## Directive or guard?

| Use a **directive** when | Use a **guard** (`@Authenticated`, `@Roles`) when |
|---|---|
| the rule belongs to the **schema**: every client reading introspection sees `@auth(role: "admin")` | the rule belongs to the **resolver method** |
| the same rule applies to fields of several types, chosen in the SDL | you want the same annotations as on REST controllers |
| it changes the **value** (formatting, masking, caching) | it only allows or refuses |

`@deprecated(reason: "...")` is built into GraphQL and needs no code.
''' + more(("Field middleware", "graphql/field-middleware"), ("Resolvers", "graphql/resolvers")))

page("graphql/federation", "Federation", "Make this service one part of a larger, combined GraphQL API.", '''
When a company has many teams, one big GraphQL server becomes a bottleneck. **Federation** (Apollo Federation) splits the graph: each team runs a **subgraph** that owns its part, and a **gateway** (Apollo Router) combines them into one API for clients.

```mermaid
flowchart LR
  C[Client: one query] --> GW[Gateway / Router]
  GW --> P[products subgraph<br/>owns Product]
  GW --> R[reviews subgraph<br/>adds Product.reviews]
  GW --> U[users subgraph<br/>owns User]
```

A client asks `{ product(id: 1) { name reviews { text } } }`. The gateway asks *products* for the name and *reviews* for the reviews, then merges. For that, the *reviews* subgraph must be able to say **"give me product 42"** to the *products* subgraph: this is an **entity**.

## Make this application a subgraph

```kotlin
useGraphQL {
    federation = true
    schema = """
        type Product @key(fields: "id") { id: ID!  name: String!  price: Long }
        type Query { topProducts: [Product!]! }
    """
}

@Resolver
class ProductsResolver(private val products: ProductRepository) {
    @Query fun topProducts(): List<Product> = products.top()

    @ResolveReference("Product")                                  // how to load a Product from its key
    fun reference(id: String): Product? = products.find(id)
}
```

- **`@key(fields: "id")`** says *"Product is an entity, identified by `id`"*.
- **`@ResolveReference("Product")`** is called when the gateway sends a **representation** `{ "__typename": "Product", "id": "42" }`; its parameters bind **by name** to the key fields. Return the entity, or `null`.

Kest adds the federation fields for you: **`_service { sdl }`** (the gateway reads your schema from it) and **`_entities(representations: [_Any!]!)`**, and declares the federation directives (`@key`, `@extends`, `@external`, `@requires`, `@provides`, `@shareable`).

## The other side: extending an entity

The reviews subgraph does not own `Product`, it adds a field to it:

```kotlin
useGraphQL {
    federation = true
    schema = """
        type Product @key(fields: "id") @extends { id: ID! @external  reviews: [Review!]! }
        type Review { id: ID!  text: String! }
        type Query { _unused: Boolean }
    """
}

@Resolver
class ReviewsResolver(private val reviews: ReviewRepository) {
    @ResolveReference("Product") fun product(id: String): Map<String, Any?> = mapOf("id" to id)        // a stub: only the key is known here
    @ResolveField("Product") fun reviews(product: Map<String, Any?>): List<Review> = reviews.forProduct(product["id"] as String)
}
```

## Limits (honest)

- This is the **subgraph side only**: it was tested with Kest's own `_service` and `_entities` queries, **not against a real Apollo gateway or Router**. Try it with `rover dev` or the Router before depending on it.
- Entities are loaded **one at a time** (no batching of representations yet).
- Composition features beyond `@key` (`@requires`, `@provides` logic) are declared but need your own resolvers.
- Use federation when you really have several teams or services. For one application, plain GraphQL is simpler.
''' + more(("Quick start", "graphql/quick-start"), ("Generating SDL", "graphql/generating-sdl")))
