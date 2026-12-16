from gen_pages_lib import *

page("cli/install", "Install", "Install the kest command line tool, update it and remove it.", '''
The `kest` tool is a small JVM program. It needs **Java 21 or newer** (`java -version` should say 21 or higher) and nothing else.

## Option 1: the install script (macOS and Linux)

```bash
curl -fsSL https://raw.githubusercontent.com/jamie-codez/kest/main/install.sh | bash
```

This downloads the latest release and unpacks it into `~/.kest`. Then add it to your `PATH`:

```bash
export PATH="$HOME/.kest/bin:$PATH"          # put this line in ~/.zshrc or ~/.bashrc
kest version
```

Choose a version or a folder:

```bash
curl -fsSL https://raw.githubusercontent.com/jamie-codez/kest/main/install.sh | KEST_VERSION=0.2.0 bash
curl -fsSL https://raw.githubusercontent.com/jamie-codez/kest/main/install.sh | KEST_HOME=$HOME/tools/kest bash
```

The script checks that Java 21+, `curl` and `unzip` exist and tells you what is missing. Read it first if you like: it is [`install.sh`](https://github.com/jamie-codez/kest/blob/main/install.sh) in the repository.

{/*
<Callout type="note" title="Private repository">
While the repository is private, the script cannot download anonymously. Use `GITHUB_TOKEN=<a token with repo read access> bash install.sh` (it sends the token), or download the zip by hand as below.
</Callout>
*/}
<Callout type="note" title="Public repository">
The repository is public, so the install script downloads without a token. Pin a release with `KEST_VERSION=0.8.0 bash install.sh`.
</Callout>

## Option 2: download by hand

1. Open the [releases page](https://github.com/jamie-codez/kest/releases) and download `kest-<version>.zip`.
2. Unzip it anywhere. The `kest-<version>/bin` folder holds `kest` (macOS and Linux) and `kest.bat` (Windows).
3. Put that `bin` folder on your `PATH`.

On **Windows** use this option and run `kest.bat`, or use WSL and Option 1.

## Option 3: no install at all

Every project that `kest new` creates has the tool built in, as a Gradle task, so you can generate code without installing anything:

```bash
./gradlew kest --args="g controller users"
```

## Option 4: build it from source

```bash
git clone https://github.com/jamie-codez/kest.git && cd kest
./gradlew :cli:installDist
packages/cli/build/install/kest/bin/kest version
```

## Check that it works

```bash
kest list            # the schematics it can generate
kest new demo --package com.acme.demo && cd demo && gradle wrapper && ./gradlew run
```

## Update and remove

- **Update:** run the install script again (it replaces the folder), or download the new zip.
- **Remove:** delete the folder (`rm -rf ~/.kest`) and the `PATH` line.

## Troubleshooting

| Message | Fix |
|---|---|
| `Java 21 or newer is required` | install a JDK 21 (for example from Adoptium) and make sure `java -version` shows it; `JAVA_HOME` must point to it |
| `kest: command not found` | the `~/.kest/bin` folder is not on your `PATH`; open a new terminal after editing your shell profile |
| `could not read .../releases/latest` | no release exists yet, or the repository is private (see the note above) |
''' + more(("Usage", "cli/usage"), ("Start with Gradle", "getting-started/gradle"), ("First steps", "getting-started")))

