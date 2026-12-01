# Kest progress

Last updated: 2026-12-02

## Build and tests

- `./gradlew build --rerun-tasks` passes from clean with every test service running: **168 tests, 0 failures, 2 skipped** (the optional official-Socket.IO-client test, which needs `npm install socket.io-client@4` by hand, and a MongoDB reachability check in `TransactionalTest` that skips intermittently in the full run and passes when run alone).
- Tests run against real PostgreSQL, MySQL, MongoDB (replica set), Redis, Memcached, NATS, RabbitMQ, MQTT (Mosquitto), Kafka, an SMTP server (Mailpit) and the Netty and JDK HTTP engines. `tools/test-infra.sh up all` starts them, `down` removes them. A test whose server is unreachable skips itself, so **check the skipped count**: with no Docker the suite is green but proves less.
- JDK 21 must be `JAVA_HOME`. The build uses KSP2.
- Two timing-sensitive tests (`@Interval`/`@Cron` counts, a pipeline test) have failed once each under heavy parallel load and passed on rerun; not fixed, only observed.

| Test module | Covers |
|---|---|
| `store-api` | ORM contract on 3 databases, relations, junction tables, cascades, orphan removal, lazy loading, `@Transactional`, generated SQL and MongoDB migrations, database health indicators, HTTP pipeline on 2 engines |
| `java-api` | a backend in Java: records, POJOs, guards, relations on Java classes |
| `parity` | config (YAML, JSON), async providers, `@Request`/`@Response`, validation groups and custom constraints, custom decorators, method aspects, password hashing, OAuth, `@NonBlocking` watchdog, testing helpers, cache stores (memory, Caffeine, file, layered, Redis, Memcached) |
| `microservices-tests` | one contract over six transports; gRPC (four call types, `grpcurl`, TLS, mutual TLS) |
| `platform-tests` | WebSockets, queues (repeat, cron, rate limit, priorities on Redis), stream sagas, views and templated mail, metrics, OpenTelemetry, GraphQL data loaders |
| `cli` | `kest new`, `kest generate`, module editing (and the generated project was built and run by hand) |

## Round: preview readiness (2026-12-02)

- **Release channels.** `prod` publishes stable versions, `dev` publishes prereleases (`v0.4.0-dev.1`), `main` is integration only. `.releaserc.cjs` replaces `.releaserc.json`; the changelog is written only on `prod`. `release.yml` runs on `prod` and `dev`; `ci.yml` runs on every other branch and on pull requests.
- **JitPack.** `jitpack.yml` builds under the group JitPack serves (`com.github.<user>`) and the tag as the version. Checked locally with `-Pgroup`/`-Pversion`. Not yet built by JitPack: that needs the repository to be public.
- **Docs site.** Fonts can be shipped with the theme (`sansFont`, `monoFont`), checked at startup: name, size and file signature. Reader features: a scroll-tracked "On this page", Previous and Next, Copy as Markdown on every guide and endpoint, the remembered code language, and reduced motion. The bundle is rebuilt and committed.
- **Unit tests.** Added for `core` (paging, cursors), `resilience` (the circuit breaker), `validation` (constraints), `cache`, `locks`, `idempotency` and `throttler`. The root build now gives every package the JUnit and kotlin-test dependencies.
- **Docs fixes.** The known-gaps list is one page now. The ORM's date columns and soft delete are built, and the stale copies were corrected.
- **SECURITY.md** added: private reporting, supported versions, scope and deployment notes (the API reference is public unless turned off).

## Latest round (after the 159-test run)

`@InjectRepository(Entity::class, "datasource")` with `Repository<T>` (SQL) and `MongoRepository<T>`; `@CreateDate`/`@UpdateDate`/`@DeleteDate` soft delete; `@Exclude`/`@Expose`/`@Transform`; `ModuleRef`-style `create`/`resolve`; broker restart recovery for Redis, MQTT and RabbitMQ (found and fixed by tests that restart the real brokers); `forRootAsync { config: ConfigService -> }` on the ORM, JWT, cache, queue, mailer, throttler, metrics and tracing modules, `getOrThrow`, typed `getAs`, `registerAs`; the NestJS-style coloured logger in `core` with start-up lines in the NestJS structure; Socket.IO v4 over the WebSocket transport on the existing gateways; GraphQL subscriptions (`graphql-transport-ws`). The docs and the site cover all of it. All of it is covered by the 168-test full run above. That run also exposed a Kafka bug (a new consumer group replayed old events, since fixed: new groups start at the end of a topic).

## What was added in the previous round

