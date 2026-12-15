import os
from gen_pages_lib import *
for slug in ["platform/api-docs"]:
    f = os.path.join(ROOT, slug + ".mdx")
    if os.path.exists(f) and MARK not in open(f).read(): os.remove(f)

page("cli/usage", "Usage", "Create a project and generate code with the kest command line tool.", '''
The `kest` tool saves you from writing boilerplate: it **creates a whole project**, and **generates** controllers, services, modules and more, wiring each into your application the way `nest g` does.

## Get it

```bash
./gradlew :cli:installDist          # in the Kest checkout
packages/cli/build/install/kest/bin/kest list
```

Inside any generated project the same tool runs as a Gradle task, so **nothing needs installing**:

```bash
./gradlew kest --args="g controller users"
```

## Create a project

```bash
kest new shop --package com.acme.shop --orm postgres
```

| Option | Meaning |
|---|---|
| `--package` | Base package (default `app.<name>`) |
| `--template` | `api` (HTTP, the default), `worker` (no HTTP: queues, schedules, events) or `microservice` |
| `--orm` | `postgres`, `mysql` or `mongo`: adds the ORM, a database connection in `Main.kt`, and for SQL a migrations entry point |
| `--repo` | Where Kest comes from: `jitpack` (the default, no token) or `github` (GitHub Packages, which needs a token) |
| `--kest-version` | Release to depend on, such as `2.1.0` (JitPack builds the `v2.1.0` tag). A snapshot version is not a tag, so pin a release or use `--local` |
| `--local <path>` | Build against a checkout of Kest instead of a published version (a composite build) |

What it writes:

```
shop/
  settings.gradle.kts            the Gradle settings
  build.gradle.kts               Kotlin + KSP + the Kest BOM, the `kest` task (and migration tasks with --orm)
  kest.json                      the project's settings for the tool
  .env                           configuration for local runs
  README.md                      how to run it
  src/main/kotlin/com/acme/shop/
    AppModule.kt                 the root module
    Main.kt                      starts the application
    HealthController.kt          a first endpoint (template api)
  src/test/kotlin/com/acme/shop/
    AppTest.kt                   a first test
```

```bash
cd shop && gradle wrapper && ./gradlew run          # `gradle wrapper` once, if there is no ./gradlew yet
curl localhost:8080/                                # {"app":"shop","status":"ok"}
```

`--orm postgres` or `mysql` also adds the Gradle tasks `migrationGenerate`, `migrationRun` and `migrationRevert` ([Migrations](/docs/data/migrations)).

## Everyday commands

| Command | Does |
|---|---|
| `kest new <name>` | create a project |
| `kest g <schematic> <name>` | generate code ([Generating code](/docs/recipes/crud-generator)) |
| `kest list` | list the schematics |
| `kest build`, `start`, `dev`, `test`, `run <task>` | short names for Gradle tasks ([Scripts](/docs/cli/scripts)) |
| `kest version` | the tool's version |

## A typical first hour

```bash
kest new shop --package com.acme.shop --orm postgres
cd shop && gradle wrapper
./gradlew kest --args="g resource orders"       # a CRUD API: module, controller, service, model, DTOs
./gradlew kest --args="g guard auth"
./gradlew run                                    # try it
```
''' + more(("Generating code", "recipes/crud-generator"), ("Scripts", "cli/scripts"), ("Libraries", "cli/libraries")))

