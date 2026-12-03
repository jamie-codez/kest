# Kest vs NestJS

Honest status of every NestJS feature, following the structure of docs.nestjs.com. **Done** = implemented and covered by a test that runs against the real thing. **Partial** = works, with a stated gap. **Missing** = not built.
Test modules: `examples/store-api`, `java-api`, `parity`, `microservices-tests`, `platform-tests`, and `packages/cli`. Start the servers they need with `tools/test-infra.sh up all`.

## Overview

| NestJS | Kest | Status |
|---|---|---|
| Controllers, routing, `@Get/@Post/...` | same names; routes compiled into a segment trie, checked at build time | Done |
| `@Param`, `@Query`, `@Body`, `@Headers`, `@Ip`, `@Session`, `@HostParam` | `@Param`, `@Query`, `@Body`, `@Header`, `@Cookie`, `@Ip`, `Session`, `@HostParam`; whole-object `@Query dto`, `@Body("field")` | Partial (no all-headers map) |
| `@Req()`, `@Res()`, `@Res({ passthrough: true })` | `@Request`, `@Response`, `@Response(passthrough = true)` with `RawResponse` | Done |
| `@HttpCode`, `@Header`, `@Redirect` | `@HttpCode`, `@SetHeader`, `@Redirect` | Done |
| Providers, constructor injection | `@Injectable`, checked at build time | Done |
| Modules, `imports`/`exports`, global modules | `@Module`, `global = true` | Done (one provider per type across the app, not per module) |
| Middleware | `Middleware`, `useMiddleware(forRoutes, exclude)` | Done |
| Exception filters, `@Catch`, `@UseFilters`, `BaseExceptionFilter`, built-in HTTP exceptions | `ExceptionFilter`, `@Catch`, `@UseFilters`, open `BaseExceptionFilter` (extend and `super.catch`), the full NestJS exception set (`NotAcceptable`, `RequestTimeout`, `PreconditionFailed`, `ImATeapot`, `NotImplemented`, `BadGateway`, `GatewayTimeout`, `HttpVersionNotSupported`...) | Done |
| Pipes: `ValidationPipe`, `Parse*Pipe`, `DefaultValuePipe`, custom | typed binding, `@Query(defaultValue)`, `ValidationPipe`, `Pipe`, `@UsePipes` | Done |
| Guards, `@UseGuards`, roles | `Guard`, `@UseGuards`, `@Role`/`@Roles` | Done |
| Interceptors | `Interceptor`, `@UseInterceptors`; logging, timeout, cache | Done |
| Custom route decorators, `applyDecorators`, `SetMetadata` + `Reflector` | `@Guarded`, `@Intercepted`, `@Metadata`, composite annotations, `@ParamDecorator`, `@MethodAspect` (`@Async`, `@Retry`, `@Cacheable`, `@Timed`, `@Traced`, your own) | Done (method aspects need `open` classes) |

## Fundamentals

