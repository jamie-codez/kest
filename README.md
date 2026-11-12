<p align="center"><img src="docs/logo.svg" width="96" alt="Kest"></p>

# Kest

A NestJS-style framework for the JVM/Kotlin: modules, DI, controllers, pipes and friends, with **compile-time** wiring (KSP) instead of runtime reflection. Organised like NestJS: a small `core` plus opt-in packages.

## Install the CLI

```bash
curl -fsSL https://raw.githubusercontent.com/jamie-codez/kest/main/install.sh | bash      # needs Java 21+
kest new shop --package com.acme.shop && cd shop && gradle wrapper && ./gradlew run
```

Other ways to install, and starting a project with plain Gradle or in Java: see the docs pages *Install*, *Start with Gradle* and *JVM languages*. Commit messages follow [Conventional Commits](CONTRIBUTING.md); releases are automatic.

## Using it

```kotlin
// build.gradle.kts of your app
plugins { id("com.google.devtools.ksp") }
dependencies {
    implementation(platform("io.kest.framework:bom:<version>"))   // one version for everything
    implementation("io.kest.framework:core")
    implementation("io.kest.framework:http-server")
    implementation("io.kest.framework:http-server-netty")         // HTTP engine (or http-server-jdk for tests)
    implementation("io.kest.framework:json-kotlinx")              // or json-jackson
    implementation("io.kest.framework:validation")
    ksp(platform("io.kest.framework:bom:<version>"))        // the BOM must be applied to ksp too
    ksp("io.kest.framework:processor")                            // once; serves every package
}
```

`examples/basic` is a complete app. Inside this repo the same packages are `project(":core")` etc.

## Packages

| Artifact | Nest equivalent | Status |
|---|---|---|
| `core` | `@nestjs/common` + `core` | Modules, DI, `by inject()`, `@Controller`, lifecycle hooks, provider overrides |
| `http-server` | `@nestjs/common` (http) | Routing (segment trie), parameter binding, pipes, **guards, `@Role`/`@Roles`, custom decorators**, exceptions, `HttpStatus`, `Codec` + `HttpAdapter` SPIs |
| `processor` | (build-time, no equivalent) | KSP: module graph validation, route + validator generation. One processor, extended through `Contributor`s |
| `http-server-jdk` | `platform-express` | JDK HTTP server, one virtual thread per request. Zero dependencies; for tests and small services |
| `http-server-netty` | `platform-fastify` | Netty 4.2 engine: epoll/kqueue/nio, pooled direct buffers, virtual-thread or event-loop dispatch, TLS, body limit, idle timeout, graceful stop. Runs the store-api example. Not benchmarked |
| `json-kotlinx`, `json-jackson` | (body parsing) | `Codec` implementations |
| `validation` | `class-validator` + `ValidationPipe` | `@NotBlank @NotEmpty @Email @Url @Uuid @Size @Min @Max @Positive @PositiveOrZero @Negative @NegativeOrZero @Pattern @OneOf @Valid`, `ValidationPipe`, `ValidationModule` |
| `orm`, `orm-sql`, `orm-postgres`, `orm-mysql`, `orm-mongo` | `@nestjs/typeorm` | Entities, generated repositories with derived queries, several named databases at once (SQL and MongoDB), atomic writes, transactions, optimistic locking. See docs/orm-design.md |
| `api-docs` | `@nestjs/swagger` | Swagger-style annotations, a GitBook-style reference site with an in-browser sandbox, OpenAPI 3 export |
| `config`, `security`, `throttler`, `cache`, `schedule`, `event-emitter`, `health`, `http-client`, `testing`, `mailer` | `@nestjs/config`, `jwt`, `throttler`, `cache-manager`, `schedule`, `event-emitter`, `terminus`, `axios`, `testing`, mailer | Dynamic modules (`forRoot`/`register`); see docs/nestjs-parity.md |
| `websocket`, `queue`, `queue-redis`, `cqrs`, `graphql` | `websockets`, `bullmq`, `cqrs`, `graphql` | Gateways, queues, buses, schema-first GraphQL |
| `microservices`, `microservices-redis`, `-nats`, `-mqtt`, `-rabbitmq`, `-kafka`, `-grpc` | `@nestjs/microservices` | `@MessagePattern`/`@EventPattern`, `ClientProxy`; TCP built in; gRPC from `.proto` files with `@GrpcMethod` |
| `cache-redis`, `throttler-redis`, `session-redis`, `queue-redis`, `orm-migrations` | | Redis stores that share state across instances; SQL migrations |
| `bom` | | Version constraints for every package |

More packages: `views`, `template`, `views-freemarker`, `views-thymeleaf` (MVC), `cache-caffeine`, `cache-memcached`, `metrics`, `opentelemetry`, `health-orm`, `cli`. The full catalogue is in the docs site (`website/`).

## The command line

```bash
./gradlew :cli:installDist
packages/cli/build/install/kest/bin/kest new shop --package com.acme.shop --orm postgres
cd shop && ./gradlew kest --args="g resource orders"
```

## Documentation site

`website/` is a Next.js site (shadcn/ui, Tailwind, JetBrains Mono, Mermaid) with the full docs, search and a [gap analysis](website/content/reference/gaps.mdx). `cd website && pnpm install && pnpm dev`.

