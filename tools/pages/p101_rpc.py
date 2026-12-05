from gen_pages_lib import *

# RPC: tRPC-style procedures for Kotlin. Every Kotlin example on these pages is in examples/platform-tests/src/test/kotlin/plat/rpc/docs/RpcDocsTest.kt,
# which compiles and runs them. The TypeScript shown is what that test writes. The wire format is the one the tRPC client was checked against.

page("rpc/overview", "RPC", "tRPC-style procedures for Kotlin: a function is the contract, served as JSON in the tRPC wire format, with TypeScript types and a typed client for the web app.", r'''
**RPC** is the style tRPC made popular. You write a function, its input and output types are the contract, and the client calls it by name and gets those types back, with no schema file. tRPC does this for TypeScript on both ends. Kest does it with a Kotlin backend, and gives a TypeScript client the same types.

```kotlin
@Router("todos")
class TodoRouter(private val store: TodoStore) {
    @Query fun byId(input: TodoId): Todo? = store.find(input.id)                    // query: GET
    @Mutation fun add(input: NewTodo): Todo = store.add(input)        // mutation: POST
}

@Module(imports = [JacksonJsonModule::class], providers = [TodoRouter::class, TodoStore::class])
class TodoModule

val app = Kest.create<TodoModule>()
val api = app.http(NettyHttpAdapter(8080)) { useRpc { typescriptFile = "web/src/api.ts" } }
```

Those two procedures are served at `/trpc/todos.byId` and `/trpc/todos.add`, in the tRPC HTTP wire format. The TypeScript file at `web/src/api.ts` is written when the application starts, so the web app's calls are typed by the Kotlin classes.

## When to use which

| | REST | GraphQL | gRPC | RPC |
|---|---|---|---|---|
| Good for | resources many kinds of client read | clients that choose their fields | typed contracts between services | a TypeScript app and a Kotlin backend changed together |
| Contract | routes and bodies | SDL | `.proto` file | Kotlin signatures, read by `RpcTypes` |
| Schema file to keep | no | yes | yes | no |
| Streams | SSE, WebSocket | subscriptions | yes | no |
| Other languages | any HTTP client | any GraphQL client | any gRPC client | any HTTP client; typed client for TypeScript |

RPC is deliberately small: request and response, no streams, one input per procedure. For streams or many languages, use [gRPC](/docs/grpc/overview).

## What is in this section

- [Routers and procedures](/docs/rpc/procedures): `@Router`, `@Query`, `@Mutation`, naming, inputs and outputs, and the options.
- [Wire format](/docs/rpc/wire-format): the exact requests and replies, batching, and the error envelope.
- [Guards and errors](/docs/rpc/guards-and-errors): protecting procedures, and every error code.
- [Clients](/docs/rpc/clients): the tRPC client, the generated TypeScript client, and `RpcClient` for Kotlin.
- [TypeScript types](/docs/rpc/typescript): the mapping from Kotlin to TypeScript, and what is written.
- [Walkthrough](/docs/rpc/examples): a complete Todo API, with curl and each client.
''')