Config from YAML and JSON; async providers; `@Request`/`@Response` with `RawResponse`; validation groups, custom constraints and pipes; bcrypt and argon2id; OAuth with PKCE; a watchdog for `@NonBlocking`; custom parameter decorators, composite decorators and method aspects (`@Async`, `@Retry`); testing helpers; `@Column` options and `@Index`; generated SQL migrations by schema diffing, with revert; MongoDB migrations; junction tables for all three relation kinds; cascades for many-to-one and junction relations, orphan removal; relation filters across hops, databases and MongoDB; join fetch through join tables; Java cascade and lazy; `@Transactional` and the transaction managers; entity-to-datasource binding; Mustache, FreeMarker and Thymeleaf views with `@Render`; templated mail; database health indicators; metrics and OpenTelemetry tracing; queues with repeatable jobs, rate limits and Redis priorities; CQRS stream sagas; Caffeine, file, Memcached and layered caches with `@Cacheable`; gRPC TLS; GraphQL data loaders; the `kest` CLI; the docs site with 44 pages, a logo and collapsible navigation.

## Known gaps

The one list of what is missing, partial or unverified is [What is not built yet](website/content/reference/gaps.mdx), which is also on the docs site. It replaces the copies that used to live here and in the README. The ORM's created and updated date columns, soft delete (`@CreateDate`, `@UpdateDate`, `@DeleteDate`) and the `@Exclude`/`@Expose`/`@Transform` serialization annotations are built and tested. Table inheritance is not.

## Next up

1. Make the repository public, or accept the token: GitHub Packages and JitPack both need it (see the README, "Releasing").
2. Start the Docker services in CI so the integration tests run there instead of skipping.
3. Unit tests: every package has a test source set now. Several are thin (contract-only messaging types, config options); deepen them.
4. Failover and reconnection tests for Kafka, RabbitMQ and MQTT.
5. GraphQL code-first and federation; Socket.IO long polling.
6. Streaming replies on broker transports.
7. A comparison against other frameworks with the same benchmark harness.

## Round: typed config, own modules, reliability

- `ConfigService.get<T>` / `getOrThrow<T>` (also `Duration`, enums, `List<T>`, `Set<T>`, URI, Path, UUID...), `bind<T>(section)`, `ConfigModule.forFeature`, `ConditionalModule.registerWhen`, `override`, and `.env` precedence now follows NestJS (first file listed wins).
- `DynamicModule.create(Module::class) { imports(...); provide(...); exports(...); global = }` for modules you write yourself, with nested imports de-duplicated.
- New packages: `resilience`, `idempotency`, `locks`, `locks-redis`, `i18n`; docs pages `platform/reliability` and `platform/i18n`.
- Tests: `parity.CustomModuleTest` (6) and `plat.ReliabilityTest` (8, including Redis locks against the real server).
- Still missing from the NestJS list: transactional outbox, durable workflows, webhooks, MCP server, AI, observability SDK, lazy-loaded modules, REPL/devtools, other ORMs, GraphQL code-first and federation.

## Round: outbox, workflows, webhooks, MCP, lazy modules

- New packages `outbox`, `workflow`, `webhooks`, `mcp`; `Container.load` and `LazyModuleLoader` in core.
- Tests: `store.OutboxWorkflowTest` (5, Postgres and MySQL), `plat.WebhooksMcpTest` (3), `parity.LazyModuleTest` (2), all passing. A full clean `./gradlew build` has not been rerun since these were added.
- Still missing: AI module, observability SDK, REPL/devtools, other ORMs, GraphQL code-first and federation.

## Round: auth, validation, ORM columns, advice, gRPC docs, HTTP/2

- `@Resolver` is a stereotype (no `@Injectable`); `@Authenticated` on controllers and resolvers (class or method) with `Authenticator`s; GraphQL guards and error codes.
- Validation: 16 new string constraints; every constraint already took `message`.
- ORM: `select/insert/update` flags, `ColumnTransformer`, `simple-array`, `simple-json`, `json/jsonb` on a String or any value, `Point`/`Geometry`; upsert honours the flags.
- `@ControllerAdvice` / `@ExceptionHandler` / `@ResponseStatus`.
- `grpc-docs` package; `NettyHttpAdapter(http2 = true)`.
- Tests added: `plat.AuthenticatedTest` (2), `parity.StringValidatorsTest` (2), `store.ColumnFeaturesTest` (2, Postgres and MySQL), `plat.AdviceTest` (1), `ms.GrpcDocsTest` (2), `plat.Http2Test` (2).
- Not done: table inheritance (single-table and annotation inheritance from a base class), PostGIS verification, MongoDB support for the column flags, GraphQL code-first and federation, the AI module, observability SDK, REPL and devtools, other ORMs.