page('cli/libraries', 'Libraries', 'Split code into reusable Gradle subprojects, and import them into an application as modules.', r'''As an application grows, parts of it are reused: a billing module used by the API and by a worker, shared data models, an internal client. A **library** is a Gradle subproject that holds such code. An application in the same build imports it the way it imports any module.

```bash
kest g library notify        # creates libs/notify, includes it in the build and adds it to the application
```

The command prints what it did:

```
CREATE libs/notify/build.gradle.kts
CREATE libs/notify/src/main/kotlin/notify/NotifyService.kt
CREATE libs/notify/src/main/kotlin/notify/NotifyModule.kt
UPDATE settings.gradle.kts
UPDATE build.gradle.kts
Add NotifyModule::class to the imports of your AppModule (import notify.NotifyModule).
```

## What it writes

```
shop/
  settings.gradle.kts              include(":libs:notify")
  build.gradle.kts                 implementation(project(":libs:notify"))
  libs/notify/
    build.gradle.kts              the Kest version and repositories of the application
    src/main/kotlin/notify/
      NotifyModule.kt             @Module(providers = [NotifyService::class], exports = [NotifyService::class])
      NotifyService.kt            @Injectable
```

The library's build file takes its **Kest version** (the `bom` line) and its **repositories** from the application's `build.gradle.kts`. The library therefore builds against the same framework and resolves the same artifacts. If the application gets Kest from `mavenLocal()` or from a private repository, so does the library.

## Use it from the application

Import the library's module the way you import any module, then inject what it exports:

```kotlin
@Module(imports = [NotifyModule::class], controllers = [OrdersController::class])
class AppModule

@Controller("orders")
class OrdersController(private val notify: NotifyService) {     // exported by NotifyModule, so it can be injected here
    @Post fun create(@Body order: Order) = ...
}
```

A library can only be used through what it **exports**. `NotifyService` is visible here because `NotifyModule` lists it in `exports`. A class that is not exported cannot be injected into the application, and the build reports it.

## Write the library

Put shared modules, entities and services in the library, and mark what other code may use. A library can depend on another library in the same way the application does:

```kotlin
// libs/notify/build.gradle.kts, when it needs another library (here a hypothetical libs/templates)
dependencies {
    implementation(project(":libs:templates"))
}
```

Add the services to the library's module, and export the ones the application needs:

```kotlin
@Module(imports = [TemplatesModule::class], providers = [NotifyService::class], exports = [NotifyService::class])   // TemplatesModule from libs/templates
class NotifyModule
```

## Read more

- [Workspaces](/docs/cli/workspaces)
- [Usage](/docs/cli/usage)
- [Modules](/docs/core/modules)''')