## Adding a package

```
tools/new-package.sh rate-limit "Kest rate limiting" --module
```

That creates `packages/rate-limit/` with a build file, a `@Module` stub and a README. **Nothing else to edit**: `settings.gradle.kts` discovers every `packages/*/build.gradle.kts`, the root build gives it Kotlin, the `core` dependency, publishing and (if it applies KSP) the processor, and the BOM constrains it automatically. Its build file only lists what is special about it (third-party libraries).

If the package needs build-time code generation (ORM entity metadata, OpenAPI schemas...), add a `Contributor` to `packages/processor` and register it in `KestProcessor`. Contributors match annotations by name, so the processor never depends on the packages it serves.

## Releasing

- Local: `./gradlew publish` writes every package and the BOM to `build/local-repo`.
- CI: push a tag `vX.Y.Z`; `.github/workflows/release.yml` publishes everything at that version to `-Pkest.repo.url` with `KEST_REPO_USER` / `KEST_REPO_PASSWORD`.
- All packages share one version (lockstep, like NestJS), set in `gradle.properties` (`0.1.0-SNAPSHOT` for now; move to `1.0.0` when the API settles).
- **Not done:** Maven Central needs artifact signing, the Central Portal publishing flow and real javadocs (Dokka). The POM metadata URL is a placeholder.

## Validation

```kotlin
@Serializable
data class CreateUserDto(
    @NotBlank @Email val email: String,
    @Size(min = 8, max = 72) val password: String,
    @Valid val address: AddressDto? = null,          // nested; works on collections too
)

fun main() { Kest.run<AppModule>().http(JdkHttpAdapter()) { usePipes(ValidationPipe::class) } }
```

A bad body returns 400 in the NestJS shape: `{"statusCode":400,"message":["email must be an email","password must be between 8 and 72 characters long"],"error":"Bad Request"}`.
The processor generates `CreateUserDto_Validator` (plain Kotlin calling `Constraints.*`); nothing is reflective. Null values pass every constraint except `@NotBlank`/`@NotEmpty`, so a nullable type means "optional". `message = "..."` overrides any default message. Constraints on superclasses apply.

Pipes are general: implement `io.kest.http.Pipe` and register it with `usePipes(...)` to transform or reject any bound argument (body, `@Param`, `@Query`, `@Header`).

## Status of verification

See [PROGRESS.md](PROGRESS.md) for the current state and [docs/nestjs-parity.md](docs/nestjs-parity.md) for the NestJS feature-by-feature mapping. In short: `./gradlew build` passes, and 149 tests run against real PostgreSQL, MySQL, MongoDB, Redis, Memcached, NATS, RabbitMQ, MQTT, Kafka and SMTP servers (start them with `tools/test-infra.sh up all`).

## Known limitations

- Validation: Kotlin classes only for now (generated code reads public properties); no validation groups; no custom constraint annotations yet; only request bodies are validated by `ValidationPipe`.
- One provider per type across the whole app (not per module as in Nest). `by inject()` validation is heuristic.
- Query/header parameters with defaults are treated as required; use nullable for optional.

## Roadmap

Speed is a stated requirement for `http-server*` and `orm`; see [docs/performance.md](docs/performance.md) and [docs/orm-design.md](docs/orm-design.md). Nothing is measured yet.

**Prerequisites in `http-server`** (before most rows below can exist):
1. Interceptors / filters / middleware (guards are done). Unblocks `transformer`, `cookie`, and packaged `security` and `rate-limit`.
2. Streaming responses and upgrade hooks in the `HttpAdapter` SPI. Unblocks `sse-server` and `websocket`.

| Package | Needs first | Likely implementation |
|---|---|---|
| `config` | dynamic modules | env, `.env`, `.properties`/yaml/toml, typed `@ConfigProperties` |
| `transformer` | interceptors | `@Exclude`/`@Expose`/`@Transform`, response shaping |
| `security` | guards | JWT, roles, CORS, security headers |
| `rate-limit` | guards | in-memory + Redis store |
| `http-client` | | over `java.net.http`, interceptors, retries, timeouts |
| `sse-server` | streaming SPI | `text/event-stream` responses, backpressure |
| `sse-client` | `http-client` | reconnecting event-stream consumer |
| `websocket` | upgrade SPI | Netty handler, rooms, per-message codecs |
| `mqtt` | | Eclipse Paho or HiveMQ client wrapped as a module + `@MqttSubscribe` |
| `rabbitmq` | | amqp-client, `@RabbitListener`, publisher confirms |
| `kafka` | | kafka-clients, `@KafkaListener`, batching, manual commits |
| `sqs` | | AWS SDK v2 async client, long polling, `@SqsListener` |
| `redis` | | Lettuce wrapped in a module |
| `mail` | | SMTP via Jakarta Mail, templates |
| `cookie` | | request/response cookies on `HttpContext` |
| `media` | | multipart uploads, streaming to disk/S3 |
| `testing` | | `TestApp`, provider overrides, HTTP test client |
| `http-status-codes` | | already in `http-server` as `HttpStatus` |

Messaging packages (mqtt, rabbitmq, kafka, sqs) share one shape: a connection module plus listener annotations that the processor turns into generated subscriptions via the existing `AttachmentGenerator` SPI, so they need no new core machinery.