page("rpc/procedures", "Routers and procedures", "@Router groups @Query and @Mutation functions; how each procedure is named, what its input and output are, how queries and mutations differ, and the options of useRpc.", r'''
A **`@Router`** class groups procedures, the way a controller groups routes. Each **`@Query`** or **`@Mutation`** function is one procedure, served under its router's name.

```kotlin
@Router("todos")
class TodoRouter(private val store: TodoStore) {
    @Query fun list(): List<Todo> = store.all()                              // query, no input
    @Query fun byId(input: TodoId): Todo? = store.find(input.id)              // query, one input
    @Mutation fun add(input: NewTodo): Todo = store.add(input)  // mutation
    @Mutation fun complete(input: TodoId): Todo = store.complete(input.id)
}
```

The router is a provider, so list it in a module's `providers`, and its constructor dependencies are injected.

## Naming

A procedure's full name is its router's name, a dot, and its own name.

| Part | Set it with | Default |
|---|---|---|
| router | `@Router("todos")` | the class name with `Router`, `Controller` or `Service` removed, first letter lower-cased |
| procedure | `@Query("...")` or `@Mutation("...")` | the function name |

| Class | Procedure | Full name |
|---|---|---|
| `@Router("todos") TodoRouter` | `list` | `todos.list` |
| `UserRouter` (no name given) | `byId` | `user.byId` |
| `TodoController` (no name given) | `count` | `todo.count` |
| `@Injectable ReportController`, a procedure only | `total` | `report.total` |

**Versions.** `@Router("user", "v1")` puts the version in front of the name, so its procedures are `v1.user.byId` and `v1.user.list`. Two versions of one router can be served side by side, and a client chooses one by its path, as it chooses any procedure.

A router does not need `@Router`. Any `@Injectable` class with `@Query` or `@Mutation` functions is served, named from its class. Two procedures with the same full name are refused when `useRpc` is configured, with a message naming them, and so is a procedure with more than one parameter.

<Callout type="note" title="Names are used in URLs">
The full name is the path of the request: `/trpc/todos.byId`. Use letters, digits and underscores in names so the URL is plain, and avoid two procedures that differ only in case.
</Callout>

## Inputs and outputs

A procedure takes **at most one input**, its first parameter, and returns any type.

| Declaration | Input in TypeScript | Output in TypeScript |
|---|---|---|
| `fun list(): List<Todo>` | `void` (no input) | `Todo[]` |
| `fun byId(input: TodoId): Todo?` | `TodoId` | `Todo \| null` |
| `fun total(): Int` | `void` | `number` |
| `fun reset(): Unit` | `void` | `void` |

The input and output are the Kotlin types themselves. They are decoded and encoded by the application's codec, so a class, a list, a nullable value or an enum all work as they do everywhere else in the framework.

A procedure that returns `null`, or `Unit`, replies with `data: null`.

## Queries and mutations

| | Query | Mutation |
|---|---|---|
| declared as | `@Query` (or `@Mutation`) | the annotation |
| HTTP method | `GET` | `POST` |
| input | the `input` query parameter, as JSON | the request body, as JSON |
| for reading | yes | for changing state |

A query sent as `POST`, or a mutation sent as `GET`, is refused with `405`. The split matters for HTTP: a query is a read that is safe to cache and to retry, and a mutation changes state, so it is not.

## The options of useRpc

```kotlin
val api = app.http(NettyHttpAdapter(8080)) {
    useRpc {
        path = "/api/rpc"                                  // default "/trpc"
        routers = listOf(TodoRouter::class)                // default: every @Query and @Mutation in the application
        applyGlobalGuards = false                          // default false: guard the procedures, or set this
        pipeline = { useFilters(TagLimit::class) }         // guards, interceptors, filters and pipes of the procedures
        typescriptFile = "web/src/api.ts"                  // written when the app starts; default: nothing
    }
}
```

| Option | Default | Meaning |
|---|---|---|
| `path` | `/trpc` | the path prefix of every procedure |
| `routers` | empty, meaning all | serve only the procedures of these classes |
| `applyGlobalGuards` | `false` | run the application's global guards on the procedures, as GraphQL and gRPC-Web can |
| `pipeline` | none | guards, interceptors, filters and pipes of the procedures |
| `typescriptFile` | empty | write the TypeScript types to this file at startup |

`routers` limits what is served, and `typescriptFile` writes only that subset when it is given the same list. A procedure outside `routers` answers `404`.

## Where the procedures are served

Both `GET` and `POST` are mounted on `<path>/{procedures}`, so the procedures are the path segments. Batching uses the same path with several names separated by commas (see [Wire format](/docs/rpc/wire-format)).
''')