page("platform/api-docs", "Introduction", "A documentation site, a Try-it sandbox and an OpenAPI export, built from your code.", '''
Good APIs are **documented**, and documentation that is written by hand goes out of date. `api-docs` (`@nestjs/swagger`'s counterpart) builds the reference **from your code**: the processor already knows your routes, parameters and types at build time, so the reference needs almost no annotations and cannot drift from the real API.

```kotlin
app.http(NettyHttpAdapter(8080)) {
    useDocs {
        title = "Shop API"; version = "1.0.0"; description = "Orders and products"
        page("Getting started", "# Getting started\\n\\nGet a token from `POST /auth/login`...")      // extra markdown pages in the sidebar
    }
}
```

| Address | What it is |
|---|---|
| `/docs` | the site: a GitBook-style layout with search (⌘K), a **Try it** panel on every endpoint, **Authorize** for bearer tokens, and light and dark modes |
| `/docs/spec.json` | the raw model |
| `/docs/openapi.json` | **OpenAPI 3**, which Postman, Insomnia, Swagger UI and code generators read |

```mermaid
flowchart LR
  C["Your controllers and DTOs"] -->|"processor reads them at build time"| M[API model]
  M --> S["/docs site + Try it"]
  M --> O["/docs/openapi.json"]
  O --> P[Postman / Insomnia]
  O --> G["Generated clients (TypeScript, Java...)"]
```

The docs routes skip your global guards, so they open without a token; turn them off outside development with `useDocs { enabled = System.getenv("ENV") != "production" }` if the API is private.

## What you get with no annotations

- every route with its method, path and parameters (path, query, header);
- request and response models from the handler's types, including nested objects, lists, enums and the **validation constraints** (`@Size(min = 2)` appears as `minLength`, `@Pattern` as `pattern`);
- which endpoints need a token (`@Authenticated`, `@Roles`);
- the error shape (one shared `ErrorResponse` model) and a `401` response for secured endpoints.

## Make it friendlier with annotations

| Annotation | On | Adds |
|---|---|---|
| `@ApiTag(name, description)` | controller | the section of the sidebar, with its description (the controller's KDoc is used when it is left out) |
| `@ApiTags(name, ...)` | controller or handler | more sections of the sidebar, by name; on a handler, the endpoint is listed under them too |
| `@ApiOperation(summary, description, deprecated, body, params, queries, headers)` | handler | a title, text, and its parameters and body; a KDoc comment on the handler is used when there is none |
| `@ApiResponse(status, description, type)` | handler | another documented response (repeatable) |
| `@ApiProperty(description, example)` | a DTO property | text and an example in the model |
| `@ApiBearerAuth` | controller or handler | marks it as needing a token |
| `@ApiHidden` | controller or handler | leaves it out |

Details: [Types and parameters](/docs/openapi/types-and-parameters), [Operations](/docs/openapi/operations), [Decorators](/docs/openapi/decorators), [Security](/docs/openapi/security).

## Make it look like yours

The site is built with Next.js, shadcn/ui and Tailwind, and the bundle ships inside the jar, so it needs no Node.js on the server. Its look comes from a `theme` block in the same `useDocs` call. Each value is checked when it is set, so a mistake fails at startup, and nothing in a theme value can break out of the page's stylesheet.

```kotlin
useDocs {
    title = "Shop API"
    theme {
        mode = ThemeMode.SYSTEM            // SYSTEM follows the reader's OS; LIGHT or DARK start there
        radius = "0.5rem"                  // corners of cards, buttons and inputs
        sansFont("Brand Sans", "classpath:fonts/brand-sans.woff2", weight = "100 900")  // shipped with the site
        monoFont("Brand Mono", "/opt/fonts/brand-mono.woff2")                     // a path on the server's disk
        logo = "/static/logo.svg"          // a path on this server, or an https URL, shown in the header
        colors { primary = "oklch(0.6 0.2 300)" }                 // both schemes
        dark { background = "#0b0d12" }    // dark mode only; light { } works the same way
        css = ".kest-glow { display: none }"  // last resort: raw CSS, written as it is
    }
}
```

| Colour | Used for |
|---|---|
| `background`, `foreground`, `card`, `border`, `sidebar`, `codeBackground` | surfaces and text |
| `primary`, `primaryForeground`, `accent`, `accentForeground`, `muted`, `mutedForeground` | buttons, links, highlights |
| `methodGet`, `methodPost`, `methodPut`, `methodPatch`, `methodDelete` | the method badges |

Colours are any CSS colour: a hex value, `oklch(...)`, `hsl(...)` or `rgb(...)`. The reader's choice of light or dark is remembered in their browser and wins over `mode` after the first visit.

### Fonts

`sansFont` and `monoFont` ship a font file with the site, so the page makes no request to a font provider. The file is a WOFF2, WOFF, TTF or OTF, read from the server's disk or, with `classpath:`, from the application's jar. It is checked when the docs start: the name, the size (5 MB at most) and the file's first bytes must match its format, so a renamed HTML page fails at startup, not on the page. Pass `weight` for a variable font, as `"400"` or a range such as `"100 900"`. The stack the site uses is built from the font's name and a system fallback. Use `fontSans` or `fontMono` instead when the reader's browser already has the font and you only want to name it.

### What readers get

The site has the same reading aids as the documentation sites people use most:

- **Search** with ⌘K or `/` across endpoints, models and guides.
- **Try it** on every endpoint: edit the inputs, see the request as cURL, JavaScript or Python, send it and read the response. The language a reader picks is remembered for the next endpoint.
- **On this page** for each guide, which marks the section being read as you scroll, and **Previous** and **Next** at the foot of every page, in the order the sidebar lists them.
- **Copy as Markdown** on every guide and endpoint, for pasting into a ticket, a chat or a prompt.
- **Reduced motion:** when the reader's system asks for less motion, the site drops its smooth scrolling and transitions.

## Build the site yourself

Only needed when you change the site itself. `packages/api-docs/ui/build.sh` installs the packages, runs the Next.js build and copies the static export into the module's resources, with a manifest of its files. Commit the result, because the jar is built from those resources.

## Use the OpenAPI file

- **Postman / Insomnia:** import `/docs/openapi.json` to get a ready collection.
- **Typed clients:** `npx openapi-typescript http://localhost:8080/docs/openapi.json -o api.ts` (TypeScript), or `openapi-generator` for Java, Swift and more.
- **Groups:** each operation carries its `tags`, and the top-level `tags` list gives every section's description, so generated clients group methods the way the reference does.
- **Contract checks in CI:** fetch the file in a test and compare it to a saved copy, so an accidental breaking change is visible in review ([Devtools: CI/CD](/docs/devtools/ci-cd) shows the same idea for routes).

<Callout type="note" title="Tested">The docs routes, the spec and the annotations are exercised in `examples/store-api` (`ApiTest`), which also checks the tags, parameters and descriptions of the OpenAPI export. The Java example builds with the same annotations. The theme settings, the shipped fonts and their checks are covered by `DocsThemeTest` in `examples/platform-tests`.</Callout>
''' + more(("Types and parameters", "openapi/types-and-parameters"), ("Operations", "openapi/operations"), ("Security", "openapi/security")))