| NestJS | Kest | Status |
|---|---|---|
| Custom providers: `useValue`, `useFactory`, `useExisting`, `useClass` | `override<T>()`, `provide<T> { }`, `alias<A, B>()`, `@Injectable(binds)` | Done |
| Injection tokens, `@Inject()` | `Token<T>`, `@Inject("name")` | Done |
| Async providers | `provideAsync { future }`, `provideSuspend { }` with a timeout | Done |
| Dynamic modules (`forRoot`, `register`, `forFeature`, your own modules that import others) | `DynamicModule`, `DynamicModule.create(Module::class) { imports(...); provide(...); exports(...); global = }`, `forRoot { }` / `register { }`, `ConfigModule.forFeature` | Done (`exports` and `global` are recorded, not enforced: every provider is visible everywhere) |
| Injection scopes | `SINGLETON`, `TRANSIENT`, `REQUEST` with bubbling | Partial (request scope for HTTP only; guards and interceptors stay singletons) |
| Circular dependencies, `forwardRef` | `ForwardRef<T>`, `by inject()`, `forwardImports`, `imports(forwardRef { ... })` in dynamic modules | Done |
| Module reference (`ModuleRef.get/resolve/create`) | `Container`: `get`, `resolve`, `create` | Done |
| Lazy-loading modules | `LazyModuleLoader`, `Container.load(...)` | Partial (services only: routes and startup-read handlers are not added later) |
| `forwardRef` (providers and modules), `ModuleRef` | `ForwardRef<T>` constructor parameter, `by inject()`, `@Module(forwardImports = [...])`, `Container.get` | Done |
| Router module, sub-domain routing | `routeModule(Module::class, "/path")`; `@Controller(host = ":tenant.example.com")` + `@HostParam` | Done |
| AsyncLocalStorage | `RequestContext` / `useRequestContext` | Done |
| Execution context, `ArgumentsHost` | `ExecutionContext` with annotations of handler and controller | Partial (HTTP-centred; guards on other transports get the message as an HTTP-like request) |
| Lifecycle events (five hooks) | same names | Done |
| Discovery service | `methodsWith<A>()`, `classesWith<A>()` | Done |
| Platform agnosticism | `HttpAdapter` SPI: Netty (default), JDK | Done |
| Testing: `Test.createTestingModule`, `overrideProvider`, `overrideGuard`, e2e | `Testing.createModule`, `overrideProvider/Guard/Interceptor/Pipe/Filter/Middleware`, `TestServer` | Done |
| Standalone applications | `Kest.create<AppModule>()`; the `worker` template | Done |
| `Logger` | `Logger("Ctx")`, pluggable `LogSink` | Done |

## Techniques

| NestJS | Kest | Status |
|---|---|---|
| Configuration (`.env`, schema validation, namespaces, `registerAs`, `forRootAsync` with `ConfigService`) | `config`: env, `.env`, `.properties`, YAML, JSON, loaders, `validate`, typed `get<T>` / `getOrThrow<T>` (numbers, booleans, durations, enums, lists, URIs...), `bind<T>(section)`, `registerAs`, `forFeature`, `ConditionalModule.registerWhen`, `override`; `forRootAsync { config: ConfigService -> }` on the ORM, JWT, cache, queue, mailer, throttler, metrics and tracing modules | Done |
| Database: TypeORM, `@InjectRepository` | `orm`: `@InjectRepository(Entity::class, "ds")` with `Repository<T>` (SQL) and `MongoRepository<T>`, entities, `@CreateDate`/`@UpdateDate`/soft delete, `@Column` options, `@Index`, derived queries, relations (foreign keys and junction tables), cascades, orphan removal, lazy loading, join fetch, `@Transactional`, generated migrations | Done on PostgreSQL, MySQL, MongoDB |
| Pagination (`nestjs-paginate`, TypeORM `skip/take`) | `Page`, `Slice`, `PageRequest`, `Sort`; `findAll(pageable)`, derived finders with a `Pageable`, `@Paged` HTTP binding | Done (offset paging; no cursor paging) |
| Mongo (Mongoose) | `orm-mongo` shares the entity model; MongoDB migrations (indexes, collections) | Partial (no schemas or middleware) |
| Drizzle, MikroORM | typed query DSL (`query`, `queryPage`, `eq/gt/like/within`...), `UnitOfWork` (persist, remove, flush in one transaction, identity map) | Done (no joins in the DSL, no automatic change detection) |
| Sequelize, Prisma | | N/A (Kest has its own ORM) |
| Validation | `validation`: constraints, **groups**, **custom constraints**, `@Valid` | Done |
| Caching | `cache`: service, interceptor, `@Cacheable`/`@CachePut`/`@CacheEvict`; memory, Caffeine, file, Redis, Memcached, layered | Done |
| Serialization (`class-transformer`, `ClassSerializerInterceptor`) | `@Exclude`, `@Expose` (name, groups), `@Transform`, `@SerializeGroups`, `ClassSerializerInterceptor` | Done (Jackson codec) |
| Versioning | `enableVersioning` URI, header, media type | Done |
| Task scheduling | `schedule`: `@Cron`, `@Interval`, `@Timeout`, registry | Done |
| Queues (BullMQ) | `queue`, `queue-redis`: delays, retries, priorities (also in Redis), **repeatable and cron jobs**, **rate limiter** | Partial (no flows or job dependencies, no pause) |
| Logging | `Logger` in `core`: NestJS layout, colour per level, `Logging.configure`, JSON mode, `overrideLogger`, start-up lines in the NestJS structure | Done (no request logging beyond `LoggingInterceptor`) |
| Cookies, Session | `@Cookie`, `ResponseCookie`, `useSession` (memory or Redis) | Done |
| Events | `event-emitter`: `@OnEvent`, wildcards, priority | Done |
| Compression, Helmet, CORS, CSRF | `useCompression`, `useSecurityHeaders`, `enableCors`, `useCsrf` | Done |
| File upload, streaming files, SSE | `@FormFile`, `StreamableFile`, `SseStream` | Done (uploads held in memory) |
| HTTP module | `http-client` with timeouts, retries, interceptors | Done |
| MVC and template engines | `views`: `@Render`, `View`; Mustache built in, FreeMarker, Thymeleaf | Done |
| Performance (Fastify) | Netty engine; `@NonBlocking` with a watchdog | Done |
| Task: Server-Sent Events | `SseStream` | Done |
| Mailer | `mailer` with Mustache, FreeMarker or Thymeleaf templates | Done |