page("rpc/wire-format", "Wire format", "The exact HTTP requests and replies of RPC procedures: queries, mutations, batching, the result and error envelopes, and the codes, with curl examples and the output each one gives.", r'''
RPC speaks the tRPC HTTP wire format. A client built for tRPC reads these replies, and you can call the procedures with any HTTP client. The examples here run in the Kest test suite.

## Requests

| Call | Request |
|---|---|
| query | `GET /trpc/todos.byId?input=<url-encoded JSON>` |
| query with no input | `GET /trpc/todos.list` |
| mutation | `POST /trpc/todos.add` with the input as the JSON body |
| batch | `GET /trpc/todos.byId,report.total?batch=1&input=<url-encoded JSON>` |

For a batch, `input` is an object keyed by the position of each procedure: `"0"`, `"1"`, and so on. A procedure with no input takes `null` there.

Several procedures without `batch=1` are a `400`.

## curl examples

Query by id, sending the input as a URL-encoded parameter. `-G` with `--data-urlencode` does the encoding:

```bash
curl -s -G 'http://localhost:8080/trpc/todos.byId' --data-urlencode 'input={"id":"t1"}'
# {"result":{"data":{"id":"t1","title":"Write docs","done":false,"priority":"HIGH","labels":["docs"],"createdAt":"2026-01-01T00:00:00Z"}}}
```

Mutation, with the input as the body:

```bash
curl -s -X POST http://localhost:8080/trpc/todos.add \
  -H 'content-type: application/json' \
  -d '{"title":"Write docs","priority":"HIGH","labels":["docs"]}'
# {"result":{"data":{"id":"t1","title":"Write docs","done":false,"priority":"HIGH","labels":["docs"],"createdAt":"2026-01-01T00:00:00Z"}}}
```

A query with no input, and a batch of two:

```bash
curl -s http://localhost:8080/trpc/todos.list
# {"result":{"data":[{"id":"t1", ...}]}}

curl -s -G 'http://localhost:8080/trpc/todos.byId,report.total' --data-urlencode 'batch=1' \
  --data-urlencode 'input={"0":{"id":"t1"},"1":null}'
# [{"result":{"data":{"id":"t1", ...}}},{"result":{"data":42}}]
```

## Replies

A successful call is `{"result":{"data": ...}}`. A batch is an array with one such object per procedure, in the order they were asked for. The HTTP status of a batch is `200`, unless one of its procedures failed, in which case it is that procedure's status.

A procedure that returns nothing replies with `data` set to `null`:

```json
{"result":{"data":null}}
```

## Errors

A failed call is an error envelope, with the HTTP status of the failure:

```bash
curl -s -G 'http://localhost:8080/trpc/todos.missing' --data-urlencode 'input={"id":"t9"}' -w '\n%{http_code}\n'
# {"error":{"message":"no todo t9","code":-32004,"data":{"code":"NOT_FOUND","httpStatus":404,"path":"todos.missing"}}}
# 404
```

| Field | Meaning |
|---|---|
| `message` | the text of the error: the exception's message |
| `code` | the JSON-RPC code tRPC uses for this error (table below) |
| `data.code` | the name of the error, which clients branch on |
| `data.httpStatus` | the HTTP status of the reply |
| `data.path` | the procedure the error came from |

## Error names

| HTTP | `data.code` | `code` |
|---|---|---|
| 400 | `BAD_REQUEST` | -32600 |
| 401 | `UNAUTHORIZED` | -32001 |
| 403 | `FORBIDDEN` | -32003 |
| 404 | `NOT_FOUND` | -32004 |
| 405 | `METHOD_NOT_SUPPORTED` | -32005 |
| 408 | `TIMEOUT` | -32008 |
| 409 | `CONFLICT` | -32009 |
| 412 | `PRECONDITION_FAILED` | -32012 |
| 413 | `PAYLOAD_TOO_LARGE` | -32013 |
| 422 | `UNPROCESSABLE_CONTENT` | -32602 |
| 429 | `TOO_MANY_REQUESTS` | -32029 |
| 500 | `INTERNAL_SERVER_ERROR` | -32603 |

Any other status is `INTERNAL_SERVER_ERROR`. How an exception picks its status is in [Guards and errors](/docs/rpc/guards-and-errors).

## Errors that never reach a procedure

| Request | Reply |
|---|---|
| several procedures without `batch=1`| `400 BAD_REQUEST`: "Several procedures need ?batch=1" |
| `input` that is not JSON | `400 BAD_REQUEST`: "The input must be JSON" |
| a procedure name that does not exist | `404 NOT_FOUND`: "No procedure named ..." |
| a query sent as `POST`, or a mutation as `GET` | `405 METHOD_NOT_SUPPORTED` |

## Calling it from the tRPC client

The official tRPC client calls these procedures with the same requests. See [Clients](/docs/rpc/clients#the-trpc-client).
''')

