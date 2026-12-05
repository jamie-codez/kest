import os
from gen_pages_lib import *

# gRPC and RPC: two more API styles beside REST and GraphQL. Their code is what the tests in
# examples/microservices-tests (ms/web/GrpcWebTest.kt) and examples/platform-tests (plat/rpc/RpcTest.kt) run.

page("grpc/overview", "Overview", "gRPC as an API style: the same handlers served over HTTP for browsers, and over the native gRPC port for services and mobile apps.", r'''
A Kest application can answer the same handlers in four styles: REST controllers, GraphQL resolvers, **gRPC**, and **RPC** (tRPC-style procedures). gRPC is the style for typed contracts between services and for clients that generate their code from a `.proto` file.

Two ways to serve gRPC, and both use the same `@Router` and `@GrpcMethod` handlers:

| | Where | Callers | Use it for |
|---|---|---|---|
| **gRPC-Web over HTTP** | `useGrpc { }` on the HTTP port | browsers, and any client that speaks gRPC-Web | a website calling your backend next to REST and GraphQL |
| **Native gRPC** | `app.grpc(port, schema)` on its own port | gRPC clients in any language (HTTP/2) | service-to-service calls, mobile apps with a gRPC library |

```kotlin
// One port: REST, GraphQL and gRPC-Web. Browsers call /web.Greeter/SayHello.
val web = app.http(NettyHttpAdapter(8080)) {
    useGraphQL { schema = "type Query { hello: String }" }
    useGrpc { packageName = "web" }
}

// The native gRPC port, for services and native clients.
val native = app.grpc(9090, ProtoSchema.load("src/main/proto/greeter.proto"))
```

Both serve the same handlers, so a guard on a handler protects it on either. See [Routers and methods](/docs/grpc/routers) for the handlers, [The .proto file](/docs/grpc/proto) for the schema, [gRPC-Web over HTTP](/docs/grpc/grpc-web) for browsers, and [Native gRPC](/docs/grpc/native) for the port-based server and its clients.

If you want typed procedures without a `.proto` file, see [RPC: overview](/docs/rpc/overview).
''')

page("grpc/routers", "Routers and methods", "The @Router class and @GrpcMethod handlers: the naming, the parameters, streams, metadata and errors.", r'''
A **`@Router`** class is the gRPC entry point, the way a `@Controller` is for HTTP. Its **`@GrpcMethod`** functions are the methods of a service. List the router in a module's `providers`.

```kotlin
@Router
class GreeterRouter {
    @GrpcMethod("Greeter", "SayHello")
    fun sayHello(req: HelloRequest, meta: GrpcMetadata) = HelloReply("Hello ${req.name} trace=${meta.headers["x-trace"]}")

    @UseGuards(TokenGuard::class) @Role("ADMIN")
    @GrpcMethod("Greeter", "Secret")
    fun secret(req: HelloRequest) = HelloReply("top secret")
}
```

## Naming

The service and method names come from the annotation. Leave them out and they follow the names: a class's trailing `Service` or `Controller` is dropped, so `GreeterService` serves `Greeter`, and the function `sayHello` is the rpc `SayHello`. Use `@GrpcMethod(service = "...", method = "...")` to choose them exactly.

## Parameters and streams

| Signature | RPC |
|---|---|
| `fun f(req: Req): Res` | unary |
| `fun f(req: Req): Sequence<Res>` | server stream |
| `fun f(reqs: Sequence<Req>): Res` | client stream |
| `fun f(reqs: Iterator<Req>): Sequence<Res>` | bidirectional |

The request is the first parameter that is not metadata. A `GrpcMetadata` parameter, in any position, gives the call's headers, and `meta.remaining()` gives the time left before its deadline.

## Errors

A handler's exception becomes a gRPC status. `NotFoundException` is `NOT_FOUND`, a refused guard is `PERMISSION_DENIED`, a `BadRequestException` is `INVALID_ARGUMENT`, and anything unexpected is `INTERNAL` with a generic message, so internal detail does not leak.

## Generating the .proto

The `.proto` file can be written from these handlers instead of the other way round. See [The .proto file](/docs/grpc/proto).
''')