| Resilience: circuit breaker, bulkhead, timeout, fallback, retry with jitter | `resilience`: `@CircuitBreaker`, `@Bulkhead`, `@TimeLimit`, `@Fallback`, `@RetryWith` | Done (state per process) |
| Idempotency keys | `idempotency`: `Idempotency-Key` middleware, replay, 409 in flight, 422 on a changed request | Done (in-memory store; bring your own for several instances) |
| Distributed locks | `locks`, `locks-redis`: `LockService`, `@Locked`, leases, renewal, token-checked release | Done (single Redis node, no Redlock) |
| Internationalization | `i18n`: JSON, YAML, properties bundles, plurals, `Accept-Language`, `Content-Language` | Done (no decorator or pipe integration yet, no ICU select/date formats) |
| Transactional outbox | `outbox`: same-transaction publish, relay, backoff, dead letters, multi-relay | Done (SQL only) |
| Durable workflows | `workflow`: persisted steps, sleeps, events, resume after restart | Done (SQL or memory; no versioning of running workflows) |
| Webhooks | `webhooks`: signed delivery with retries, incoming verification (Standard, GitHub, Stripe) | Done |
| MCP server | `mcp`: tools, resources, prompts over HTTP | Partial (no stdio, streaming, templates or OAuth) |
| AI module | `ai`: `AnthropicModel`, `OpenAiCompatibleModel`, `@AiTool`, `Agent`, embeddings, `KnowledgeBase`, `FakeChatModel` | Partial (no streaming; fake servers only, not the live APIs) |
| Observability: dashboard, production rules, SDK | `useMetricsDashboard`, `ProductionRules`, Sentry reporter, OpenTelemetry | Partial (no hosted vendor tested) |
| File storage | `storage`: `LocalStorage`, `InMemoryStorage`, `S3Storage` (SigV4, signed URLs) | Partial (whole files in memory; S3 not run against a real server) |