page("rpc/guards-and-errors", "Guards and errors", "Protecting procedures with guards, what a refused call returns, and how an exception picks the status and code of its error.", r'''
A procedure runs inside the same guard machinery as an HTTP route. Guards decide whether it runs, and the errors a procedure throws decide what the caller sees.

## Guards

A guard is a class with `canActivate`. It returns `true` to let the call through, or `false` to refuse it.

```kotlin
@Injectable class SignedInRpc : Guard {
    override suspend fun canActivate(ctx: ExecutionContext): Boolean =
        ctx.request.header("authorization") != null
}

@Router("todos")
class TodoRouter(private val store: TodoStore) {
    @UseGuards(SignedInRpc::class)
    @Query fun mine(): List<Todo> = store.all()
}
```

`ctx.request` is the request, so a guard can read its headers, its path and its query. Guards named in `@UseGuards` must be providers.

A refused call replies `403 FORBIDDEN`, with the message `Forbidden resource`:

```bash
curl -s http://localhost:8080/trpc/todos.mine
# {"error":{"message":"Forbidden resource","code":-32003,"data":{"code":"FORBIDDEN","httpStatus":403,"path":"todos.mine"}}}

curl -s http://localhost:8080/trpc/todos.mine -H 'authorization: Bearer demo'
# {"result":{"data":[...]}}
```

To guard every procedure, set `applyGlobalGuards = true` in `useRpc`. It is off by default, as it is for GraphQL and gRPC-Web.

## Errors from a procedure

Whatever a procedure throws becomes an error reply:

| Thrown | Reply | `data.code` |
|---|---|---|
| an `HttpException` subclass, such as `NotFoundException` | its status, and its message | the name for that status, from the table in [Wire format](/docs/rpc/wire-format) |
| `NotFoundException("no todo t9")` | 404, `no todo t9` | `NOT_FOUND` |
| `BadRequestException("title is required")` | 400, `title is required` | `BAD_REQUEST` |
| `ForbiddenException` (or a refused guard) | 403, `Forbidden resource` | `FORBIDDEN` |
| any other exception | 500, `Internal server error` | `INTERNAL_SERVER_ERROR` |

The last row is deliberate. The message of an unexpected exception is replaced, so internal detail does not reach the caller, and the exception is logged on the server with its stack trace.

```kotlin
@Router("todos")
class TodoRouter(private val store: TodoStore) {
    @Query fun missing(input: TodoId): Todo = throw NotFoundException("no todo ${input.id}")
}
```

```bash
curl -s -G 'http://localhost:8080/trpc/todos.missing' --data-urlencode 'input={"id":"t9"}'
# {"error":{"message":"no todo t9","code":-32004,"data":{"code":"NOT_FOUND","httpStatus":404,"path":"todos.missing"}}}
```

## Input errors

The input is decoded into the procedure's parameter type. When it does not match, the call is refused before the procedure runs:

```bash
curl -s -G 'http://localhost:8080/trpc/todos.byId' --data-urlencode 'input=not json'
# {"error":{"message":"The input must be JSON","code":-32600,"data":{"code":"BAD_REQUEST","httpStatus":400,"path":"todos.byId"}}}
```

An input that is JSON but does not fit the type is `400 BAD_REQUEST` with a message that names the procedure and the reason.

## Pipes and filters

`pipeline` in `useRpc` takes the same guards, interceptors, filters and pipes as gRPC. A filter that returns a response turns the exception into an error with that response's status and body as its message, which then maps through the same table. The RPC tests cover guards and error codes, and do not exercise filters on procedures.
''')