page("grpc/proto", "The .proto file", "Generate the .proto from the @GrpcMethod handlers, write it to disk, serve it, or load one you wrote.", r'''
gRPC needs a `.proto` description of the services. Kest works from either direction.

## Code-first: from the handlers

With no schema given, `useGrpc` generates the `.proto` from the `@GrpcMethod` handlers, the way GraphQL generates its SDL from `@Query` methods. Each handler's parameter and return types become messages.

```kotlin
val web = app.http(NettyHttpAdapter(8080)) {
    useGrpc {
        packageName = "web"                         // the proto package: web.Greeter
        autoProtoFile = "src/main/proto/greeter.proto"   // written at startup, so you can commit it
        protoPath = "/grpc/greeter.proto"            // served as text for clients that generate stubs
    }
}
```

`ProtoGenerator` does the same without a server, for a build task or a test:

```kotlin
ProtoGenerator.writeTo(File("src/main/proto/greeter.proto"), app, packageName = "web")
```

Mapping: `String` is `string`, `Int`, `Short` and `Byte` are `int32`, `Long` is `int64`, `Float` is `float`, `Double` is `double`, `Boolean` is `bool`, and `ByteArray` is `bytes`. A list is `repeated`, a map is `map<K, V>`, and a nullable scalar or enum is `optional`. A class becomes a message with its primary-constructor properties in order, and an enum becomes an `enum`.

## Schema-first: from a file

Pass a schema when the `.proto` is the source of truth:

```kotlin
val web = app.http(NettyHttpAdapter(8080)) { useGrpc { schema = ProtoSchema.load("src/main/proto/greeter.proto") } }
```

`ProtoSchema.load` reads the file, and `ProtoSchema.parse` reads text you already hold. Both forms serve the same handlers, and a handler's `service` and `method` names must match the file.
''')

page("grpc/grpc-web", "gRPC-Web over HTTP", "Serve gRPC on the HTTP port for browsers: the routes, the framing, CORS, deadlines, and what is buffered.", r'''
`useGrpc` serves every `@GrpcMethod` rpc on the HTTP port, at `POST /<package>.<Service>/<Method>`, speaking the **gRPC-Web** protocol. Browsers and other gRPC-Web clients call it. It sits next to REST and GraphQL, and the same guards, pipes and handlers run.

```kotlin
val web = app.http(NettyHttpAdapter(8080)) {
    enableCors(CorsOptions(allowedHeaders = listOf("content-type", "x-grpc-web", "x-user-agent", "grpc-timeout"), exposedHeaders = listOf("grpc-status", "grpc-message")))
    useGrpc { packageName = "web" }
}
```

## The protocol

Each request body is gRPC messages, each in a frame: one flag byte, a four-byte big-endian length, and the message. A reply ends with a **trailer frame** (flag `0x80`) that carries `grpc-status` and `grpc-message`. The HTTP status is 200 even when the call failed, because the status is in the trailer, as gRPC-Web requires.

- `application/grpc-web+proto` is the binary form.
- `application/grpc-web-text` is the same frames, base64-encoded.
- `application/grpc` (native gRPC over HTTP/2) is answered with `415`. Native clients use the port of [Native gRPC](/docs/grpc/native).

## Deadlines

The `grpc-timeout` header is the caller's deadline. The handler reads what is left with `meta.remaining()`, and a call past its deadline is cancelled, like the native server.

## Streams are buffered

The routes read a client stream in full before the handler runs, and write a server stream when the handler returns. This is how gRPC-Web works over HTTP/1.1, and it covers unary calls, server streams and client streams. A bidirectional call sees every message the client sent, but it cannot reply while the client is still sending. For a live, two-way stream, use the native server.

## Calling it from a browser

Browsers call gRPC-Web through a client library generated from your `.proto` file, such as `grpc-web` with `protoc`. Point it at the HTTP port:

```javascript
const client = new GreeterClient("https://api.example.com");   // the stub generated for your service
const reply = await client.sayHello({ name: "Ann" });
```

The framing above is what the generated library sends. Kest's own tests send it by hand, so the wire format is covered, but a real browser client is a separate check you should make for your stack.

## Option summary

`schema`, `resolvers`, `packageName`, `autoProtoFile` and `protoPath` choose the proto. `applyGlobalGuards` (off by default, as for GraphQL) runs the app's global guards on these routes. `pipeline` takes the same pipe, filter and interceptor settings as the native server.
''')

page("grpc/native", "Native gRPC", "The gRPC server on its own port for services and native clients, its clients, TLS, health and reflection.", r'''
`app.grpc(port, schema)` serves gRPC over HTTP/2 on a port of its own. Use it when the callers are other services, or native gRPC clients in any language, which need HTTP/2 trailers. Browsers use [gRPC-Web over HTTP](/docs/grpc/grpc-web) instead.

```kotlin
val server = app.grpc(9090, ProtoSchema.load("src/main/proto/greeter.proto"), reflection = true)
```

`reflection = true` lets tools such as `grpcurl` read the schema from the port. Leave it off in production unless you want the schema public. TLS is `tls = GrpcTls(certChain, privateKey, trustCerts, requireClientCert = true)` for mutual TLS.

It runs the same `@Router` and `@GrpcMethod` handlers, with all four call types, streams in both directions, metadata, deadlines, TLS and mutual TLS, health checks, and optional reflection.

## Clients

```kotlin
val client = GrpcClient("localhost", 9090, schema) { app.get(Codec::class) }
val reply = client.unary<HelloReply>("Greeter", "SayHello", HelloRequest("Ann"))
```

The full client surface, streams, deadlines and load balancing, is in [gRPC](/docs/messaging/grpc), which covers the native server in detail.

## Choosing between the two

Use gRPC-Web when a browser or a web-facing client calls you, so it shares the HTTP port, its CORS, and its authentication with REST and GraphQL. Use the native port for service-to-service calls and for live bidirectional streams.
''')