page("openapi/types-and-parameters", "Types and Parameters", "Describe request and response models, with examples.", '''
The reference reads your handlers' **types** at build time, so a correct model needs **no annotations**. Add them to make the documentation more useful to the people who read it: a description says *what a field means*, an example shows *what a good value looks like*.

```kotlin
data class CreateOrder(
    @ApiProperty("Product code", example = "\\"A1\\"") @NotBlank val sku: String,
    @ApiProperty("How many to buy", example = "2") @Min(1) val quantity: Int,
    @ApiProperty("Delivery notes") val note: String? = null,
)

@ApiOperation(
    body = ApiBody("The order to place", example = "{\\"sku\\":\\"A1\\",\\"quantity\\":2}"),
    queries = [ApiQuery("coupon", "Coupon code", example = "SPRING")],
)
@Post fun place(@Body order: CreateOrder, @QueryParam coupon: String?): Order = orders.place(order, coupon)
```

The parameters and the body are described in the `@ApiOperation` above the route, not on each argument, so the handler's signature stays as it is.

| Annotation | On | Adds |
|---|---|---|
| `@ApiProperty(description, example)` | a DTO property | text and an example in the model. `example` is a **JSON literal**: a string is `"\\"A1\\""`, a number is `"2"` |
| `ApiBody(description, example)` in `@ApiOperation(body = …)` | the request body | text and a full JSON example shown in the **Try it** panel |
| `ApiQuery(name, description, example)` in `@ApiOperation(queries = [...])` | a query parameter | text and an example (plain text); `name` is the key in the URL |
| `ApiParam(name, description, example)` in `@ApiOperation(params = [...])` | a path parameter | text and an example (plain text); `name` is the placeholder in the route |
| `ApiHeader(name, description, example)` in `@ApiOperation(headers = [...])` | a header parameter | text and an example (plain text); `name` is the header |

## What is read from the types

| In your code | In the reference |
|---|---|
| `val note: String?` | optional (nullable) |
| `List<Item>`, nested data classes | arrays and nested models |
| `enum class` | the allowed values |
| `@NotBlank`, `@Size(min, max)`, `@Min`, `@Pattern`, `@Email` | `minLength`, `maxLength`, `minimum`, `pattern`, `format` |
| a handler returning `Page<T>` | the page model |

Errors share one `ErrorResponse` shape. Nothing needs annotating for the reference to be correct.

## Tips

- Examples matter most on **bodies**: the Try-it panel starts from the example, so a good one lets a reader call the endpoint with one click.
- Describe **units and formats** ("amount in cents", "ISO date"): that is what the types cannot say.
- Keep descriptions short, one line.
''' + more(("Operations", "openapi/operations"), ("Validation", "http/validation"), ("Introduction", "platform/api-docs")))