page("rpc/clients", "Clients", "Calling RPC procedures from TypeScript with the tRPC client or the generated typed client, and from Kotlin with RpcClient, with every call shown and its result.", r'''
There are three ways to call procedures. They all speak the same wire format, so a procedure does not need to know which client calls it.

## The tRPC client

The official tRPC client calls the procedures unchanged, because Kest serves the tRPC wire format. The check was run against `@trpc/client` 10.45.4, with the queries, mutations, batched calls and error codes all working.

```typescript
import { createTRPCProxyClient, httpBatchLink } from "@trpc/client";

const client: any = createTRPCProxyClient({
  links: [httpBatchLink({ url: "https://api.example.com/trpc" })],
});

const todo = await client.todos.byId.query({ id: "t1" });
const created = await client.todos.add.mutate({ title: "Ship", priority: "HIGH", labels: [] });

// two calls started together are one HTTP request, as httpBatchLink does
const [a, count] = await Promise.all([
  client.todos.byId.query({ id: "t1" }),
  client.report.total.query(),
]);

// a failed call throws an error whose data holds the code and the HTTP status
try {
  await client.todos.missing.query({ id: "t9" });
} catch (e: any) {
  console.log(e.message, e.data.code, e.data.httpStatus);   // "no todo t9" "NOT_FOUND" 404
}
```

The client is typed `any`. The `AppRouter` that [RpcTypes](/docs/rpc/typescript) writes is a plain type, not a tRPC router type, so tRPC cannot type its calls from it. The generated client below gives the types instead.

## The generated TypeScript client

`RpcTypes` writes a small client over `fetch`, with no dependency, and the types of every procedure:

```typescript
import { createRpcClient, RpcError } from "./api";

const api = createRpcClient({
  url: "https://api.example.com/trpc",
  headers: () => ({ authorization: `Bearer ${token}` }),   // called on every request
});

const todo = await api.query("todos.byId", { id: "t1" });          // typed: Todo | null
const created = await api.mutate("todos.add", { title: "Ship", priority: "HIGH", labels: [] });   // typed: Todo
const total = await api.query("report.total");                     // no input: typed number

try {
  await api.mutate("todos.complete", { id: "t9" });
} catch (e) {
  if (e instanceof RpcError) console.log(e.code, e.httpStatus, e.message);   // "NOT_FOUND" 404 "no todo t9"
}
```

`query` takes procedures that were declared as queries, and `mutate` takes mutations. Asking for the wrong one, or passing an input of the wrong type, is a compile error:

```typescript
api.query("todos.add", { title: "x", priority: "LOW", labels: [] });   // error: add is a mutation
api.mutate("todos.byId", { id: "t1" });                                // error: byId is a query
api.query("todos.byId", { id: 1 });                                    // error: id must be a string
```

The options are:

| Option | Meaning |
|---|---|
| `url` | the server and the path, such as `https://api.example.com/trpc` |
| `headers` | a function that returns headers for each request, such as a bearer token |
| `fetch` | a `fetch` to use instead of the global one, for tests or older runtimes |

## RpcClient in Kotlin

Another Kotlin service, or a test, calls the same procedures with their types:

```kotlin
val client = RpcClient("http://localhost:8080", "/trpc") { app.get(Codec::class) }
client.headers["authorization"] = "Bearer demo"

val created = client.mutate<Todo>("todos.add", NewTodo("Ship", Priority.HIGH, listOf("release")))
val todo = client.query<Todo?>("todos.byId", TodoId(created.id))
val all = client.query<List<Todo>>("todos.list")
val total = client.query<Int>("report.total")
```

The constructor takes the base URL, the path (default `/trpc`) and the codec. `headers` is sent with every call.

A procedure that fails throws `RpcError`:

```kotlin
try {
    client.query<Todo>("todos.missing", TodoId("t9"))
} catch (e: RpcError) {
    e.code          // "NOT_FOUND"
    e.httpStatus    // 404
    e.procedure     // "todos.missing"
    e.message       // "no todo t9"
}
```

From Java, `call(method, procedure, input, outputType)` takes the method (`GET` or `POST`) and a Kotlin `KType` for the output, because the reified `query` and `mutate` are not callable from Java.

## Which to use

| | Use it when |
|---|---|
| tRPC client | the web app already uses tRPC, and you want batching with its tooling |
| generated client | you want the types of this server and nothing else |
| `RpcClient` | a Kotlin service or a test calls the procedures |
''')