page("rpc/overview", "Overview", "tRPC-style procedures for Kotlin: typed functions served as JSON, with TypeScript types for the web client.", r'''
**RPC** is the style tRPC popularised: you write a function, and its input and output types are the contract. The client calls the function by name and gets the types back, with no schema file. tRPC does this for TypeScript. Kest does it for Kotlin on the server, and gives TypeScript clients the same types.

```kotlin
@RpcRouter("user")
class UserRouter {
    @Procedure fun byId(input: UserId): User? = users[input.id]
    @Procedure(mutation = true) fun create(input: NewUser): User = save(input)
}

val api = app.http(NettyHttpAdapter(8080)) { useRpc { typescriptFile = "web/src/api.ts" } }
```

The procedures are served at `/trpc/user.byId` and `/trpc/user.create`, in the **tRPC HTTP wire format**. The official `@trpc/client` calls them unchanged. The check was run against `@trpc/client` 10.45: queries, mutations, batched calls and error codes all worked.

## When to use which

- **REST**: resources that many kinds of client read, with caching and HTTP tooling.
- **GraphQL**: clients that choose the fields they need from one graph.
- **gRPC**: typed contracts between services, and clients generated from a `.proto` file.
- **RPC**: a TypeScript web app and a Kotlin backend that you want to change together, with no schema to maintain.

See [Routers and procedures](/docs/rpc/procedures), [Clients](/docs/rpc/clients), [TypeScript types](/docs/rpc/typescript) and the [wire format](/docs/rpc/wire-format).
''')

page("rpc/procedures", "Routers and procedures", "@RpcRouter groups @Procedure methods into routers; their input, output, guards and names.", r'''
A **`@RpcRouter`** class groups procedures, the way a controller groups routes. Each **`@Procedure`** method is one procedure, named `<router>.<method>`.

```kotlin
@RpcRouter("user")
class UserRouter {
    @Procedure fun byId(input: UserId): User? = users[input.id]          // query: GET
    @Procedure fun list(): List<User> = users.values.toList()            // no input
    @Procedure(mutation = true) fun create(input: NewUser): User = save(input)   // mutation: POST

    @UseGuards(AdminGuard::class)
    @Procedure fun secret(): String = "classified"
}

@Module(imports = [JacksonJsonModule::class], providers = [UserRouter::class, AdminGuard::class])
class ApiModule
```

## Names

The router is the `@RpcRouter` name. Without one, it is the class name without `Router`, `Controller` or `Service`, lower-cased at the start: `UserRouter` is `user`, and `TodoController` is `todo`. A procedure is the method name, or `@Procedure(name = "...")`. Two procedures with the same full name are refused at startup.

## Queries and mutations

A query is read with `GET`, and its input travels in the `input` query parameter as JSON. A mutation is written with `POST`, and its input is the JSON body. Calling a query with `POST`, or a mutation with `GET`, is a `405`.

A procedure takes at most one input, its first parameter. No parameter means no input.

## Guards, pipes and filters

Procedures run through the same pipeline as HTTP routes. `@UseGuards`, `@Authenticated` and `@Roles` protect them, and a refusal is `403`. Pipes validate the input, and exception filters shape the error. Set `applyGlobalGuards = true` to run the app's global guards on every procedure, as the GraphQL and gRPC-Web routes can.

## Errors

A procedure's exception becomes an error reply with a tRPC code and the HTTP status. `NotFoundException` is `NOT_FOUND` (404). Anything unexpected is `INTERNAL_SERVER_ERROR` with a generic message, so internal detail does not leak.
''')