## Round: NestJS-shaped sidebar, fixes

- Docs sidebar now follows docs.nestjs.com (19 sections, 179 entries), generated from `tools/gen-sidebar.py`. Entries without a page of their own get a status page (built / partly built / not built yet / not applicable); three real migration guides were added (NestJS, Express, Fastify). Section headings are 20% larger and bold.
- Fixed: advice and `providers()` failed for token-registered providers; MCP JSON field order was unstable; the cron test counted runs since start-up.
- Test infrastructure: leaked connection pools made database tests skip or time out; the new tests close theirs and `tools/test-infra.sh` starts PostgreSQL and MySQL with 500 connections.
- Final clean build: **204 tests, 0 failures, 1 skipped** (the optional official Socket.IO client test).
- Tried and dropped: inheriting column annotations from a base class (KSP did not expose the base properties' annotations in this setup). Table inheritance remains not built.

## Round: pagination, GraphQL types and limits, error monitoring, production notes

- ORM pagination: `Page`, `Slice`, `PageRequest`, `Sort` (core); `findAll(pageable)`, `findPage`, `findSlice`, paged derived finders; stable ordering, validated sort, no wasted COUNT; `@Paged` for HTTP. Tested on PostgreSQL, MySQL, MongoDB.
- Resolvers listed under `controllers` like HTTP controllers; filters documented with `@Catch`; sidebar indent and page order follow the sidebar.
- GraphQL interfaces, unions, enums, ready-made and custom scalars; `maxDepth` / `maxComplexity` limits.
- Fixed a production defect: `TimeoutInterceptor` created a thread per request; it now uses one shared timer.
- `sentry` package and the `ErrorReporter` hook; docs: Error monitoring, Going to production.

## Round: the "soon" list

- GraphQL: code-first schema generation (`SdlGenerator`), custom directives, field middleware, plugins (graphql-java instrumentations), response extensions, and a federation subgraph (`_service`, `_entities`, `@ResolveReference`). Test: `plat.GraphQLExtrasTest` (3).
- `@Controller(host = ...)` with `@HostParam` (exact hosts beat patterns; a controller with no host is the fallback). Test: `plat.HostRoutingTest`.
- WebSocket: `WsAdapter` and the `websocket-redis` package (`RedisWsAdapter`); test with two instances and real Redis: `plat.WsRedisAdapterTest`.
- OpenAPI security schemes (`useDocs { security { ... } }`), `Devtools` (`useDevtools`, graph and route JSON), `Repl`, `McpTestClient`, CLI `build/start/dev/test/run` with `--project`, `useMetricsDashboard` and `ProductionRules`.
- New packages earlier in this round: `commander`, `serverless`, `storage`, `ai`, `grpc-docs`, `sentry`; the docs pages for them (and for Drizzle, MikroORM, the AI section, observability, devtools, recipes) are real pages now, not status stubs.
- Tests added: `plat.OpenApiSecurityTest`, `plat.DevtoolsTest`, `plat.ReplTest`, `plat.DashboardTest`, `CliTasksTest`, one MCP test client test.
- Not done: table inheritance, Socket.IO long polling, streaming (AI, uploads), real-provider checks (OAuth, S3, Anthropic, Lambda, Apollo), PostGIS, a Dokka API reference. Load testing is planned last.

## Round: observability, upload limits, code-first, Next.js, deep docs

- `@FormFile` / `@FormFiles` take `maxSize` (default 2 MB, `-1` for none); `FileSizeExceededException` is a `BadRequestException` so filters and `@ControllerAdvice` can shape the answer; Netty's default `maxBodyBytes` is now 10 MB.
- New package `lgtm`: `LokiLogSink`, `OtlpLogSink`, `OtlpMetricsExporter`, `LgtmModule` + `useLgtm`, `GrafanaDashboard`, `LgtmStack`. `MetricsRegistry.snapshot()`. Tested against real Loki, Prometheus (OTLP receiver), Tempo and Grafana (`tools/test-infra.sh up obs`): `plat.LgtmTest` (4).
- `ErrorHooks` in core; queue, schedule, events, microservices, GraphQL, WebSocket, outbox, workflow and CQRS report caught errors; `SentryReporter` listens, and `capture` takes `extra` and `user`. `plat.SentryComponentsTest`.
- GraphQL code-first: `@GqlType`, `@GqlField`, `@GqlIgnore`, `@GqlInterface`, `@GqlUnion` (sealed hierarchies), descriptions and deprecations; federation entity extension tested. `plat.GraphQLExtrasTest` (5).
- `HttpConfig.fallback` and `useReverseProxy` (Next.js and other front ends); static export served from `/` tested. `plat.ReverseProxyTest` (3).
- Docs rewritten at tutorial depth with diagrams: webhooks, resilience, idempotency, outbox, workflows, locks, health, metrics, OpenTelemetry, LGTM, error monitoring, observability pages, MCP, all GraphQL pages, Next.js. Generator order fix: pages p90+ run last.
- Still thin (not yet rewritten at this depth): most of the Introduction, Fundamentals, Application, Data, Security, HTTP, WebSocket, Microservices, CLI and OpenAPI pages.

## Round: docs depth, toolchain upgrade, repository and release

- Docs rewritten at tutorial depth for the Introduction, Fundamentals, Application, Security, HTTP, WebSocket, Microservices, CLI, OpenAPI, AI, MCP and FAQ sections; new pages: Install (CLI), Start with Gradle, JVM languages.
- Toolchain: Gradle 9.9.1, Kotlin 2.3.21, KSP 2.3.13 (Kotlin 2.0.21 could not generate POMs under Gradle 9). The processor now writes no declared result type for handlers whose inferred type cannot be written in source (new KSP reports them as error types).
- Publishing: POM metadata and a GitHub Packages repository (only when `GITHUB_TOKEN` is set), BOM included; `release` workflow with semantic-release (Conventional Commits), CLI zip/tar and `install.sh` attached to each GitHub release; `ci` workflow for pull requests.
- Not done: Maven Central (needs a verified namespace for `io.kest.framework` and signing); packages on GitHub Packages need a token even to read; 

## Plan (in order)

1. Load testing (last item of the framework plan, still deferred).
2. After the load test: support for Scala, Groovy and Clojure, and for Maven builds (requested by the user).

## Round: forwardRef, built-in exception handling, roadmap

- Circular dependencies, NestJS style: `ForwardRef<T>` constructor parameter (cycle allowed, `T` still checked, resolved on first use) and `@Module(forwardImports = [...])` for module cycles, next to `by inject()` and `Container.get`. Test: `parity.ForwardRefTest` (4).
- Built-in exception handling: open `BaseExceptionFilter` (the default handler; extend it and delegate with `super.catch`), the rest of the NestJS exception set, all exceptions `open`. Test: `plat.BuiltinExceptionsTest` (2).
- CI robustness: lazy-relation detection hardened against intermittent KSP type resolution; two flaky tests made deterministic (saga log, workflow parking).
- Website: Roadmap page (linked from the header and the landing page), landing page features refreshed, Exception filters page documents the built-in handler.

## Round: Scala, Groovy and Clojure

- New `reflect` package: `DescriptorResolver` SPI in core (`Kest.descriptorOf` falls back to it); reads `@Module`, `@Injectable`, `@Controller`, route verbs, parameter binders, guards/interceptors/filters/pipes/versions and composite decorators by reflection; `ReflectiveValidator` (constraint annotations without generated validators); `RuntimeBinding` (type-driven param/query/header/cookie/body binding in http-server); `ModuleBuilder` for code-built modules. All Kest annotations are now `RUNTIME` retention.
- New `clojure` package: `kest.core` namespace (`module`, `run`, `get`, `path`, `query`, `header`, `body-as`).
- JSON: Jackson codec registers modules found on the classpath (jackson-module-scala).
- Tests, all over real HTTP: `reflect` ReflectiveAppTest, `examples/scala-api`, `examples/groovy-api`, `packages/clojure`.
- Not done: ORM, GraphQL, WebSocket and microservice handlers on the reflective path (they need generated code); Scala/Groovy guards, interceptors and filters are covered by the shared reader but not tested per language.

## Round: landing page and @Value

- Landing page shows the same application in Kotlin, Java, Groovy, Scala and Clojure, highlighted at build time with shiki (light and dark).
- `@Value("key", default = "...")` on constructor parameters: typed configuration injection (processor-generated for Kotlin and Java, read at start-up for Scala and Groovy). Tests: `parity.ValueInjectionTest` (2), `reflect` ReflectiveValueTest (1). `@Injectable` was already usable without parentheses; documented.
- Not done: class-level binding such as `@ConfigProperties("prefix")` (use `registerAs` or `config.bind<T>()`).

## Plan (set by the user, in this order)

1. ~~Support for Scala, Groovy and Clojure.~~ Done.
2. Maven builds.
3. Load testing.
4. Make the repository public.
5. Publish under the group `dev.rokenite.kest.framework`, and rename the code packages to match.