| Exception filters / controller advice | `ExceptionFilter` with `@Catch(types, global = true)` and `@UseFilters` (handler, controller, global), plus `@ControllerAdvice` with `@ExceptionHandler` and `@ResponseStatus` | Done |
| Validation messages and string validators | `message` on every constraint; `@Pattern`, `@MinLength`, `@MaxLength`, `@Phone`, `@IpAddress`, `@Address`, `@Hostname`, `@Slug`, `@CreditCard`, `@StrongPassword` and more | Done |
| tRPC-style docs for gRPC | `grpc-docs`: reference site and sandbox from `.proto` files | Done (bidirectional streams are documented, not callable) |
| TypeORM column options: `select/insert/update: false`, transformers, `simple-array`, `simple-json`, `json/jsonb`, spatial | `@Column(...)`, `ColumnTransformer`, `Point`, `Geometry` | Partial (SQL only; spatial tested on MySQL, PostGIS untested) |
| TypeORM table inheritance (single-table, concrete) | | Missing |
| Column transformers, simple-array/json, spatial, select/insert/update flags | `@Column` options, `ColumnTransformer`, `Point`/`Geometry` | Partial (PostgreSQL and MySQL; not MongoDB; no PostGIS test) |
| Pagination | `Page`, `Slice`, `CursorPage`, `@Paged`, paged derived finders | Done (PostgreSQL, MySQL, MongoDB) |

## Security

| NestJS | Kest | Status |
|---|---|---|
| Authentication, `@nestjs/jwt` | `security`: `JwtService` (HS256/384/512, RS256), `JwtAuthGuard`, `@Public`, API-key and Basic strategies | Done |
| OAuth and social login | `OAuth2Provider`: authorization code with PKCE; Google, GitHub, Microsoft, any OIDC provider | Partial (tested against a local provider, not the real ones; no SAML, no LDAP) |
| Authorization (roles, claims, policies) | `@Authenticated` on a class or method, `@Public`, `@Role`, `@Roles`, custom guards, `Authenticator`s (JWT, API key, Basic) | Partial (no CASL-style policy engine) |
| Encryption and hashing | `PasswordHasher`: PBKDF2, bcrypt, argon2id | Done (bcrypt and argon2id need Bouncy Castle on the classpath) |
| Rate limiting | `throttler`, `throttler-redis` | Done |

## GraphQL, WebSockets, microservices

| NestJS | Kest | Status |
|---|---|---|
| GraphQL schema-first, resolvers, `@ResolveField` | `graphql`: `@Resolver` alone (no `@Injectable`), `@Authenticated` / `@Roles` / guards per class or method, clean error codes | Done |
| GraphQL dataloader | `@BatchLoader` with `DataLoader` parameters | Done |
| GraphQL subscriptions | `@Subscription` with `Publisher`, `graphql-transport-ws`, `Topics` | Done (in-process topics) |
| GraphQL interfaces, unions, enums, scalars, depth and complexity limits | schema-first: concrete type by class name or `__typename`; `DateTime`, `Date`, `Long`, `BigDecimal`, `UUID`, `JSON` ready-made, `scalar(...)` for your own; `maxDepth`, `maxComplexity` | Done |
| GraphQL code-first, directives, field middleware, plugins, extensions, federation | `SdlGenerator` (schema from resolvers, with `@GqlType`, `@GqlField`, `@GqlIgnore`, `@GqlInterface`, `@GqlUnion`), `directive(...)`, `middleware { }`, `plugin(...)`, `responseExtensions`, `federation = true` with `@ResolveReference` | Partial (subgraph side only, no real Apollo gateway test; no field renaming or argument descriptions in code-first) |
| Next.js, front-end hosting | `useReverseProxy(url)` (Kest in front of a front-end server), `serveStatic("/", "out")` for a static export | Partial (buffered; WebSockets not proxied; not run against a real `next start`) |
| OpenTelemetry metrics and logs, LGTM stack | `lgtm`: `OtlpMetricsExporter`, `OtlpLogSink`, `LokiLogSink`, `LgtmModule`, `GrafanaDashboard`, `LgtmStack` | Done (verified against real Loki, Prometheus, Tempo, Grafana) |
| Error reporting from every component | `ErrorHooks` + `SentryModule` (queue, schedule, events, microservices, GraphQL, WebSocket, outbox, workflow, CQRS) | Done (GraphQL and manual capture tested end to end; the other sites share the same hook) |
| File upload size limit | `@FormFile(maxSize)` default 2 MB, `FileSizeExceededException` | Done |
| WebSocket gateways, rooms, guards and pipes on messages | `websocket` (Netty) | Partial (plain WebSocket; rooms per instance) |
| Socket.IO adapter | the same gateways answer Socket.IO v4 (namespaces, acks, rooms) over the WebSocket transport | Partial (no long polling, no binary) |
| Redis adapter (multi-instance broadcast) | `websocket-redis`: `RedisWsAdapter` | Done (at most once; tested with two instances and real Redis) |
| Microservices: TCP, Redis, NATS, MQTT, RabbitMQ, Kafka | `microservices` and one package per broker, same handler model | Partial (single reply per request; single-broker restarts tested, cluster failover not; NestJS interop untested) |
| gRPC | `microservices-grpc`: four call types, metadata, guards, **TLS and mutual TLS** | Partial (no reflection or health service; Wire version pinned) |
| Hybrid applications | `http` plus `microservice(...)` on one container | Done |

