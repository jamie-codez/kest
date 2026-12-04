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