page("openapi/operations", "Operations", "Group, name and describe endpoints.", '''
An **operation** is one endpoint (`POST /orders`). By default Kest groups endpoints by controller and names them from the method; these annotations let you improve both.

| Annotation | On | Adds |
|---|---|---|
| `@ApiTag(name, description)` | controller | the **section** of the sidebar, with its description. The description comes from the KDoc of the controller when it is left out |
| `@ApiTags(name, ...)` | controller or handler | more sections, by name, with no description. On a handler, the endpoint is listed under them too, so `@ApiTags("Reports")` on one handler of an `Orders` controller puts it under both |
| `@ApiOperation(summary, description, deprecated, body, params, queries, headers)` | handler | a title, text, and its parameters and body (see [Types and parameters](/docs/openapi/types-and-parameters)); a KDoc comment on the handler is used when there is none |
| `@ApiResponse(status, description, type)` | handler | another documented response (repeatable); `type` is the body (`Unit::class` for none) |

```kotlin
@Controller("/orders") @ApiTag("Orders", "Place and track orders.")
class OrdersController {

    /** Looks an order up by id. */                                         // a KDoc comment: its first sentence is the summary
    @Get("/{id}") fun find(@PathParam id: String): Order = ...

    @ApiOperation(summary = "Place an order", description = "Reserves stock and charges the card.")
    @ApiResponse(409, "Out of stock", ErrorResponse::class)
    @ApiResponse(402, "Payment declined")
    @Post fun place(@Body order: CreateOrder): Order = ...

    @ApiTags("Reports")                                                     // listed under Orders and under Reports
    @Get("/totals") fun totals(): Map<String, Int> = ...

    @ApiOperation(summary = "Cancel (old)", deprecated = true) @Delete("/{id}") fun cancel(@PathParam id: String) = ...
}
```

## Marking things deprecated

`deprecated = true` shows the operation struck through in the reference and flags it in the OpenAPI file, so client generators warn their users. Pair it with an API [version](/docs/http/versioning) and a removal date.

## Responses

The success response is taken from the return type. List the **other outcomes** a client should handle (404, 409, 422) with `@ApiResponse`, so people know what to expect; a `401` is added for secured endpoints.

Open `/docs` for the site with a **Try it** panel on every endpoint, `/docs/openapi.json` for the OpenAPI 3 export.
''' + more(("Introduction", "platform/api-docs"), ("Decorators", "openapi/decorators"), ("Versioning", "http/versioning")))

page("openapi/decorators", "Decorators", "Mark endpoints as secured or hidden.", '''
Two annotations control **who sees what** in the documentation. They change only the docs: enforcement is still your guards' job.

| Annotation | On | Effect |
|---|---|---|
| `@ApiBearerAuth` | controller or handler | marks it as needing a bearer token; the **Authorize** button in the reference then sends it |
| `@ApiHidden` | controller or handler | leaves it out of the reference and the export |

## Mark endpoints as secured

```kotlin
@Controller("/products")
class ProductsController {
    @Get
    fun list(): List<Product> = ...                                     // open in the docs

    @ApiBearerAuth @Post
    fun create(@Body dto: ProductDto): Product = ...                    // secured in the docs; a guard you wrote enforces it

    @Role("ADMIN") @Delete("/{id}")
    fun delete(@PathParam("id") id: Long) = ...                             // secured: @Role marks it too
}
```

`@ApiBearerAuth` on the class applies to every handler in it.

## Hide internal endpoints

```kotlin
@Controller("/internal") @ApiHidden
class InternalController {
    @Get("/cache/flush") fun flush(): String = "flushed"               // not in the export, not in the reference
}

@Controller("/orders")
class OrdersController {
    @ApiHidden @Get("/debug/{id}")
    fun debug(@PathParam("id") id: Long): Map<String, Any?> = ...          // hidden from the docs, still served
}
```

`@ApiHidden` on a class hides every handler in it. On a handler, it hides only that handler.

## What makes an endpoint "secured"

`@Role` and `@Roles` mark an operation as secured. `@Authenticated` does **not**: an endpoint protected only by `@Authenticated` shows as open in the docs until you also add `@ApiBearerAuth`.

```kotlin
@Authenticated @ApiBearerAuth @Get("/me")
fun me(): Profile = ...
```

**Hidden is not secret.** `@ApiHidden` only omits the endpoint from the docs. Protect it with a guard as usual.

Hide **internal and operational** endpoints (health, metrics, admin tools) from the public reference.

For the **kind** of authentication (bearer, API key, OAuth2) shown in the OpenAPI file, see [Security](/docs/openapi/security).

## Test it

`DocsDecoratorsTest` in `examples/platform-tests/src/test/kotlin/plat/DocsExamplesTest.kt` checks that `@ApiBearerAuth` and `@Role` mark operations as secured, that `@Authenticated` alone does not, and that `@ApiHidden` on a class or a handler leaves those operations out of the export.
''' + more(("Operations", "openapi/operations"), ("Security", "openapi/security"), ("Authentication", "security/authentication")))