## Recipes and tooling

| NestJS | Kest | Status |
|---|---|---|
| CQRS: buses, aggregates, events | `cqrs` | Done |
| CQRS sagas as RxJS streams | `@Saga fun f(events: Stream<Any>): Stream<*>` with `ofType`, `delay`, `debounce`, `buffer`, `merge`... | Partial (a small push stream, not RxJS) |
| OpenAPI (Swagger) | `api-docs`: annotations, reference site with sandbox, OpenAPI 3 export | Done |
| Health checks (Terminus) | `health`, `health-orm` (PostgreSQL, MySQL, MongoDB indicators) | Done |
| Error monitoring (Sentry) | `sentry`: `SentryReporter`, any `ErrorReporter` provider; credentials redacted, bounded background queue | Done (HTTP errors only; no breadcrumbs or performance data) |
| OpenTelemetry, metrics | `opentelemetry` (tracing over OTLP), `metrics` (Prometheus) | Partial (no OTel metrics or logs, no ORM or messaging spans) |
| Nest CLI: `new`, `generate`, library | `kest new`, `kest generate` (19 schematics), `library`, Gradle tasks | Partial (no `build`/`start --watch`, no monorepo `app` mode) |
| REPL, Devtools | `Repl(container).run()`; `useDevtools { }` (module graph, routes, token) and `Devtools.graphJson` for CI | Partial (no provider-to-provider edges) |
| HTTP/2, raw HTTPS | Netty TLS; `NettyHttpAdapter(http2 = true)`: h2c and ALPN | Partial (Netty only; WebSocket and SSE stay on HTTP/1.1; no server push) |
| Sentry, Nest Commander | `sentry` (`SentryModule`, `ErrorReporter`), `commander` (`@Command`, `runCommand`) | Done |
| Prisma | | N/A |
| Serverless | `ServerlessHttp` (API Gateway v1/v2, function URLs) | Partial (no streaming; not deployed to a real Lambda) |
| CLI scripts, workspaces, hot reload | `kest build/start/dev/test/run`, `--project`, `./gradlew -t run` | Done (no in-process reload) |
| OpenAPI security schemes | `useDocs { security { bearer(); apiKey(...); oauth2(...) } }` | Done |

## Beyond NestJS

- Compile-time module graph and route, validator and ORM generation (KSP): wiring mistakes fail the build; no runtime reflection on the Kotlin and Java path.
- Handlers run on virtual threads in parallel, jobs and messages likewise; one process can use every core, and processes can still be added. See the concurrency page.
- Java support: records, plain classes and Java annotations as entities, DTOs, controllers and guards (`examples/java-api`).
- One generated entity mapper serves SQL and MongoDB; several databases in one app; atomic writes, `@Version`, `@Unique`.
- A watchdog that catches `@NonBlocking` handlers that block.
- Scala, Groovy and Clojure applications, wired at start-up by the `reflect` and `clojure` packages (HTTP, validation, guards, pipes and the rest of the core; not the ORM or other processor-generated parts).
