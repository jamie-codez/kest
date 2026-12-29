<p align="center"><img src="docs/logo.svg" width="96" alt="Kest"></p>

# Kest

<p align="center">
  <a href="https://github.com/jamie-codez/kest/actions/workflows/ci.yml"><img src="https://github.com/jamie-codez/kest/actions/workflows/ci.yml/badge.svg?branch=main" alt="CI"></a>
  <a href="https://github.com/jamie-codez/kest/actions/workflows/ci.yml"><img src="https://github.com/jamie-codez/kest/actions/workflows/ci.yml/badge.svg?event=pull_request" alt="Tests on pull requests"></a>
  <a href="https://github.com/jamie-codez/kest/actions/workflows/release.yml"><img src="https://github.com/jamie-codez/kest/actions/workflows/release.yml/badge.svg?branch=prod" alt="Release"></a>
  <a href="https://github.com/jamie-codez/kest/releases/latest"><img src="https://img.shields.io/github/v/release/jamie-codez/kest" alt="Latest release"></a>
</p>

A NestJS-style framework for the JVM/Kotlin: modules, DI, controllers, pipes and friends, with **compile-time** wiring (KSP) instead of runtime reflection. Organised like NestJS: a small `core` plus opt-in packages.

> **Preview (0.x).** Kest is tested and used in the example applications, but its API is still settling.

## Install the CLI

```bash
curl -fsSL https://raw.githubusercontent.com/jamie-codez/kest/main/install.sh | bash      # needs Java 11+
kest new shop --package com.acme.shop && cd shop && gradle wrapper && ./gradlew run
```

Other ways to install, and starting a project with plain Gradle or in Java: see the docs pages *Install*, *Start with Gradle* and *JVM languages*. Commit messages follow [Conventional Commits](CONTRIBUTING.md); releases are automatic.

## Using it

```kotlin
// build.gradle.kts of your app
plugins { id("com.google.devtools.ksp") }
dependencies {
    implementation(platform("com.github.jamie-codez.kest:bom:v2.8.0"))   // one version for everything
    implementation("com.github.jamie-codez.kest:core")
    implementation("com.github.jamie-codez.kest:http-server")
    implementation("com.github.jamie-codez.kest:http-server-netty")         // HTTP engine (or http-server-jdk for tests)
    implementation("com.github.jamie-codez.kest:json-kotlinx")              // or json-jackson
    implementation("com.github.jamie-codez.kest:validation")
    ksp(platform("com.github.jamie-codez.kest:bom:v2.8.0"))        // the BOM must be applied to ksp too
    ksp("com.github.jamie-codez.kest:processor")                            // once; serves every package
}
```

`examples/basic` is a complete app. Inside this repo the same packages are `project(":core")` etc.