page("getting-started/gradle", "Start with Gradle", "Create a Kest application by hand with a normal Gradle build, in Kotlin or in Java.", '''
You do not need the `kest` tool. A Kest application is an ordinary Gradle project with three extra lines: the **KSP plugin** and the **processor** (which does the wiring at build time) and the Kest dependencies. This page builds one from an empty folder, in Kotlin and in Java.

You need **JDK 21** and **Gradle** (`brew install gradle`, or use a project's `./gradlew`). Run `gradle --version` to check.

## Where the Kest packages come from

Kest is published to **JitPack**, which builds each release tag the first time someone asks for it. JitPack **needs no token**, and generated projects use it by default. The coordinates are `com.github.jamie-codez.kest:<module>` with the tag as the version, such as `v2.2.0`. Prereleases come from the `dev` branch; stable versions come from `prod`. The [installation page](/docs/getting-started/installation) covers the details.

The same packages are also on **GitHub Packages**, which returns an error to anonymous requests, so it needs a token even though the repository is public. That option is at the end of this page. To try Kest without either, publish it to your own machine from a checkout: `./gradlew publishToMavenLocal` in the Kest repository, then use `mavenLocal()` below.

## Kotlin

```
demo/
  settings.gradle.kts
  gradle.properties
  build.gradle.kts
  src/main/kotlin/demo/Main.kt
```

```kotlin title="settings.gradle.kts"
rootProject.name = "demo"
```

```properties title="gradle.properties"
ksp.useKSP2=true
```

```kotlin title="build.gradle.kts"
plugins {
    kotlin("jvm") version "2.3.21"
    id("com.google.devtools.ksp") version "2.3.13"     // runs the Kest processor while compiling
    application
}

repositories {
    mavenCentral()
    maven { url = uri("https://jitpack.io") }          // Kest, built from its release tag: no token
    mavenLocal()                                       // only if you published Kest locally
}

kotlin { jvmToolchain(21) }

dependencies {
    implementation(platform("com.github.jamie-codez.kest:bom:v2.2.0"))     // one version for every Kest package: use the latest release
    implementation("com.github.jamie-codez.kest:core")
    implementation("com.github.jamie-codez.kest:http-server")
    implementation("com.github.jamie-codez.kest:http-server-netty")        // the web server engine
    implementation("com.github.jamie-codez.kest:json-jackson")             // JSON
    implementation("com.github.jamie-codez.kest:validation")
    ksp(platform("com.github.jamie-codez.kest:bom:v2.2.0"))        // the BOM must be applied to ksp too
    ksp("com.github.jamie-codez.kest:processor")                           // once; it serves every package
    testImplementation(kotlin("test"))
    testImplementation("com.github.jamie-codez.kest:testing")
}

application { mainClass.set("demo.MainKt") }
tasks.test { useJUnitPlatform() }
```

```kotlin title="src/main/kotlin/demo/Main.kt"
package demo

@Controller("/")
class HelloController {
    @Get fun hello(@QueryParam name: String?): Map<String, String> = mapOf("message" to "Hello, ${name ?: "world"}!")
}

@Module(imports = [JacksonJsonModule::class], controllers = [HelloController::class])
class AppModule

fun main(args: Array<String>) {
    val app = Kest.run<AppModule>(args)
    app.http(NettyHttpAdapter(port = 8080))
    Thread.currentThread().join()
}
```

(Add the imports your editor suggests: `io.kest.core.*`, `io.kest.http.*`, `io.kest.http.netty.NettyHttpAdapter`, `io.kest.json.jackson.JacksonJsonModule`.)

```bash
gradle wrapper            # once: creates ./gradlew
./gradlew run
curl "localhost:8080/?name=Ann"        # {"message":"Hello, Ann!"}
```

## Java

A Java application uses the same build, because the processor is a **KSP** plugin and KSP is run by the Kotlin Gradle plugin (which also reads your `.java` files). You write **no Kotlin**: the plugin is only there to host the processor.

```
demo/
  settings.gradle.kts   gradle.properties   build.gradle.kts
  src/main/java/demo/Application.java   HelloController.java   AppModule.java
```

```kotlin title="build.gradle.kts"
plugins {
    kotlin("jvm") version "2.3.21"                        // only to host KSP
    id("com.google.devtools.ksp") version "2.3.13"
    application
}
repositories { mavenCentral(); maven { url = uri("https://jitpack.io") }; mavenLocal() /* mavenLocal only if you published Kest locally */ }
java { toolchain { languageVersion.set(JavaLanguageVersion.of(21)) } }
kotlin { jvmToolchain(21) }

dependencies {
    implementation(platform("com.github.jamie-codez.kest:bom:v2.2.0"))
    implementation("com.github.jamie-codez.kest:core")
    implementation("com.github.jamie-codez.kest:http-server")
    implementation("com.github.jamie-codez.kest:http-server-netty")
    implementation("com.github.jamie-codez.kest:json-jackson")
    ksp(platform("com.github.jamie-codez.kest:bom:v2.2.0"))        // the BOM must be applied to ksp too
    ksp("com.github.jamie-codez.kest:processor")
}
application { mainClass.set("demo.Application") }
```

```java title="HelloController.java"
package demo;

import io.kest.core.Controller;
import io.kest.http.Get;
import io.kest.http.Query;
import java.util.Map;
import org.jetbrains.annotations.Nullable;

@Controller("/")
public class HelloController {
    @Get
    public Map<String, String> hello(@QueryParam("name") @Nullable String name) {      // name the parameter (Java does not keep names); @Nullable makes it optional
        return Map.of("message", "Hello, " + (name == null ? "world" : name) + "!");
    }
}
```

```java title="AppModule.java"
package demo;

import io.kest.core.Module;
import io.kest.json.jackson.JacksonJsonModule;

@Module(imports = {JacksonJsonModule.class}, controllers = {HelloController.class})
public class AppModule { }
```

```java title="Application.java"
package demo;

import io.kest.core.Container;
import io.kest.core.Kest;
import io.kest.http.KestHttp;
import io.kest.http.netty.NettyHttpAdapter;

public class Application {
    public static void main(String[] args) throws InterruptedException {
        Container app = Kest.run(AppModule.class, o -> { });                       // build the container
        KestHttp.start(app, new NettyHttpAdapter(8080), http -> { });              // start the web server
        Thread.currentThread().join();
    }
}
```

A complete, tested Java application (database, validation, guards) is `examples/java-api`: see [Using Kest from Java](/docs/guides/java).

## Using GitHub Packages instead

Use GitHub Packages only if you need it. It needs a token, even for this public repository. Create a classic personal access token with the `read:packages` scope, and put these lines in `~/.gradle/gradle.properties`, never in the project:

```properties
gpr.user=your-github-username
gpr.token=ghp_yourtoken
```

Replace the JitPack line with the GitHub repository. The group changes to `io.kest.framework`, and the version has no `v`:

```kotlin
repositories {
    mavenCentral()
    maven {
        url = uri("https://maven.pkg.github.com/jamie-codez/kest")
        credentials {
            username = providers.gradleProperty("gpr.user").orNull ?: System.getenv("GITHUB_ACTOR")
            password = providers.gradleProperty("gpr.token").orNull ?: System.getenv("GITHUB_TOKEN")
        }
    }
}

dependencies {
    implementation(platform("io.kest.framework:bom:2.2.0"))
    implementation("io.kest.framework:core")
}
```

`kest new --repo github` writes this setup for you.

## If the build fails

| Message | Meaning |
|---|---|
| `Could not resolve com.github.jamie-codez.kest:...` | the JitPack repository line is missing, or the tag has no JitPack build yet (see the [JitPack page](https://jitpack.io/#jamie-codez/kest) for the log). With GitHub Packages, check `gpr.user` and `gpr.token` |
| `'X' is listed in 'controllers' but is not annotated...` | a class is in a module list but has no Kest annotation |
| KSP or Kotlin errors straight away | `JAVA_HOME` is not JDK 21 |

Maven is not supported yet (planned, next). Scala, Groovy and Clojure work now: see [JVM languages](/docs/getting-started/jvm-languages).
''' + more(("Install the CLI", "cli/install"), ("Using Kest from Java", "guides/java"), ("JVM languages", "getting-started/jvm-languages")))

