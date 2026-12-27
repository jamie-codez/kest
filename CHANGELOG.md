## [2.8.0](https://github.com/jamie-codez/kest/compare/v2.7.0...v2.8.0) (2026-12-27)

### Features

* **examples:** add a notifications system over NATS and server-sent events ([9aa9b18](https://github.com/jamie-codez/kest/commit/9aa9b189244df62cc0d50ea88c1bfa3d52b9aca1))
* **examples:** guard the notifications services and order the stream ([89d6685](https://github.com/jamie-codez/kest/commit/89d668543307d1725d676824dd438ff74030e8c6))

### Bug Fixes

* **examples:** give the broker's credentials as separate settings ([b30b805](https://github.com/jamie-codez/kest/commit/b30b80512c4c09c8c564ee0ea66e423d0bb19da4))
* **examples:** record each event once, verify signatures, refuse slash topics ([9a227a4](https://github.com/jamie-codez/kest/commit/9a227a4ffff9f54a37d43c30ca0a931964313aaa))
* **examples:** reject dot topics, require broker credentials ([a899f44](https://github.com/jamie-codez/kest/commit/a899f44142c6d67b1dd97b97dd2e2db6cbbaa154))
* **graphql:** declare java-dataloader, which the public API exposes ([a6ff3f0](https://github.com/jamie-codez/kest/commit/a6ff3f04412d675b6c5b8cb1fa4c59530699f0f8))
* **http:** end an SSE data line at a bare carriage return ([b024246](https://github.com/jamie-codez/kest/commit/b0242465f8ca5c1173bb352bee8eab911443c29b))
* **microservices-nats:** drain queued publishes on close ([505f5cb](https://github.com/jamie-codez/kest/commit/505f5cbefa8756eefaffc52447c18fb8a2cec5cd))
* **microservices-nats:** drain queued publishes on close ([88f2302](https://github.com/jamie-codez/kest/commit/88f2302963f84a0d1d1563a047b0b80bc53a9a21))
* **microservices-nats:** one shutdown budget, and credentials outside the URL ([aa3173b](https://github.com/jamie-codez/kest/commit/aa3173ba51ddd5f9cec3c8c4d6c9b4010adfd7b9))
* **microservices-nats:** stop flushing on every publish ([50f9791](https://github.com/jamie-codez/kest/commit/50f979102e4981700f1634a7ee1ace699966f678))
* **processor:** defer a module whose handler parameter type is unresolved ([1f48462](https://github.com/jamie-codez/kest/commit/1f48462f34b0397bc653202f01d674e245ad3c86))
* **tools:** keep the notifications recipe in the sidebar, and check full version pins ([bd59cdd](https://github.com/jamie-codez/kest/commit/bd59cdd64ac8a61585fde0aeb64bb1b45008df10))

## [2.7.0](https://github.com/jamie-codez/kest/compare/v2.6.0...v2.7.0) (2026-12-27)

### Features

* **http:** add the @Sse decorator for server-sent events routes ([965ae50](https://github.com/jamie-codez/kest/commit/965ae50907a7d36e01ba056abc9d86b96fac9c80))
* **website:** highlight a folded sidebar section that holds the current page ([abb6182](https://github.com/jamie-codez/kest/commit/abb6182b8cc1ce7c3ab93d45eaf3f5c06c0830f3))

### Bug Fixes

* **api-docs:** document streaming routes with the media type they send ([b523a1c](https://github.com/jamie-codez/kest/commit/b523a1cde8e8308006d855b0e41bf4b16706155d))
* **http:** keep RouteDef's signature and run @Sse streams off the I/O thread ([376e08d](https://github.com/jamie-codez/kest/commit/376e08de1a7e1b91b3dd6bd552d38426f58e2efb))
* use an identity column in the shared module orders table, which PostgreSQL accepts ([87b2e7d](https://github.com/jamie-codez/kest/commit/87b2e7d22fceb0e314b30b0d32054132eb489103))

## [2.6.0](https://github.com/jamie-codez/kest/compare/v2.5.0...v2.6.0) (2026-12-26)

### Features

* build Kest apps to GraalVM native executables ([c943f0f](https://github.com/jamie-codez/kest/commit/c943f0faba3cac7787c97bcf4bdd2ea99f57b468))

### Bug Fixes

* **native:** register Page, annotation helpers and runtime collections; gate older pins ([db6afb2](https://github.com/jamie-codez/kest/commit/db6afb24ad484cc6b9576ace2263c1ff7bc29a26))
* **native:** scan getter and method annotations; trust a --local checkout's native support ([0c57558](https://github.com/jamie-codez/kest/commit/0c57558a8cadd51af316a2b01281234ee7f8145f))

## [2.5.0](https://github.com/jamie-codez/kest/compare/v2.4.0...v2.5.0) (2026-12-25)

### Features

* **cli:** generate a jlinkRuntime task for a slim Java runtime ([08633dd](https://github.com/jamie-codez/kest/commit/08633ddd8c46d8bb8dde1bbaba874b25da1f6a83))

### Bug Fixes

* **cli:** include java.naming in the jlink runtime for SQL projects ([e6218fe](https://github.com/jamie-codez/kest/commit/e6218fecd5466f5e3d55be756058aad085130016))
* **cli:** strip only Java debug attributes in the jlink runtime ([a67f1e9](https://github.com/jamie-codez/kest/commit/a67f1e9644e3b1aaecced2f232255fd147fb19b0))

## [2.4.0](https://github.com/jamie-codez/kest/compare/v2.3.0...v2.4.0) (2026-12-23)

### Features

* credit the creator in the header and the homepage footer ([e383ba9](https://github.com/jamie-codez/kest/commit/e383ba9fae42ad186bca93c8b69ae908972b25ec))
* log why the application stopped, bound the shutdown, and stop the HTTP server first ([cb04b56](https://github.com/jamie-codez/kest/commit/cb04b56ac56ba5ceb2911b61cae10275561901da))

### Bug Fixes

* a main-thread failure exits with status 1, and a blocked log cannot hold shutdown past its deadline ([d187422](https://github.com/jamie-codez/kest/commit/d187422cf52297caaef40108b8b02536a5279897))
* a response that closes the connection ends its pipelined queue ([934c06f](https://github.com/jamie-codez/kest/commit/934c06fdfea6ec45bdda927cf4eb98809952038c))
* a shutdown deadline of zero, negative, NaN or under 1 ms falls back to 8 s ([1b48232](https://github.com/jamie-codez/kest/commit/1b48232504aeb6d3279b86a9b8fd7f5dc73716b8))
* an aborted stream is a truncated body, and every protocol reply is drained ([3550a38](https://github.com/jamie-codez/kest/commit/3550a384af8a94d77453978451d1e88510277d2e))
* drain counts refused requests, holds Netty responses until written, and cancels JDK streams ([59e9b9f](https://github.com/jamie-codez/kest/commit/59e9b9f14b3f1dc61b9bf57ec86dd499e80c6a25))
* Netty releases its groups when bind fails, and a malformed URL is a counted 400 ([c2f8f0d](https://github.com/jamie-codez/kest/commit/c2f8f0ddfadcfde46f5bbf4049f2db1478242331))
* Netty stop cancels request and stream threads past the drain deadline, with a bounded wait ([9c4031c](https://github.com/jamie-codez/kest/commit/9c4031ca862acc76792600bef406056ba742180c))
* run the stopping hooks without the container lock ([c119736](https://github.com/jamie-codez/kest/commit/c1197361ae229aa16b349843bdc5f454660614c2))
* stop answers requests in flight before it closes client connections ([fc2a1d1](https://github.com/jamie-codez/kest/commit/fc2a1d1812d690006345c49714c1e7b7fc7a67a6))
* the shutdown deadline runs on a platform thread, so a pinned log sink cannot stall it ([d35359e](https://github.com/jamie-codez/kest/commit/d35359ea308137f55c0e3555bcd4b35890f388ef))
* the Vert.x constructor keeps its published signatures ([c7faddc](https://github.com/jamie-codez/kest/commit/c7faddced9d3f11af56fb7714b848d10dd6dfa5c))
* Vert.x stop drains requests in flight, then cancels what remains ([73cdead](https://github.com/jamie-codez/kest/commit/73cdead525d681ea5a696281f733e293ab8070ce))

## [2.3.0](https://github.com/jamie-codez/kest/compare/v2.2.1...v2.3.0) (2026-12-23)

### Features

* log requests and read PORT from config in generated projects ([4908f60](https://github.com/jamie-codez/kest/commit/4908f607a7d1978b5fadf33551fa30b75fc302fd))
* select columns and sort by property references ([43b08f7](https://github.com/jamie-codez/kest/commit/43b08f79290654109ede794cb64198cfb8defea4))

### Bug Fixes

* a generated project owns its request log, so it is safe on any release ([81a7e67](https://github.com/jamie-codez/kest/commit/81a7e67b210fb1d2b0ed5a7a28c7843dd5c5cb69))
* escape C1 controls and Unicode line separators in logged request paths ([1c1a0bf](https://github.com/jamie-codez/kest/commit/1c1a0bfcf5be3e79355de3d90106a5f5a5a20f74))
* escape control characters in logged request paths, reject a malformed PORT ([a6139e0](https://github.com/jamie-codez/kest/commit/a6139e03753ec7baebb099650248bc619e869aa9))
* generate the request log only for releases that escape logged paths ([67f9335](https://github.com/jamie-codez/kest/commit/67f933599f804204555e75cd7871fd1990aa70bb))
* keep the request log off for a Maven --local project pinned to a release ([74007bb](https://github.com/jamie-codez/kest/commit/74007bb8c892f6f73dc837c1274470c0468c9ef1))
* link the author site over HTTPS ([fc1ddf3](https://github.com/jamie-codez/kest/commit/fc1ddf3ded233de54f6d02a70a9df77526473dd0))

## [2.2.1](https://github.com/jamie-codez/kest/compare/v2.2.0...v2.2.1) (2026-12-22)

### Bug Fixes

* **build:** the javadoc jar copies Dokka's output once ([8e902f0](https://github.com/jamie-codez/kest/commit/8e902f0fdeb3ee74ca63f494619fe0155c6ecc82))
* **schedule:** arm each cron fire from its own boundary ([e7e7611](https://github.com/jamie-codez/kest/commit/e7e7611e17c38a43b1380b361bebca74273d29fa))

## [2.2.0](https://github.com/jamie-codez/kest/compare/v2.1.0...v2.2.0) (2026-12-15)

### Features

* **cli:** default kest new to JitPack, GitHub Packages with --repo github ([4bb287b](https://github.com/jamie-codez/kest/commit/4bb287bcd15c544bab5a4b900111598818a3447f))

### Bug Fixes

* **build:** JitPack BOM, Maven descriptor, --local and libraries ([5026431](https://github.com/jamie-codez/kest/commit/5026431a7d47b8dc944d93d70d3c73983e6ea1fb))
* **cli:** a library reuses the application's BOM coordinate as written ([8c93c8f](https://github.com/jamie-codez/kest/commit/8c93c8f68e8dc2273a9ef4e10f7893f11ecb69dd))
* **cli:** keep a local publish's version as published ([bb1a396](https://github.com/jamie-codez/kest/commit/bb1a396624b6598a9034f7e26ce4860078dd33b0))
* **cli:** reject --local with another source, and read a tag as its release ([0703fb2](https://github.com/jamie-codez/kest/commit/0703fb2912d3d9f6414c4592f09d8617aa59b311))
* **cli:** resolve a local publish from mavenLocal, not JitPack ([f618316](https://github.com/jamie-codez/kest/commit/f6183164b9509e06b21bd62a466aafb6ef359823))

## [2.1.0](https://github.com/jamie-codez/kest/compare/v2.0.2...v2.1.0) (2026-12-08)

### Features

* **cqrs:** model the CQRS module on NestJS @nestjs/cqrs ([#63](https://github.com/jamie-codez/kest/issues/63)) ([c47f9c2](https://github.com/jamie-codez/kest/commit/c47f9c223e130bd41d6d782463a75fcffd1e92c5))
* **orm:** read a selection of columns as projections ([606b478](https://github.com/jamie-codez/kest/commit/606b478070e2f66bb1a23553f57f2e19f147e584))
* **orm:** typed repositories read a column list as projections ([83c7158](https://github.com/jamie-codez/kest/commit/83c715860621f86319d03fd8031b3c8989d0ecf4))

### Bug Fixes

* **microservices-kafka:** an interrupted close still releases the drain ([c809313](https://github.com/jamie-codez/kest/commit/c809313d148752e1d292ebbe0071195c56b48031))
* **microservices-kafka:** release the workers and supervisor when a close times out ([a49eec3](https://github.com/jamie-codez/kest/commit/a49eec386b77701386136cca4378c4753ebba012))
* **microservices:** an interrupted close still releases the TCP port ([2057da0](https://github.com/jamie-codez/kest/commit/2057da0ea88330a21069940e2e93288be7bff372))
* **microservices:** close waits for a drain that outlived its deadline ([9c311d5](https://github.com/jamie-codez/kest/commit/9c311d5a4a2e8e80c1ecd1cc9a5367c4b66223e2))
* **orm-mongo:** column selection on a @TableInheritance base ([00a1e0f](https://github.com/jamie-codez/kest/commit/00a1e0f9ae257842e9449049c3398ed7e8af5b5f))
* **orm-sql:** a projection of an inheritance base returns the row kind ([6ffcdbe](https://github.com/jamie-codez/kest/commit/6ffcdbe0a461260697aa6412e58ce957d3036a0d))
* **orm:** a cached cursor page keeps the cursor it was read with ([cbadc14](https://github.com/jamie-codez/kest/commit/cbadc1460ad75ae40161db1e1716307d331e6e76))
* **orm:** entity cursors key on the stored sort value ([61129dc](https://github.com/jamie-codez/kest/commit/61129dc0858767074286cb404f87f82d048debf3))
* **orm:** projected cursors page on the stored sort value ([ab953ae](https://github.com/jamie-codez/kest/commit/ab953aeab34434300fdb5c769287c057f1b26a47))
* **orm:** projected cursors take the row lock, and projected pages count fresh rows ([624a1fe](https://github.com/jamie-codez/kest/commit/624a1fecdf17071c468b79d95143eccec65a9720))
* **orm:** projections on an inheritance base, and cursor paging on converted sort values ([aa58716](https://github.com/jamie-codez/kest/commit/aa58716f20e5d45d3eceb3599cf8ee4eb85631cb))

## [2.0.2](https://github.com/jamie-codez/kest/compare/v2.0.1...v2.0.2) (2026-12-07)

### Bug Fixes

* **microservices-kafka:** closing commits the batches in flight before the consumer leaves ([b0ade4d](https://github.com/jamie-codez/kest/commit/b0ade4d73b65316ebda2564449eb1e8177885c72))

## [2.0.1](https://github.com/jamie-codez/kest/compare/v2.0.0...v2.0.1) (2026-12-07)

### Bug Fixes

* **microservices-kafka:** a failed start-position lookup or commit is not ready ([70d0177](https://github.com/jamie-codez/kest/commit/70d01772ae759e892eb4830815c72ec280c2209f))
* **microservices-kafka:** a member that stops answers the requests it has taken ([4dc4c67](https://github.com/jamie-codez/kest/commit/4dc4c671e70f37e4ae23e9c8407cdf0e4434c42a))
* **microservices-kafka:** a partition with no commit is committed at its start when assigned ([89442ae](https://github.com/jamie-codez/kest/commit/89442ae6bc94a065f21d482171e141b1d6d176e5))
* **microservices-kafka:** one shutdown budget, and a latch per consumer thread ([035b585](https://github.com/jamie-codez/kest/commit/035b58567cbcec42d244d7d4dc015d260b1f78a9))

## [2.0.0](https://github.com/jamie-codez/kest/compare/v1.0.0...v2.0.0) (2026-12-07)

### ⚠ BREAKING CHANGES

* **orm-postgres,orm-mysql,orm-mongo:** SqlRepositoryModule and MongoRepositoryModule are removed. Use OrmModule.forRoot and forFeature.

### Features

* **core:** module-scoped providers, ConfigurableModuleBuilder and mapped types ([41c72e8](https://github.com/jamie-codez/kest/commit/41c72e8af728fdd221630fe44ea8ff902244bf74))
* **http:** request-scoped guards, interceptors and filters ([b3f06b1](https://github.com/jamie-codez/kest/commit/b3f06b19c54397972c203b1503b92dca2191af85))
* **microservices:** injectable handlers, Kafka concurrency and Redis subscription wait ([894c832](https://github.com/jamie-codez/kest/commit/894c83219e07ab9ba7588695dae66143382128ad))
* **orm-postgres,orm-mysql,orm-mongo:** drivers register as DatastoreProviders ([a2f5285](https://github.com/jamie-codez/kest/commit/a2f52858afc58c839370c7a6b6a328f254806804))
* **orm:** typed datasource options, ORM drivers as ServiceLoader providers and OrmModule.forFeature ([e8fbfb5](https://github.com/jamie-codez/kest/commit/e8fbfb57d067ad8e4d71d896c2d0f65978ca21bb))
* **processor:** configurable modules, @Injectable handlers and mapped types in the KSP processor ([33e87c6](https://github.com/jamie-codez/kest/commit/33e87c623dcf10b298e5c711f5473498ea5adecf))
* **tutorials:** databases, feature modules, event-driven microservices and a modular monolith ([b5a1f7b](https://github.com/jamie-codez/kest/commit/b5a1f7b5521c45ff3ee1e311a7277b3babc981b9))
* **websocket,graphql:** report the transport type in the execution context ([e6100b9](https://github.com/jamie-codez/kest/commit/e6100b9c9ed542373367d95c2700413a7508e802))

### Bug Fixes

* **cli:** generated ORM code imports only OrmModule ([f5cbe3c](https://github.com/jamie-codez/kest/commit/f5cbe3c95d0ec497d8922db49395e255ab83bfb3))
* **core:** a circular re-export between modules no longer recurses without end ([9865fcb](https://github.com/jamie-codez/kest/commit/9865fcbf82ce2323a3e6671969303fa8737f2cc0))
* **core:** a dynamic module's exports are checked against what it builds ([9e7167f](https://github.com/jamie-codez/kest/commit/9e7167fb6a21ba43340285eef7e1ef808e73d6ee))
* **core:** a re-exported configurable module shows the providers of its configured registration ([99160cb](https://github.com/jamie-codez/kest/commit/99160cbcb4e739a2b6f4e4b3bf0d250984e80e1d))
* **core:** configured modules get their own providers, and disabled modules register nothing ([3a65e09](https://github.com/jamie-codez/kest/commit/3a65e0951cfd9429779d16112515cd3807167bbf))
* **core:** re-exports from non-global imports, configurable objects that are their own module, and module-aware lookups ([00bec70](https://github.com/jamie-codez/kest/commit/00bec7026c43ab2d8b60570427c7f0e92ea1fdbb))
* **graphql:** a request-scoped guard on a resolver is built for each request ([81c8d55](https://github.com/jamie-codez/kest/commit/81c8d55d04056a49a1bf6c44e68bb749fb99a9e5))
* **graphql:** each subscription has its own request scope ([b708674](https://github.com/jamie-codez/kest/commit/b708674174672c65969400beec372990e88bb120))
* **http:** a kotlinx codec gives guards a decoded payload, not raw JSON ([d4b79de](https://github.com/jamie-codez/kest/commit/d4b79de6e7759bf0980b47a40e9ce7094bce246e))
* **http:** a request-scoped controller is built from the module that declares its route ([f18fb2c](https://github.com/jamie-codez/kest/commit/f18fb2c25da13fd57f2faccd8f799d35bd6497ef))
* **http:** controller guards and filters use their own module, and scoped filters handle 404 and 405 ([520e2fc](https://github.com/jamie-codez/kest/commit/520e2fcea50046621f426483f41e98ce104d732e))
* **http:** forRoutes middleware matches routes of a dynamic module with its prefix ([552551a](https://github.com/jamie-codez/kest/commit/552551abb7515b13c4aee0e6579130e072da88c9))
* **http:** routeModule prefixes dynamic modules, and request-scoped items are judged by their module ([e3e3bd8](https://github.com/jamie-codez/kest/commit/e3e3bd8ae49da04ddfeba2885b2dd6c318e12cef))
* **microservices-grpc:** a guard on a unary call reads the request message and the gRPC context ([4d85cd2](https://github.com/jamie-codez/kest/commit/4d85cd260fbb7d2d90032fcf3ca1434c0a9c5ba3))
* **microservices-kafka:** a lost partition's kept records are not handled ([6263d34](https://github.com/jamie-codez/kest/commit/6263d349fb8458791f54235137a541f8648c3e59))
* **microservices-kafka:** kept records of a revoked partition are handled before it is given up ([fa75fe6](https://github.com/jamie-codez/kest/commit/fa75fe631b43e9a4a32d997044295d73c509dd93))
* **microservices-kafka:** records a poll returns during a batch are handled, not dropped ([8237129](https://github.com/jamie-codez/kest/commit/8237129881c6b3865eca0c6bf6eb5c7c722f6762))
* **microservices-kafka:** the consumer keeps polling while a parallel batch runs ([f8bec14](https://github.com/jamie-codez/kest/commit/f8bec14cca1ae2d6c9e1188528ba07ef663acc70))
* **orm-mongo:** a database named only in the URL is used ([af80b68](https://github.com/jamie-codez/kest/commit/af80b68b9f86b71ba6101fbf3d05a29b56f4550f))
* **orm:** @InjectRepository finds the repository of its own connection ([15352b2](https://github.com/jamie-codez/kest/commit/15352b23a9ab29207b646d592ad5276db1be5ee7))
* **processor:** constructor defaults hold when a configurable import is not checked at build time ([b09137e](https://github.com/jamie-codez/kest/commit/b09137ee3926f2c5429d2665dd42e36231c6cd26))
* **processor:** mapped partial DTOs refuse blank names and keep field-target constraints ([7b7108c](https://github.com/jamie-codez/kest/commit/7b7108c8e194c29e3c4d174de504e4e8da62ee1f))
* **processor:** partial NotBlank refuses Unicode spaces; an intersection keeps every source's constraints ([3b920fe](https://github.com/jamie-codez/kest/commit/3b920fe86211652015ce6cdc7d0e361f20d96049))
* **websocket:** guards and filters see the message payload and the client ([7d60286](https://github.com/jamie-codez/kest/commit/7d602860f3e7312ade423bc4a2e6fd56c43da991))

## [1.0.0](https://github.com/jamie-codez/kest/compare/v0.9.0...v1.0.0) (2026-12-05)

### ⚠ BREAKING CHANGES

* **rpc:** @RpcRouter is @Router. @Procedure is @Query, and @Procedure(mutation = true) is @Mutation. The gRPC @Router class marker is @GrpcRouter.

### Features

* **graphql:** the NestJS DTO decorators, argument types, input type names and field types ([#40](https://github.com/jamie-codez/kest/issues/40)) ([fe15bdb](https://github.com/jamie-codez/kest/commit/fe15bdb09a5dad0742c25641505e9cd50c045c2c))
* **rpc:** tRPC-style routers and procedures use @Router, @Query and @Mutation; gRPC's router is @GrpcRouter ([#41](https://github.com/jamie-codez/kest/issues/41)) ([eb8c933](https://github.com/jamie-codez/kest/commit/eb8c93301c4ce25fdc09cb7a822423f17a04935a))

### Bug Fixes

* **microservices:** @Payload() takes a list or any payload value, with the MQTT payload and context docs ([#38](https://github.com/jamie-codez/kest/issues/38)) ([f2dabe9](https://github.com/jamie-codez/kest/commit/f2dabe9e5bc868240b7ecbc029368d93106b0231))

## [0.9.0](https://github.com/jamie-codez/kest/compare/v0.8.0...v0.9.0) (2026-12-05)

### Features

* **grpc,rpc:** gRPC as a full API style, and tRPC-style RPC for Kotlin ([#33](https://github.com/jamie-codez/kest/issues/33)) ([e9cfb7e](https://github.com/jamie-codez/kest/commit/e9cfb7e00cf2d9f4c424b7fe31ff13a57054d1ce))
* **orm:** bulk update and delete, and row locks ([#31](https://github.com/jamie-codez/kest/issues/31)) ([e033ee8](https://github.com/jamie-codez/kest/commit/e033ee87a35adada8a0cb27c9f0d615a66e8d33f))

## [0.8.0](https://github.com/jamie-codez/kest/compare/v0.7.0...v0.8.0) (2026-12-04)

### Features

* **core:** check a dynamic module's exports at start-up; typed StorageModule.forRootAsync ([63f8b54](https://github.com/jamie-codez/kest/commit/63f8b54155ca720b0944dd59b23c783a56464dfb))
* **core:** every module factory has forRoot, forRootAsync, register and registerAsync ([04b8f58](https://github.com/jamie-codez/kest/commit/04b8f5898802b4c11ccdeac0c37a23761f77c6e8))
* **examples:** fifteen NestJS tutorials as runnable packages with tests ([4faac0d](https://github.com/jamie-codez/kest/commit/4faac0dda75c79148b7c78c553a918bcc4220f62))
* **java:** run on Java 11 and later, using virtual threads only when the JVM has them ([d95ce57](https://github.com/jamie-codez/kest/commit/d95ce57b0a25e548062efde5dd6b19269f4a9dc3))
* **ktorm:** run SQL migrations on a Ktorm database with KtormMigrator ([26cd3d1](https://github.com/jamie-codez/kest/commit/26cd3d1929c752e10b2a300c2af8f1019fb9eebd))
* **ktorm:** the Ktorm service is provided by the processor ([8fe7946](https://github.com/jamie-codez/kest/commit/8fe7946faf1d756ec56b8d51c53bbb8095d3fe3b))
* **microservices:** handlers, transport contexts, @Router, trace propagation, client buffering, NestJS interop ([d13e2bd](https://github.com/jamie-codez/kest/commit/d13e2bdd0c0971b93acabc6b27df4ece4161e8b8))
* **microservices:** streamed replies, cluster failover, payload serializers, typed gRPC stubs, Ktorm module ([5e0cbe4](https://github.com/jamie-codez/kest/commit/5e0cbe43a5576b429bb42ab76bd174251f3b33db))
* NestJS parity for middleware, pipes, guards, interceptors, dynamic modules and OpenAPI ([97b2c0b](https://github.com/jamie-codez/kest/commit/97b2c0bb0bd48a671068fe1e6475a8c8fc1338d4))
* **orm:** @OneToOne, with the key on either side or in a junction table ([a970cd0](https://github.com/jamie-codez/kest/commit/a970cd0d3aa5f262e7deab1696bb94d84641f513))
* **orm:** @Query runs raw SQL straight through JDBC, with the native options ([c260e2b](https://github.com/jamie-codez/kest/commit/c260e2bd565756a48cad13a0be2eb37bfd96870a))
* **orm:** grouped queries with groupBy, aggregates, having and queryRaw ([b521252](https://github.com/jamie-codez/kest/commit/b5212527d2a478dfc110112769b7c2e6f6a3e3ef))
* **orm:** query builder gains andWhere, orWhere, addOrderBy, take, skip and three terminal calls ([cfbb58d](https://github.com/jamie-codez/kest/commit/cfbb58d82cc7a70b193f3f71f639791bdd251268))
* **orm:** query builder joins with innerJoin and leftJoinAndSelect ([1c99e1a](https://github.com/jamie-codez/kest/commit/1c99e1aa1562e792dbb79ff554082b670d2d7d14))
* **orm:** QueryRunner holds one connection for raw SQL and step-by-step transactions ([3aff956](https://github.com/jamie-codez/kest/commit/3aff95692dab76cacae98d24400de124736b3e02))
* **orm:** single-table inheritance with @TableInheritance and @ChildEntity ([c09c72e](https://github.com/jamie-codez/kest/commit/c09c72e8e7409a57b07e6f75356328733b888d8a))

### Bug Fixes

* **docs:** escape semicolons in two Mermaid sequence diagrams ([34afd57](https://github.com/jamie-codez/kest/commit/34afd571b7c244b87c59b777d5395a39f34dfd07)), closes [#59](https://github.com/jamie-codez/kest/issues/59)
* **examples:** compile the tutorials to Java 11 bytecode ([5dba19d](https://github.com/jamie-codez/kest/commit/5dba19d553fc9e7e3d5ed9103c7057df44d902af))
* **http-jdk:** flush the response headers before the first streamed event ([e08b8e5](https://github.com/jamie-codez/kest/commit/e08b8e502c4af7aae4f25f354783863074d45af7))
* **http:** @Param and @Query default their pipes to none, so Java callers need not pass them ([61eb9d4](https://github.com/jamie-codez/kest/commit/61eb9d4762ab0042b6dcc36e07e5c0ad07874215))
* **http:** built-in exceptions have a Java constructor that takes only the message ([9754be7](https://github.com/jamie-codez/kest/commit/9754be715a13a3e9e0e6cea9ae25d498a36b8732))

## [0.7.0](https://github.com/jamie-codez/kest/compare/v0.6.0...v0.7.0) (2026-12-04)

### Features

* **grpc:** generate the .proto from @GrpcMethod handlers ([992c591](https://github.com/jamie-codez/kest/commit/992c5915eb999a729c4695f45d716686c2f08885))
* **grpc:** health and reflection, names with round-robin, deadlines across calls ([4d009ed](https://github.com/jamie-codez/kest/commit/4d009edfdab59d9e90003383286cef813c5a3609))
* **openapi:** group with @ApiTags and move parameters into @ApiOperation ([1b6acc8](https://github.com/jamie-codez/kest/commit/1b6acc8e27314dce99741c89b2641739622cfe67))
* **openapi:** keep @ApiTag alongside @ApiTags ([b28ac37](https://github.com/jamie-codez/kest/commit/b28ac37c788f5f035427955f2c36b1e255c82400))
* **orm:** query result cache with pluggable stores ([5ff38ac](https://github.com/jamie-codez/kest/commit/5ff38ac756a2adb4ed12b54a9c635ab2100c7bdb))

## [0.6.0](https://github.com/jamie-codez/kest/compare/v0.5.0...v0.6.0) (2026-12-03)

### Features

* custom names for GraphQL fields, arguments and inputs, and schemas from chosen resolvers ([4f51e30](https://github.com/jamie-codez/kest/commit/4f51e30b90be208aeb1506291d59ecbe6e0f953d))
* forwardRef imports for dynamic modules, NestJS style ([b5aedf7](https://github.com/jamie-codez/kest/commit/b5aedf70ecfb71d7d0fd080bec5834e332a6a273))
* select a nested part of a request body by path ([e0562a0](https://github.com/jamie-codez/kest/commit/e0562a0b5992c013b819227e8b7f039dc6ff83ac))
* stack guards, interceptors, filters and pipes ([5825d5f](https://github.com/jamie-codez/kest/commit/5825d5fd37b3305bb97a99a56c064192dcf503e3))
* Vert.x HTTP engine, and injecting the engine as a provider ([5c35166](https://github.com/jamie-codez/kest/commit/5c35166b421bccce0b7473bfee20834128a566d2))

## [0.5.0](https://github.com/jamie-codez/kest/compare/v0.4.0...v0.5.0) (2026-12-02)

### Features

* **http-client:** forRoot and forRootAsync on the HTTP client modules ([a48f13b](https://github.com/jamie-codez/kest/commit/a48f13b4dd506d331ec2428db4bfa14734ce3465))
* **http-client:** several named HTTP clients in one application ([820f7b8](https://github.com/jamie-codez/kest/commit/820f7b87b9894b39f0b194e881644ece18122b89))
* **security:** JwtModule.forRoot and forRootAsync, and JWKS creation and publishing ([dd2c9e0](https://github.com/jamie-codez/kest/commit/dd2c9e00b1146cf6da62f37112369575698cd3ce))
* **website:** sitemap, robots, structured data and per-page metadata for search engines ([876f287](https://github.com/jamie-codez/kest/commit/876f2873c98c6c3ed07405e3d10516dbec4995de))

## [0.4.0](https://github.com/jamie-codez/kest/compare/v0.3.0...v0.4.0) (2026-12-01)

### Features

* **api-docs:** add theme fonts and reader features to the API reference ([e59c7e6](https://github.com/jamie-codez/kest/commit/e59c7e684d6ec883d81cfb7b682a842500882558))
* **cli:** generate a microservice project template ([ec783aa](https://github.com/jamie-codez/kest/commit/ec783aa342c6ee241a164a230092e0af484f0d2e))
* **cli:** support Maven project generation ([b45b800](https://github.com/jamie-codez/kest/commit/b45b80015fc876c24fec1f719fefee545ecbd4df))
* **core:** add supervision trees, clustering and suspend-aware aspects ([49456df](https://github.com/jamie-codez/kest/commit/49456df48a8090d942f3d9f5af85dff5ab84d022))
* **http:** stream responses and serve HTTP/2 on Netty ([cf517d5](https://github.com/jamie-codez/kest/commit/cf517d58b6b43c906ac49b210658601e2f11ab9d))
* **maven:** add kest-maven-plugin and example apps ([8dc19ae](https://github.com/jamie-codez/kest/commit/8dc19ae18085739761acb306a1293bc4a29e40ff))
* **microservices:** add lifecycle hooks, delivery guarantees and NestJS parity tests ([306889c](https://github.com/jamie-codez/kest/commit/306889c1937b290c8ddbebfad1f9bf5672d26207))
* **processor:** generate suspend repository methods and suspend transactions ([ca09501](https://github.com/jamie-codez/kest/commit/ca095011d88685cb2ad48b3e749fe5dfc9ebde7a))

### Bug Fixes

* **cli:** generate Maven projects and validated DTOs without warnings ([ff0f330](https://github.com/jamie-codez/kest/commit/ff0f33059fbd171431878ac435d50904d4bc7915))
* **examples:** validate NewNote in the Kotlin Maven example ([30f76f9](https://github.com/jamie-codez/kest/commit/30f76f927131fcbc8468ac4f30d196d97d8346a4))
* **outbox,queue,workflow:** restart background loops when they fail ([dd7f9b3](https://github.com/jamie-codez/kest/commit/dd7f9b35e430d348a5e4c3461d85c72c382bbc42))
* **processor:** register for upcoming KSP features ([54fd5d2](https://github.com/jamie-codez/kest/commit/54fd5d2a57e25c30d56fafeb9bc0693923d51cdf))

## [0.3.0](https://github.com/jamie-codez/kest/compare/v0.2.0...v0.3.0) (2026-11-13)

### Features

* **config:** inject configuration values with @Value ([0b90642](https://github.com/jamie-codez/kest/commit/0b906426df6d6a3df30f8b7613ee81e1b91cd37d))

## [0.2.0](https://github.com/jamie-codez/kest/compare/v0.1.1...v0.2.0) (2026-11-13)

### Features

* **reflect:** support Scala, Groovy and Clojure applications ([e379aa3](https://github.com/jamie-codez/kest/commit/e379aa3476b88c1b84921389b2787aeb766bb4e8))

## [0.1.1](https://github.com/jamie-codez/kest/compare/v0.1.0...v0.1.1) (2026-11-13)

### Bug Fixes

* **cli:** release only the versioned CLI and download it through the GitHub API ([bfd7bb7](https://github.com/jamie-codez/kest/commit/bfd7bb724412a99d78a2c432ff96296e44511762))
* **processor:** read Lazy relations from the written type, not only the resolved one ([632ecd1](https://github.com/jamie-codez/kest/commit/632ecd17e40f6dce6631130694d0eb9038ee1a8b))

## [0.1.0](https://github.com/jamie-codez/kest/compare/v0.0.0...v0.1.0) (2026-11-13)

### Features

* **core:** add ForwardRef and forwardImports for circular dependencies ([7cb4991](https://github.com/jamie-codez/kest/commit/7cb49917c1e7dfc5b7650e70bc6ccf21e8a03f40))
* first release of the Kest packages and the kest CLI ([7e063fe](https://github.com/jamie-codez/kest/commit/7e063fee1abc8962958ca7519b6c77bd63ed8887))
* **http:** add BaseExceptionFilter and the rest of the NestJS HTTP exceptions ([4c87137](https://github.com/jamie-codez/kest/commit/4c8713791e168f71b0f85822eac43c64dbc4fe26))