page("rpc/typescript", "TypeScript types", "How RpcTypes maps Kotlin types to TypeScript, the file it writes with its exact output, the generated client's API, and how to keep the web project in step with the server.", r'''
`RpcTypes` writes the TypeScript for a container's procedures. The web project imports it, so its calls are typed by the server's own Kotlin classes.

## Writing it

```kotlin
// at startup, every run
val api = app.http(NettyHttpAdapter(8080)) { useRpc { typescriptFile = "web/src/api.ts" } }

// from a build task or a test
RpcTypes.writeTo(File("web/src/api.ts"), app)

// only some routers
RpcTypes.writeTo(File("web/src/api.ts"), app, listOf(TodoRouter::class))

// as a string
val text: String = RpcTypes.typescript(app)
```

## The mapping

| Kotlin | TypeScript |
|---|---|
| `String`, `Char`, `UUID`, `ByteArray`, `java.time` types | `string` |
| `Int`, `Long`, `Short`, `Byte`, `Double`, `Float`, `BigDecimal`, `BigInteger` | `number` |
| `Boolean` | `boolean` |
| `IntArray`, `LongArray`, `DoubleArray`, `FloatArray`, `ShortArray` | `number[]` |
| `List`, `Set`, `Collection`, `Iterable`, `Sequence`, arrays | `T[]` |
| `Map<K, V>` | `Record<string, V>`, whatever the key type |
| `T?` | `T \| null` |
| an `enum class` | a union of its constants, such as `"LOW" \| "HIGH"` |
| a class with a primary constructor | an `interface` of its properties |
| `Unit`, as an output | `void` |
| no input | `void` |
| anything else | `unknown` |

A `Long` above 2^53 loses precision in JavaScript, so keep such values as strings in your classes.

<Callout type="note" title="Defaults are required in TypeScript">
A Kotlin parameter with a default value is still required in the generated TypeScript. For `data class NewTodo(val title: String, val priority: Priority = Priority.LOW, val labels: List<String> = emptyList())`, a client must send all three fields, because the generated type has no `?`. Send the default explicitly, as `labels: []`. Making such fields optional in the file is not supported yet.
</Callout>

Types are declared once each, in the order they are first needed, and a class that refers to itself is written correctly.

## What it writes

For the Todo API, `RpcTypes.writeTo` produces this file. The test that generates it asserts these declarations.

```typescript
// Generated by Kest from the @Query and @Mutation methods (RpcTypes). Do not edit: change the Kotlin types and write it again.

export interface Todo {
  id: string;
  title: string;
  done: boolean;
  priority: Priority;
  labels: string[];
  createdAt: string;
}

export type Priority = "LOW" | "HIGH";

export interface TodoId {
  id: string;
}

export interface NewTodo {
  title: string;
  priority: Priority;
  labels: string[];
}

export type AppRouter = {
  todos: {
    list: { kind: "query"; input: void; output: Todo[] };
    byId: { kind: "query"; input: TodoId; output: Todo | null };
    add: { kind: "mutation"; input: NewTodo; output: Todo };
    complete: { kind: "mutation"; input: TodoId; output: Todo };
    mine: { kind: "query"; input: void; output: Todo[] };
    missing: { kind: "query"; input: TodoId; output: Todo };
  };
  report: {
    total: { kind: "query"; input: void; output: number };
  };
};

export type Procedures = {
  "todos.list": { kind: "query"; input: void; output: Todo[] };
  "todos.byId": { kind: "query"; input: TodoId; output: Todo | null };
  "todos.add": { kind: "mutation"; input: NewTodo; output: Todo };
  "todos.complete": { kind: "mutation"; input: TodoId; output: Todo };
  "todos.mine": { kind: "query"; input: void; output: Todo[] };
  "todos.missing": { kind: "query"; input: TodoId; output: Todo };
  "report.total": { kind: "query"; input: void; output: number };
};
```

The file goes on with the client's helper types and the `createRpcClient` function, which is shown in [Clients](/docs/rpc/clients#the-generated-typescript-client).

## What each part is for

- **The interfaces and unions** are the types of the inputs and outputs. Edit the Kotlin class and write the file again.
- **`AppRouter`** nests the procedures by router: `AppRouter["todos"]["byId"]` is the type of that procedure. It is a plain type, not a tRPC router type.
- **`Procedures`** is the same set, flat, keyed by the full name. The generated client uses it, and so do `QueryName`, `MutationName`, `InputOf` and `OutputOf`, which give the names and types of each kind of procedure.
- **`RpcError`** is the error a failed call throws.
- **`createRpcClient`** is the typed client.

## Keeping them in step

The file is generated, so do not edit it. Change the Kotlin types, then write it again. The clean way is to write it at startup while developing, and to write it from a test in the build, so a change to a procedure that is not reflected in the file fails the build:

```kotlin
@Test fun `the web client types match the server`() {
    val app = Kest.create<TodoModule>()
    val committed = File("web/src/api.ts").readText().trim()
    assertEquals(committed, RpcTypes.typescript(app).trim())
}
```

Commit the file, so the web project builds from the same types the server has.

## Checking it

The generated text was compiled with `tsc --strict` against a client that calls the procedures, including checks that an input of the wrong type, or a query sent as a mutation, is rejected at compile time.
''')

