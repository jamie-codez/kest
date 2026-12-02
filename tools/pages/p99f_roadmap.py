import os
from gen_pages_lib import *

# ---- Exception filters: add the built-in handler and the built-in exceptions (inserted once, before "Controller advice") ----
f = os.path.join(ROOT, "concepts/exception-filters.mdx")
body = open(f).read().split("---", 2)[2].replace(MARK, "").strip("\n")
if "## Built in: the default handler" not in body:
    builtin = '''## Built in: the default handler and the framework's exceptions

You do not have to write a filter to get good errors. Kest has a **built-in handler** (NestJS `BaseExceptionFilter`) that answers whenever no filter or advice does, and a family of exceptions to throw. Throw one from anywhere and the client gets the standard JSON:

```kotlin
@Get("/{id}") fun find(@Param id: String): Order = orders.find(id) ?: throw NotFoundException("order $id not found")
```

```json
{ "statusCode": 404, "message": "order 9 not found", "error": "Not Found" }
```

| Exception | Status | | Exception | Status |
|---|---|---|---|---|
| `BadRequestException` | 400 | | `UnprocessableEntityException` | 422 |
| `UnauthorizedException` | 401 | | `TooManyRequestsException` | 429 |
| `ForbiddenException` | 403 | | `InternalServerErrorException` | 500 |
| `NotFoundException` | 404 | | `NotImplementedException` | 501 |
| `MethodNotAllowedException` | 405 | | `BadGatewayException` | 502 |
| `NotAcceptableException` | 406 | | `ServiceUnavailableException` | 503 |
| `RequestTimeoutException` | 408 | | `GatewayTimeoutException` | 504 |
| `ConflictException` | 409 | | `HttpVersionNotSupportedException` | 505 |
| `GoneException` | 410 | | `ImATeapotException` | 418 |
| `PreconditionFailedException` | 412 | | `MisdirectedException` | 421 |
| `PayloadTooLargeException` | 413 | | `UnsupportedMediaTypeException` | 415 |

Each takes an optional message (`ForbiddenException("admins only")`). For any other status use `HttpException(status, message)`; give it a `details` list and `message` becomes an array (validation does this, one entry per failed rule). All of them are `open`, so you can build your own on top and keep the status:

```kotlin
class OrderNotFound(id: String) : NotFoundException("order $id not found")        // still a 404 with the standard body
```

What the built-in handler does with each kind of exception:

| Thrown | Answer |
|---|---|
| an `HttpException` (any of the above, validation, authentication) | its status and the standard body |
| an invalid page or sort request | `400` with the reason |
| anything else | **logged**, reported to every `ErrorReporter` ([Sentry](/docs/observability/error-monitoring)), and answered `500 Internal server error`: the real message is **never** sent to the client |

### Extend it

Subclass `BaseExceptionFilter` to add your own behaviour (auditing, a header, a metric) and still get the standard answers: do your part, then delegate with `super.catch`:

```kotlin
@Catch(global = true)                                              // every route
class AuditingFilter(private val audit: AuditLog) : BaseExceptionFilter() {
    override suspend fun catch(exception: Throwable, ctx: ExecutionContext): HttpResponse? {
        audit.record(ctx.request.path, exception)
        return super.catch(exception, ctx)                         // the standard JSON error, and reporting of unexpected errors
    }
}
```

Narrow it with `@Catch(SomeException::class)` and the standard handler still answers everything else. Override `respond(exception, request, extraHeaders)` instead to change only the **body** while keeping the logging and reporting.

'''
    body = body.replace("## Controller advice", builtin + "## Controller advice", 1)
page("concepts/exception-filters", "Exception filters", "Turn exceptions into responses, per route, per controller or for the whole application.", body)