To ship a GraalVM native executable (faster start, less memory, no JVM at run time), run `./gradlew nativeCompile` in a project pinned to 2.6.0 or later. The [native executable](https://kest.rokenite.com/docs/reference/native-image) page covers the requirements.

## Packages

| Artifact | Nest equivalent | Status |
|---|---|---|
| `core` | `@nestjs/common` + `core` | Modules, DI, `by inject()`, `@Controller`, lifecycle hooks, provider overrides |
| `http-server` | `@nestjs/common` (http) | Routing (segment trie), parameter binding, pipes, server-sent events (@Sse), **guards, `@Role`/`@Roles`, custom decorators**, exceptions, `HttpStatus`, `Codec` + `HttpAdapter` SPIs |
| `processor` | (build-time, no equivalent) | KSP: module graph validation, route + validator generation. One processor, extended through `Contributor`s |
| `http-server-jdk` | `platform-express` | JDK HTTP server, one virtual thread per request. Zero dependencies; for tests and small services |
| `http-server-netty` | `platform-fastify` | Netty 4.2 engine: epoll/kqueue/nio, pooled direct buffers, virtual-thread or event-loop dispatch, TLS, body limit, idle timeout, graceful stop. Runs the store-api example. Not benchmarked |
| `http-server-vertx` | (no equivalent) | Eclipse Vert.x engine: event loops, handlers on virtual threads, can share a `Vertx` instance; bounded graceful stop. No WebSockets yet |
| `json-kotlinx`, `json-jackson` | (body parsing) | `Codec` implementations |
| `validation` | `class-validator` + `ValidationPipe` | `@NotBlank @NotEmpty @Email @Url @Uuid @Size @Min @Max @Positive @PositiveOrZero @Negative @NegativeOrZero @Pattern @OneOf @Valid`, `ValidationPipe`, `ValidationModule` |
| `orm`, `orm-sql`, `orm-postgres`, `orm-mysql`, `orm-mongo` | `@nestjs/typeorm` | Entities, generated repositories with derived queries, several named databases at once (SQL and MongoDB), atomic writes, transactions, optimistic locking. See docs/orm-design.md |
| `api-docs` | `@nestjs/swagger` | Swagger-style annotations, a GitBook-style reference site with an in-browser sandbox, OpenAPI 3 export |
| `config`, `security`, `throttler`, `cache`, `schedule`, `event-emitter`, `health`, `http-client`, `testing`, `mailer`, `firebase` | `@nestjs/config`, `jwt`, `throttler`, `cache-manager`, `schedule`, `event-emitter`, `terminus`, `axios`, `testing`, mailer, `firebase-admin` | Dynamic modules (`forRoot`/`register`); see docs/nestjs-parity.md |
| `websocket`, `queue`, `queue-redis`, `cqrs`, `graphql` | `websockets`, `bullmq`, `cqrs`, `graphql` | Gateways, queues, buses, schema-first GraphQL |
| `microservices`, `microservices-redis`, `-nats`, `-mqtt`, `-rabbitmq`, `-kafka`, `-grpc` | `@nestjs/microservices` | `@MessagePattern`/`@EventPattern`, `ClientProxy`; TCP built in; gRPC from `.proto` files or generated from `@GrpcMethod` handlers; `useGrpc` serves them to browsers on the HTTP port |
| `rpc` | `@trpc/server` (TypeScript only) | `@Router` classes with `@Query` and `@Mutation` functions in the tRPC wire format, so `@trpc/client` works unchanged; TypeScript types written from the Kotlin classes |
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

The documentation is published at **https://kest.rokenite.com**. `website/` is the documentation site: guides, a reference page for each package, and the gap list. It is a Next.js app with MDX pages and in-browser search. How to run it, how its pages are written, and how to add one are in [website/README.md](website/README.md).

## Adding a package

```
tools/new-package.sh rate-limit "Kest rate limiting" --module
```

That creates `packages/rate-limit/` with a build file, a `@Module` stub and a README. **Nothing else to edit**: `settings.gradle.kts` discovers every `packages/*/build.gradle.kts`, the root build gives it Kotlin, the `core` dependency, publishing and (if it applies KSP) the processor, and the BOM constrains it automatically. Its build file only lists what is special about it (third-party libraries).

If the package needs build-time code generation (ORM entity metadata, OpenAPI schemas...), add a `Contributor` to `packages/processor` and register it in `KestProcessor`. Contributors match annotations by name, so the processor never depends on the packages it serves.

## Releasing

Work moves through three branches, and each push does something different:

| Branch | What a push does |
|---|---|
| `main` | Integration. CI builds and tests every push and pull request. Nothing is published. |
| `dev` | The release workflow publishes a **prerelease** (`v1.0.0-dev.12`): packages to GitHub Packages, and a GitHub pre-release with the CLI attached. |
| `prod` | The release workflow publishes a **stable** version (`v2.8.0`), writes `CHANGELOG.md`, and creates the GitHub release with the CLI attached. |

Promote changes with merges: `main` → `dev` → `prod`. The version comes from the commit messages (see [CONTRIBUTING.md](CONTRIBUTING.md)). After a stable release, merge `prod` back into `dev` and `main` so the changelog comes with them. The rules live in `.releaserc.cjs` and `.github/workflows/release.yml`.

Where the artifacts are:

- **JitPack** (the default for generated projects): `https://jitpack.io/#jamie-codez/kest` builds a release tag when someone asks for it, using `jitpack.yml`. It needs no token and works while the repository is public. Coordinates are `com.github.jamie-codez.kest:<module>:v<version>`.
- **GitHub Packages** (Maven): every package and the BOM, under `io.kest.framework`. It returns an error to anonymous requests, so it needs a token with `read:packages`. `kest new --repo github` sets it up.
- **Maven Central**: not yet. It needs artifact signing, the Central Portal publishing flow and real javadocs (Dokka).
- **The `kest` CLI**: zip and tar on every GitHub release, plus `install.sh`.

Locally, `./gradlew publish` writes every package to `build/local-repo`, and `./gradlew publishToMavenLocal` writes to `~/.m2`.

All packages share one version (lockstep, like NestJS). The `version` in `gradle.properties` is a placeholder: the release sets it.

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

Pipes are general: implement `io.kest.http.Pipe` and register it with `usePipes(...)` to transform or reject any bound argument (body, `@PathParam`, `@QueryParam`, `@Header`).

## Status

The API may still change between minor versions, so pin an exact version and read the [changelog](CHANGELOG.md) before you upgrade.

Verification: 399 test functions in 129 test files, and every one of the 70 packages has a test source set. Tests that need a real database, broker or mail server skip themselves when that server is not running (the Redis tests run when Redis is up on localhost:6379). CI (`.github/workflows/ci.yml`) runs without most of those servers, so a green CI proves the build and the unit tests, not every integration. For the full suite, run `tools/test-infra.sh up all` and then `./gradlew build`. The last full run with every service up is recorded in [PROGRESS.md](PROGRESS.md): 168 tests, 0 failures.

Every package has unit tests of its own. The messaging transports (Kafka, MQTT, NATS, RabbitMQ, Redis) are tested end to end by the contract suite in `examples/microservices-tests`, which needs their brokers.

## Known gaps and roadmap

The missing, partial and unverified features are listed in [What is not built yet](website/content/reference/gaps.mdx), which is also on the docs site. The next items are in [PROGRESS.md](PROGRESS.md#next-up). Speed is measured in [docs/performance.md](docs/performance.md) and [docs/benchmarks.md](docs/benchmarks.md).