page("rpc/examples", "Walkthrough: a Todo API", "A complete RPC API from start to finish: the types, the router, the module, the wire format with curl, the Kotlin client, and the TypeScript client, with the output of each step.", r'''
This walkthrough builds one RPC API end to end. The code is the code the Kest test suite runs.

## 1. The types and the store

```kotlin
enum class Priority { LOW, HIGH }
data class Todo(val id: String, val title: String, val done: Boolean, val priority: Priority, val labels: List<String>, val createdAt: String)
data class TodoId(val id: String)
data class NewTodo(val title: String, val priority: Priority = Priority.LOW, val labels: List<String> = emptyList())

@Injectable class TodoStore {
    private val todos = ConcurrentHashMap<String, Todo>()
    fun all(): List<Todo> = todos.values.sortedBy { it.id }
    fun find(id: String): Todo? = todos[id]
    fun add(n: NewTodo): Todo = Todo("t${todos.size + 1}", n.title, false, n.priority, n.labels, "2026-01-01T00:00:00Z").also { todos[it.id] = it }
    fun complete(id: String): Todo {
        val done = todos[id]?.copy(done = true) ?: throw NotFoundException("no todo $id")
        todos[id] = done
        return done
    }
}
```

## 2. The guard

```kotlin
@Injectable class SignedInRpc : Guard {
    override suspend fun canActivate(ctx: ExecutionContext): Boolean = ctx.request.header("authorization") != null
}
```

## 3. The router, and a router named from its class

```kotlin
@Router("todos") class TodoRouter(private val store: TodoStore) {
    @Query fun list(): List<Todo> = store.all()
    @Query fun byId(input: TodoId): Todo? = store.find(input.id)
    @Mutation fun add(input: NewTodo): Todo = store.add(input)
    @Mutation fun complete(input: TodoId): Todo = store.complete(input.id)
    @UseGuards(SignedInRpc::class) @Query fun mine(): List<Todo> = store.all()
    @Query fun missing(input: TodoId): Todo = throw NotFoundException("no todo ${input.id}")
}

// No @Router: the name comes from the class, so ReportController is the router `report`.
@Injectable class ReportController {
    @Query fun total(): Int = 42
}
```

## 4. The module and the server

```kotlin
@Module(imports = [JacksonJsonModule::class], providers = [TodoRouter::class, TodoStore::class, SignedInRpc::class, ReportController::class])
class TodoModule

fun main() {
    val app = Kest.create<TodoModule>()
    app.http(NettyHttpAdapter(8080)) {
        useRpc { typescriptFile = "web/src/api.ts" }
    }
}
```

## 5. The wire format, with curl

Add a todo. The reply is the created todo in the result envelope:

```bash
curl -s -X POST http://localhost:8080/trpc/todos.add \
  -H 'content-type: application/json' \
  -d '{"title":"Write docs","priority":"HIGH","labels":["docs"]}'
# {"result":{"data":{"id":"t1","title":"Write docs","done":false,"priority":"HIGH","labels":["docs"],"createdAt":"2026-01-01T00:00:00Z"}}}
```

Read it back by id, with the input as a URL-encoded parameter:

```bash
curl -s -G 'http://localhost:8080/trpc/todos.byId' --data-urlencode 'input={"id":"t1"}'
# {"result":{"data":{"id":"t1","title":"Write docs", ...}}}
```

Two procedures in one request:

```bash
curl -s -G 'http://localhost:8080/trpc/todos.byId,report.total' \
  --data-urlencode 'batch=1' --data-urlencode 'input={"0":{"id":"t1"},"1":null}'
# [{"result":{"data":{"id":"t1", ...}}},{"result":{"data":42}}]
```

A todo that does not exist, and the envelope for it:

```bash
curl -s -G 'http://localhost:8080/trpc/todos.missing' --data-urlencode 'input={"id":"t9"}' -w '\n%{http_code}\n'
# {"error":{"message":"no todo t9","code":-32004,"data":{"code":"NOT_FOUND","httpStatus":404,"path":"todos.missing"}}}
# 404
```

The guarded procedure, without and with the header:

```bash
curl -s http://localhost:8080/trpc/todos.mine
# {"error":{"message":"Forbidden resource","code":-32003,"data":{"code":"FORBIDDEN","httpStatus":403,"path":"todos.mine"}}}

curl -s http://localhost:8080/trpc/todos.mine -H 'authorization: Bearer demo'
# {"result":{"data":[{"id":"t1", ...}]}}
```

## 6. The Kotlin client

```kotlin
val client = RpcClient("http://localhost:8080", "/trpc") { app.get(Codec::class) }
client.headers["authorization"] = "Bearer demo"

val created = client.mutate<Todo>("todos.add", NewTodo("Ship", Priority.HIGH, listOf("release")))
client.query<Todo?>("todos.byId", TodoId(created.id))       // the todo
client.query<List<Todo>>("todos.list")                       // every todo
client.query<Int>("report.total")                            // 42

try {
    client.query<Todo>("todos.missing", TodoId("t9"))
} catch (e: RpcError) {
    println("${e.code} ${e.httpStatus} ${e.message}")        // NOT_FOUND 404 no todo t9
}
```

## 7. The TypeScript client

With `typescriptFile` set, the file in the web project has the types. Its client is then typed by the server:

```typescript
import { createRpcClient, RpcError } from "./api";

const api = createRpcClient({
  url: "http://localhost:8080/trpc",
  headers: () => ({ authorization: "Bearer demo" }),
});

const created = await api.mutate("todos.add", { title: "Ship", priority: "HIGH", labels: ["release"] });
const found = await api.query("todos.byId", { id: created.id });   // Todo | null
const total = await api.query("report.total");                     // number

try {
  await api.query("todos.missing", { id: "t9" });
} catch (e) {
  if (e instanceof RpcError) console.log(e.code, e.httpStatus);    // NOT_FOUND 404
}
```

## What to read next

- [Wire format](/docs/rpc/wire-format) for every request and reply shape.
- [Guards and errors](/docs/rpc/guards-and-errors) for how an exception becomes an error.
- [TypeScript types](/docs/rpc/typescript) for the full mapping.
''')

print("p101 ok")