page("rpc/clients", "Clients", "Call RPC procedures from a TypeScript app with the tRPC client or the generated client, and from Kotlin with RpcClient.", r'''
There are three ways to call procedures, and all of them speak the same wire format.

## From TypeScript: the tRPC client

The tRPC client works unchanged, because Kest serves the tRPC wire format:

```typescript
import { createTRPCProxyClient, httpBatchLink } from "@trpc/client";

const client = createTRPCProxyClient<any>({
  links: [httpBatchLink({ url: "https://api.example.com/trpc" })],
});

const user = await client.user.byId.query({ id: "u1" });
const created = await client.user.create.mutate({ name: "Ann", plan: "PRO" });
```

Calls made together in one tick are batched into one request, as `httpBatchLink` does for tRPC.

## From TypeScript: the generated client

[`RpcTypes`](/docs/rpc/typescript) writes a file with the types and a small typed client over `fetch`, with no dependency:

```typescript
import { createRpcClient, RpcError } from "./api";

const api = createRpcClient({ url: "https://api.example.com/trpc", headers: () => ({ authorization: `Bearer ${token}` }) });
const user = await api.query("user.byId", { id: "u1" });   // typed: User | null
try {
  await api.mutate("user.create", { name: "Ann", plan: "PRO" });
} catch (e) {
  if (e instanceof RpcError) console.log(e.code, e.httpStatus);   // "FORBIDDEN", 403
}
```

A wrong input or a query called as a mutation is a compile error, not a runtime one.

## From Kotlin: RpcClient

Another Kotlin service, or a test, calls the same procedures with their types:

```kotlin
val client = RpcClient("http://localhost:8080", "/trpc") { app.get(Codec::class) }
client.headers["authorization"] = "Bearer ..."
val user = client.query<User?>("user.byId", UserId("u1"))
val created = client.mutate<User>("user.create", NewUser("Ann", Plan.PRO))
```

A failed call throws `RpcError`, with its `code`, `httpStatus`, `procedure` and message.
''')

page("rpc/typescript", "TypeScript types", "How RpcTypes maps Kotlin types to TypeScript, what it writes, and how to keep the web project in step.", r'''
`RpcTypes` writes the TypeScript for a container's procedures. The web project imports it, so its calls are typed by your Kotlin classes.

```kotlin
// at startup, on every run
val api = app.http(NettyHttpAdapter(8080)) { useRpc { typescriptFile = "web/src/api.ts" } }

// or from a build task or a test
RpcTypes.writeTo(File("web/src/api.ts"), app)
```

## What is written

- An `interface` for each class the procedures use, with its primary-constructor properties in order.
- A union of string literals for each enum.
- `AppRouter`, the procedures nested by router, as tRPC has it.
- `Procedures`, the same procedures flat by full name (`"user.byId"`), which the typed client uses.
- `createRpcClient`, a `fetch` client with `query` and `mutate`, and `RpcError`.

## Mapping

| Kotlin | TypeScript |
|---|---|
| `String`, `Char`, `UUID`, `java.time` types | `string` |
| `Int`, `Long`, `Short`, `Byte`, `Double`, `Float`, `BigDecimal`, `BigInteger` | `number` |
| `Boolean` | `boolean` |
| `List`, `Set`, `Collection`, `Sequence`, arrays | `T[]` |
| `Map<String, V>` | `Record<string, V>` |
| `T?` | `T \| null` |
| an enum | `"A" \| "B"` |
| a class | `interface` |
| `Unit` (no output) | `void` |
| anything else | `unknown` |

A `Long` above 2^53 loses precision in JavaScript, so keep such values as strings in your classes.

## Keeping them in step

Write the file in the same build step as the server, and commit it, so a change to a Kotlin type is a change to the web client too. The output was checked with `tsc --strict` against a client that calls the procedures, including checks that a wrong input or a query sent as a mutation is rejected at compile time.
''')

page("rpc/wire-format", "Wire format", "The HTTP shape of RPC calls: GET for queries, POST for mutations, batching, the result envelope and error codes.", r'''
This is the tRPC HTTP wire format, so a client built for tRPC reads the replies, and you can call the procedures with any HTTP client.

## Requests

| Call | Request |
|---|---|
| query | `GET /trpc/user.byId?input=<url-encoded JSON>` |
| query with no input | `GET /trpc/todo.count` |
| mutation | `POST /trpc/user.create` with the JSON input as the body |
| batch | `GET /trpc/user.byId,todo.count?batch=1&input={"0":{"id":"u1"},"1":null}` |

A batch names its procedures separated by commas, and its input is an object keyed by position, `"0"`, `"1"` and so on. Several procedures without `batch=1` are a `400`.

## Replies

A successful call is `{"result":{"data": ...}}`. A batch is an array of these, one per procedure, in the order asked. The HTTP status of a batch is `200`, or the status of its first failed call.

A failed call is:

```json
{"error":{"message":"no user x","code":-32004,"data":{"code":"NOT_FOUND","httpStatus":404,"path":"user.byId"}}}
```

The `data.code` is the name a client branches on, and `httpStatus` is the HTTP status.

## Error names

| HTTP | `data.code` | JSON-RPC code |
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

The path is configurable with `useRpc { path = "/api/rpc" }`. Everything else in this page holds for any path.
''')

print("p100 ok")