page("getting-started/jvm-languages", "JVM languages", "Which languages you can write a Kest application in, and how each one is wired.", '''
Kest wires a Kotlin or Java application **at build time**: a KSP processor reads your annotated classes while the compiler runs and generates the connecting code. KSP only understands Kotlin and Java, so for **Scala, Groovy and Clojure** Kest has a second path that does the same job **at start-up** by reading the annotations through reflection (the `reflect` package) or, for Clojure, a small data-and-functions API.

| Language | Status | How it is wired | Build tool |
|---|---|---|---|
| **Kotlin** | supported, the primary language | build time (KSP) | Gradle |
| **Java** | supported and tested (`examples/java-api`, with a real PostgreSQL) | build time (KSP, hosted by the Kotlin Gradle plugin) | Gradle |
| **Scala** | supported, tested over real HTTP (`examples/scala-api`) | start-up, by `reflect` | Gradle (`scala` plugin) |
| **Groovy** | supported, tested over real HTTP (`examples/groovy-api`) | start-up, by `reflect` | Gradle (`groovy` plugin) |
| **Clojure** | supported, tested over real HTTP (`packages/clojure`) | start-up, from `kest.core` data | Gradle |
| Maven build | **not supported yet** (planned, next) | | |

How to set each one up, with working code: [Scala, Groovy and Clojure](/docs/guides/other-jvm-languages).

## What the start-up path gives up

The build-time path checks your wiring while compiling: a missing provider or a circular dependency is a **build error**. The start-up path finds the same problems, but when the application **starts** (still before it serves a request, and with the same messages). It also has a little more work to do at start-up, which for a typical application is a few milliseconds.

Everything else behaves the same: the descriptors it builds are the ones the processor would have generated, so guards, interceptors, pipes, filters, validation, versioning and `forwardRef` all work, and a module written in one style can import a module written in the other.

Not covered on the start-up path today: the ORM and other processor-generated parts (entities, repositories, GraphQL schemas, microservice and WebSocket handlers). Use Kotlin or Java for those, or keep them in a Kotlin subproject that the Scala or Groovy application imports.

## Choosing between Kotlin and Java

| | Kotlin | Java |
|---|---|---|
| nullable parameters are optional | `String?` | `@Nullable` |
| parameter names in routes | automatic | write `@PathParam("id")` / `@QueryParam("name")` (Java does not keep names) |
| coroutines | yes | handlers are blocking (virtual threads make that cheap) |
| data classes and `copy` for entities | yes | classes or records (relations are not supported on records) |
| extra build setup | none | the Kotlin Gradle plugin as a host for KSP |

Both languages can live in the same project, and a library written in one can be used from the other.
''' + more(("Scala, Groovy and Clojure", "guides/other-jvm-languages"), ("Start with Gradle", "getting-started/gradle"), ("Using Kest from Java", "guides/java")))

