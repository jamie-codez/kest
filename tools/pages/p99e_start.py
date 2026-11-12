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

<Callout type="note" title="Private repository">
While the repository is private, the script cannot download anonymously. Use `GITHUB_TOKEN=<a token with repo read access> bash install.sh` (it sends the token), or download the zip by hand as below.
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

Kest packages are published to **GitHub Packages** (Maven). GitHub requires a token even to read them: create a *personal access token (classic)* with the `read:packages` scope, and put it in `~/.gradle/gradle.properties` (not in your project):

```properties
gpr.user=your-github-username
gpr.token=ghp_yourtoken
```

Or, to try Kest without a token, publish it to your own machine from a checkout: `./gradlew publishToMavenLocal` in the Kest repository, then use `mavenLocal()` below.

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
    mavenLocal()                                       // only if you published Kest locally
    maven {
        url = uri("https://maven.pkg.github.com/jamie-codez/kest")
        credentials {
            username = providers.gradleProperty("gpr.user").orNull ?: System.getenv("GITHUB_ACTOR")
            password = providers.gradleProperty("gpr.token").orNull ?: System.getenv("GITHUB_TOKEN")
        }
    }
}

kotlin { jvmToolchain(21) }

dependencies {
    implementation(platform("io.kest.framework:bom:0.1.0"))     // one version for every Kest package: use the latest release
    implementation("io.kest.framework:core")
    implementation("io.kest.framework:http-server")
    implementation("io.kest.framework:http-server-netty")        // the web server engine
    implementation("io.kest.framework:json-jackson")             // JSON
    implementation("io.kest.framework:validation")
    ksp(platform("io.kest.framework:bom:0.1.0"))        // the BOM must be applied to ksp too
    ksp("io.kest.framework:processor")                           // once; it serves every package
    testImplementation(kotlin("test"))
    testImplementation("io.kest.framework:testing")
}

application { mainClass.set("demo.MainKt") }
tasks.test { useJUnitPlatform() }
```

```kotlin title="src/main/kotlin/demo/Main.kt"
package demo

@Controller("/")
class HelloController {
    @Get fun hello(@Query name: String?): Map<String, String> = mapOf("message" to "Hello, ${name ?: "world"}!")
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
repositories { mavenCentral(); mavenLocal() /* + the GitHub Packages block above */ }
java { toolchain { languageVersion.set(JavaLanguageVersion.of(21)) } }
kotlin { jvmToolchain(21) }

dependencies {
    implementation(platform("io.kest.framework:bom:0.1.0"))
    implementation("io.kest.framework:core")
    implementation("io.kest.framework:http-server")
    implementation("io.kest.framework:http-server-netty")
    implementation("io.kest.framework:json-jackson")
    ksp(platform("io.kest.framework:bom:0.1.0"))        // the BOM must be applied to ksp too
    ksp("io.kest.framework:processor")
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
    public Map<String, String> hello(@Query("name") @Nullable String name) {      // name the parameter (Java does not keep names); @Nullable makes it optional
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

## If the build fails

| Message | Meaning |
|---|---|
| `Could not resolve io.kest.framework:...` | the repository block or token is missing; check `gpr.user` and `gpr.token`, or `mavenLocal()` |
| `'X' is listed in 'controllers' but is not annotated...` | a class is in a module list but has no Kest annotation |
| KSP or Kotlin errors straight away | `JAVA_HOME` is not JDK 21 |

Maven is not supported yet (planned): the processor runs as a KSP plugin, which only Gradle can host.
''' + more(("Install the CLI", "cli/install"), ("Using Kest from Java", "guides/java"), ("JVM languages", "getting-started/jvm-languages")))

page("getting-started/jvm-languages", "JVM languages", "Which languages you can write a Kest application in, today.", '''
Kest wires your application **at build time**: a processor reads your annotated classes while the compiler runs and generates the connecting code. That design decides which languages work, because the processor is a **KSP** plugin and KSP understands exactly two source languages.

| Language | Status | How |
|---|---|---|
| **Kotlin** | supported, the primary language | [Start with Gradle](/docs/getting-started/gradle), or `kest new` |
| **Java** | supported and tested (`examples/java-api`, with a real PostgreSQL) | Gradle with the Kotlin plugin hosting KSP: [Start with Gradle](/docs/getting-started/gradle#java), [Using Kest from Java](/docs/guides/java) |
| **Scala, Groovy, Clojure, others** | **not supported yet** (planned) | see below |
| Maven build for Kotlin or Java | **not supported yet** (planned) | KSP only runs under Gradle |

## Why other languages do not work (yet)

A Scala, Groovy or Clojure class with `@Controller` is invisible to KSP, so no routes or wiring would be generated, and the build-time checks would not run. The libraries themselves (`core`, `http-server`, `orm`...) are ordinary JVM jars and can be *called* from any JVM language, but the compile-time wiring is what makes them a framework.

If you want to use another JVM language for part of a system, the approach that fits today is **mixed projects**: keep the Kest application (modules, controllers, services) in a Kotlin or Java Gradle subproject, and call your Scala, Groovy or Clojure code from it as an ordinary library (or the other way round, call the Kest subproject's classes). This relies on normal JVM interoperability; it is not something the repository tests.

There is also a low-level entry point that takes hand-written module descriptors (`Kest.create(descriptor)`), which is what the generated code uses. Writing descriptors by hand in another language is possible in principle but has not been tried and is not documented as supported.

## Choosing between Kotlin and Java

| | Kotlin | Java |
|---|---|---|
| nullable parameters are optional | `String?` | `@Nullable` |
| parameter names in routes | automatic | write `@Param("id")` / `@Query("name")` (Java does not keep names) |
| coroutines | yes | handlers are blocking (virtual threads make that cheap) |
| data classes and `copy` for entities | yes | classes or records (relations are not supported on records) |
| extra build setup | none | the Kotlin Gradle plugin as a host for KSP |

Both languages can live in the same project, and a library written in one can be used from the other.

**Planned:** support for Scala, Groovy and Clojure, and for Maven builds, is on the roadmap. It comes **after the load test**, which is itself the last item of the current plan. It needs a build-time processor per language (or a language-neutral one) and a Maven plugin, so it is a real piece of work; the table above says what works today.
''' + more(("Start with Gradle", "getting-started/gradle"), ("Using Kest from Java", "guides/java")))