# ---- Roadmap ----
page("reference/roadmap", "Roadmap", "What Kest can do today, and what comes next.", '''
Kest aims to be a framework you can build a production backend on, with the vocabulary of NestJS. This page says what is **built and tested**, what is **next**, and what is **not planned**. For the detailed list of limits see [What is not built yet](/docs/reference/gaps); for feature-by-feature mapping to NestJS see [Kest vs NestJS](/docs/reference/nestjs-comparison).

## Built

| Area | What you can use today |
|---|---|
| **Core** | modules, dependency injection checked at build time, scopes, custom and async providers, dynamic modules, lazy modules, `ForwardRef` and `forwardImports` for circular dependencies, lifecycle hooks, method decorators |
| **HTTP** | controllers, parameter binding, pipes, guards, interceptors, filters, built-in exceptions and `BaseExceptionFilter`, controller advice, versioning, sub-domain routing, router modules, sessions, cookies, CORS, CSRF, rate limiting, compression, uploads with size limits, streaming, server-sent events, HTTP/2, a reverse proxy for front ends |
| **Data** | PostgreSQL, MySQL and MongoDB through one ORM: relations, migrations, transactions, soft delete, pagination (page, slice, cursor), a typed query DSL, a unit of work, JSON and array columns |
| **API styles** | REST with an OpenAPI site and sandbox, GraphQL (schema-first and code-first, subscriptions, data loaders, directives, federation subgraph), WebSockets and Socket.IO with a Redis adapter, gRPC with a docs site |
| **Messaging** | microservices over TCP, Redis, NATS, MQTT, RabbitMQ and Kafka, queues, CQRS, events, scheduling |
| **Reliability** | circuit breakers, retries, bulkheads, idempotency keys, a transactional outbox, durable workflows, distributed locks, webhooks, health checks |
| **Security** | JWT, API keys, Basic auth, social login (Google, GitHub, Microsoft, Facebook, X, Apple), roles and guards, password hashing, AES encryption, security headers |
| **Observability** | metrics (Prometheus and OTLP), tracing, logs to Loki and OTLP, the LGTM stack and a Grafana dashboard, Sentry across every component, a live dashboard, alert rules, Devtools |
| **AI** | models (Anthropic and OpenAI-compatible), tools, agents, embeddings, an MCP server, test doubles |
| **Tooling** | the `kest` CLI (project, generators, tasks), a REPL, serverless (AWS Lambda), file storage (local and S3), mail, i18n, Commander for command-line programs |
| **Releases** | semantic versioning from Conventional Commits, packages on GitHub Packages, the CLI on GitHub releases |

## Next, in order

1. **Maven builds.** Build Kotlin and Java projects without Gradle (Scala, Groovy and Clojure already need no processor).
2. **Load testing.** Run the framework under load, publish honest numbers, and fix what they show.
3. **Publishing under `dev.rokenite.kest.framework`** with the code packages renamed to match. The repository is public. Packages are on JitPack (no token) and GitHub Packages (a token is needed to read them). Maven Central needs a verified group id and signed artifacts.

{/*
3. **Public repository**, then **publishing under `dev.rokenite.kest.framework`** with the code packages renamed to match. Today packages are on GitHub Packages, which needs a token to read; Maven Central needs a verified group id and signed artifacts.
*/}

Done recently: **Scala, Groovy and Clojure** applications (wired at start-up; the ORM and other processor-generated parts stay Kotlin and Java for now). See [JVM languages](/docs/getting-started/jvm-languages).

## Also on the list

- Table inheritance in the ORM; PostGIS verification.
- Socket.IO over HTTP long polling.
- Streaming responses for AI models and large uploads.
- Trace context carried through queues and message brokers.
- Checks against the real services: social-login providers, S3 and MinIO, the Anthropic and OpenAI APIs, an Apollo gateway, AWS Lambda.
- A published API reference (Dokka).

## Not planned

Prisma and Sequelize integrations (Kest has its own ORM), Cloudflare Workers (not the JVM), systemd socket activation (the JVM cannot adopt the descriptor), SWC (a TypeScript tool).

## How releases work

Work goes from `main` to `dev` to `prod`. Every push to `dev` publishes a prerelease (`v0.4.0-dev.1`), and every push to `prod` publishes a stable version (`v0.4.0`) with a changelog. Each release goes to GitHub Packages, with the `kest` CLI attached to a GitHub release. Commit messages follow [Conventional Commits](https://github.com/jamie-codez/kest/blob/main/CONTRIBUTING.md) (`feat:`, `fix:`...), and they decide the version number. JitPack can build any tag once the repository is public. See [Install](/docs/cli/install) to get the CLI.
''' + more(("What is not built yet", "reference/gaps"), ("Kest vs NestJS", "reference/nestjs-comparison"), ("Install the CLI", "cli/install")))