page("guides/other-jvm-languages", "Scala, Groovy and Clojure", "Write a Kest application in Scala, Groovy or Clojure: setup, a working example for each, and the differences.", '''
These three languages are wired when the application **starts**, not at build time. There is no processor to add: depend on the `reflect` package (or `clojure`, which includes it) and write the same annotations you would write in Java.

## Shared setup

```kotlin
// build.gradle.kts
dependencies {
    implementation("com.github.jamie-codez.kest:core")
    implementation("com.github.jamie-codez.kest:http-server")
    implementation("com.github.jamie-codez.kest:http-server-jdk")      // or -netty
    implementation("com.github.jamie-codez.kest:json-jackson")
    implementation("com.github.jamie-codez.kest:validation")
    implementation("com.github.jamie-codez.kest:reflect")              // reads the annotations at start-up
}
```

Start it with `Kest.run(AppModule.class)`: Kest finds the module's descriptor through the `reflect` package (no generated class exists for it), then you start the HTTP server as in any application.

Two rules are different from Kotlin, because Scala and Groovy do not keep parameter names:

- **Name every route parameter**: `@PathParam("id")`, `@QueryParam("limit")`, `@Header("x-key")`. Kest tells you which method is missing a name.
- **A parameter is optional** when it is a `java.util.Optional`, or carries any annotation called `Nullable`.

## Scala

```scala
case class NewBook(@(NotBlank @field) title: String, @(Min @field)(1) pages: Int)

@Injectable class Library { /* ... */ }

@Controller("/books")
class BookController(library: Library) {
  @Get("/{id}") def find(@PathParam("id") id: Int, @QueryParam("verbose") verbose: java.util.Optional[java.lang.Boolean]): String = s"book $id"
  @Post("") @HttpCode(201) def add(@Validated(groups = Array[Class[_]]()) @Body book: NewBook): java.util.Map[String, Int] = ...
}

@Module(imports = Array(classOf[JacksonJsonModule], classOf[ValidationModule]), providers = Array(classOf[Library]), controllers = Array(classOf[BookController]))
class AppModule
```

Notes: use the `scala` Gradle plugin and add `com.fasterxml.jackson.module:jackson-module-scala_2.13` so JSON can read case classes (Kest registers Jackson modules found on the classpath). Put validation annotations on the field with `@(NotBlank @field)`. A Scala annotation needs its arguments spelled out: `@Validated(groups = Array[Class[_]]())`. Complete example: `examples/scala-api`.

## Groovy

```groovy
class NewNote { @NotBlank String text; @Min(1L) int priority }

@Controller("/notes")
class NoteController {
    private final Notes notes
    NoteController(Notes notes) { this.notes = notes }
    @Get("/{id}") String find(@PathParam("id") int id, @QueryParam("tag") String tag) { "note $id" }
    @Post("") @HttpCode(201) Map<String, Integer> add(@Validated @Body NewNote note) { [total: notes.add(note)] }
}

@Module(imports = [JacksonJsonModule, ValidationModule], providers = [Notes], controllers = [NoteController])
class AppModule {}
```

Use the `groovy` Gradle plugin and `org.apache.groovy:groovy`. Groovy properties work as DTO fields. Complete example: `examples/groovy-api`.

## Clojure

Clojure has no convenient annotation syntax, so a module is described as **data and functions** with the `kest.core` namespace (add the `clojure` package):

```clojure
(ns demo.app (:require [kest.core :as kest]) (:import [io.kest.json.jackson JacksonJsonModule]))

(definterface App)
(deftype Counter [^java.util.concurrent.atomic.AtomicInteger n])
(deftype CounterCtl [^Counter counter])

(def module
  (kest/module App
    {:imports     [JacksonJsonModule]
     :providers   [{:type Counter :factory (fn [_] (Counter. (java.util.concurrent.atomic.AtomicInteger.)))}]
     :controllers [{:type CounterCtl :path "/count" :factory (fn [r] (CounterCtl. (kest/get r Counter)))
                    :routes [{:method :get  :path "/{name}" :handler (fn [self ctx] {:name (kest/path ctx "name") :tag (kest/query ctx "tag")})}
                             {:method :post :path ""        :status 201 :handler (fn [self ctx] {:got (get (kest/body-as ctx java.util.Map) "x")})}]}]}))

(kest/run module)    ; then start the server with KestHttp.start
```

The module's name is any class (`definterface` is enough). Handlers receive the controller instance and the request context, and return data; keyword keys become JSON strings. Helpers: `kest/get`, `kest/path`, `kest/query`, `kest/header`, `kest/body-as`. Complete test: `packages/clojure`.

The same builder is available to Java and Kotlin as `ModuleBuilder`, if you want to assemble a module in code.

## What is tested

Each language has a test that starts the real application, serves it on a port, and checks status codes, bodies and validation over HTTP (Scala 1, Groovy 1, Clojure 1, and a Kotlin test of the reader itself). Guards, interceptors and the rest of the decorators are read by the same code that Kotlin and Java use through the processor's rules, but they are covered by the Kotlin and Java suites rather than repeated per language.
''' + more(("JVM languages", "getting-started/jvm-languages"), ("Modules", "core/modules")))

