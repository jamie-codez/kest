package io.kest.cli

import java.io.File

/** The first release whose processor writes the native-image metadata (it is the release that adds the GraalVM plugin to new projects). */
private val NATIVE_IMAGE_SINCE = listOf(2, 6, 0)

/**
 * Whether a project pinned to [version] can build a native executable. A `major.minor.patch` pin older than [NATIVE_IMAGE_SINCE] cannot; a snapshot
 * or any other version (a source build of the CLI, or a non-release tag) is treated as current.
 */
internal fun supportsNativeImage(version: String): Boolean {
    val m = Regex("""v?(\d+)\.(\d+)\.(\d+)""").matchEntire(version) ?: return true
    val pin = m.groupValues.drop(1).map { it.toInt() }
    for (i in NATIVE_IMAGE_SINCE.indices) {
        if (pin[i] != NATIVE_IMAGE_SINCE[i]) return pin[i] > NATIVE_IMAGE_SINCE[i]
    }
    return true
}

/** `kest new`: writes a runnable Kest project. */
object Project {
    /** Appended to the generated READMEs: the settings and the request log. */
    private val RUN_NOTES = listOf(
        "", "## Configuration", "",
        "`PORT` sets the port the server listens on (default 8080). Set it in `.env`, or as an environment variable, which wins: `PORT=9000 ./gradlew run`.", "",
        "## Request logs", "",
        "Every request a controller handles logs one line when it finishes:", "",
        "```", "LOG [RequestLog] GET /orders -> OrdersController.findAll (3 ms)", "```", "",
        "The line comes from `RequestLog.kt`, which the project owns: control characters in the path are escaped, so a request cannot forge a log entry. `Main.kt` registers it with `useInterceptors(RequestLog())`; remove that line to turn request logs off.", "",
    ).joinToString("\n")

    /**
     * `RequestLog.kt`, written into the project itself: an interceptor that logs each request, with the path escaped here rather than
     * in the framework. The project is then safe whatever Kest release it is pinned to. The package is filled in by [create].
     */
    private val REQUEST_LOG_SOURCE = """
        package PACKAGE

        import io.kest.core.Logger
        import io.kest.http.CallHandler
        import io.kest.http.ExecutionContext
        import io.kest.http.Interceptor

        /**
         * Logs one line per request a handler answers: method, path, controller, handler and time.
         * Control characters and line separators in the path are escaped, so a request cannot forge a log entry.
         * `Main.kt` registers it with `useInterceptors(RequestLog())`; remove that line to turn request logs off.
         */
        class RequestLog : Interceptor {
            private val logger = Logger("RequestLog")

            override suspend fun intercept(ctx: ExecutionContext, next: CallHandler): Any? {
                val start = System.nanoTime()
                try {
                    return next.handle()
                } finally {
                    val millis = (System.nanoTime() - start) / 1_000_000
                    logger.log(escape(ctx.request.method.toString()) + " " + escape(ctx.request.path) + " -> " + ctx.controller.simpleName + "." + ctx.handler + " (" + millis + " ms)")
                }
            }
        }

        /** Writes control characters, the C1 range and the Unicode line separators as escapes. */
        private fun escape(text: String): String = buildString {
            for (c in text) when {
                c == '\n' -> append("\\n")
                c == '\r' -> append("\\r")
                c == '\t' -> append("\\t")
                c.code < 0x20 || c.code in 0x7f..0x9f || c == '\u2028' || c == '\u2029' -> append("\\u%04x".format(c.code))
                else -> append(c)
            }
        }
    """.trimIndent() + "\n"

    fun create(dir: File, name: String, o: Options): List<String> {
        if (!Regex("[a-zA-Z][a-zA-Z0-9_-]*").matches(name)) fail("'$name' is not a usable project name (letters, digits, - and _)")
        if (dir.exists() && dir.list()?.isNotEmpty() == true) fail("${dir.path} already exists and is not empty")
        val n = Names(name)
        val pkg = o.flag("package") ?: "app.${n.lower}"
        val template = o.flag("template") ?: "api"
        if (template !in setOf("api", "worker", "microservice")) fail("--template must be api, worker or microservice")
        val orm = o.flag("orm")
        if (orm != null && orm !in setOf("postgres", "mysql", "mongo")) fail("--orm must be postgres, mysql or mongo")
        // the CLI's own version: a project starts on the release it was made with. Each source writes it in its own form (KestSource.versionOf): a JitPack CLI reports its tag (v2.2.0)
        val version = o.flag("kest-version") ?: (Main::class.java.`package`.implementationVersion ?: "0.1.0-SNAPSHOT")
        // a pin older than the release that added the native metadata builds on the JVM only: its processor would leave the app's startup descriptor unregistered.
        // A --local checkout is compiled in as an included build, so its own processor runs and the pin does not apply.
        val nativeImage = o.flag("local") != null || supportsNativeImage(version)
        // JitPack by default; --repo github for GitHub Packages, --repo local for a publishToMavenLocal checkout.
        // A --local checkout is a composite build, which substitutes by the checkout's own group (io.kest.framework), so no other source applies.
        // A snapshot is not a JitPack tag, so a snapshot CLI (a source build) takes its artifacts from mavenLocal.
        val source = when {
            o.flag("local") != null -> {
                if (o.flag("repo") != null) fail("--local builds against the checkout's own io.kest.framework artifacts: drop --repo")
                KestSource.GITHUB
            }
            o.flag("repo") != null -> KestSource.of(o.flag("repo")).also {
                if (it == KestSource.JITPACK && version.endsWith("SNAPSHOT")) fail("$version is a snapshot, not a JitPack tag: use --repo local after ./gradlew publishToMavenLocal")
            }
            version.endsWith("SNAPSHOT") -> KestSource.LOCAL
            else -> KestSource.JITPACK
        }
        val build = o.flag("build") ?: "gradle"
        if (build !in setOf("gradle", "maven")) fail("--build must be gradle or maven")
        val local = o.flag("local")?.let { File(it).canonicalPath }
        val pkgPath = pkg.replace('.', '/')
        val files = LinkedHashMap<String, String>()

        files["settings.gradle.kts"] = buildString {
            appendLine("pluginManagement { repositories { gradlePluginPortal(); mavenCentral() } }")
            appendLine("rootProject.name = \"${n.kebab}\"")
            if (local != null) appendLine("\n// building against a checkout of Kest instead of a published version\nincludeBuild(\"$local\")")
        }
        val ormDeps = when (orm) { "postgres" -> listOf("orm", "orm-postgres", "orm-migrations"); "mysql" -> listOf("orm", "orm-mysql", "orm-migrations"); "mongo" -> listOf("orm", "orm-mongo"); else -> emptyList() }
        val deps = (listOf("core", "http-server", "http-server-netty", "json-jackson", "validation", "config") + ormDeps + (if (template == "microservice") listOf("microservices") else emptyList())).distinct()
        val kestRepos = (listOf("                mavenLocal()                                       // after ./gradlew publishToMavenLocal in a Kest checkout") + source.repositoryLines("                ")).joinToString("\n")
        files["build.gradle.kts"] = """
            plugins {
                kotlin("jvm") version "2.3.21"
                id("com.google.devtools.ksp") version "2.3.13"
                application
${if (nativeImage) "                id(\"org.graalvm.buildtools.native\") version \"1.1.21\"\n" else ""}            }

            repositories {
                mavenCentral()${if (local == null) "\n$kestRepos" else ""}
            }
            kotlin { jvmToolchain(21) }

            val kestCli by configurations.creating

            dependencies {
                implementation(platform("${source.coordinate("bom", version)}"))
${deps.joinToString("\n") { "                implementation(\"${source.group}:$it\")" }}
                ksp(platform("${source.coordinate("bom", version)}"))      // the BOM must be applied to ksp as well as implementation
                ksp("${source.group}:processor")
                testImplementation(kotlin("test"))
                testImplementation("${source.group}:testing")
                testImplementation("org.junit.jupiter:junit-jupiter:5.11.3")
                testRuntimeOnly("org.junit.platform:junit-platform-launcher")
                add("kestCli", "${source.coordinate("cli", version)}")
            }

            application { mainClass.set("$pkg.MainKt") }
${if (nativeImage) """
            // ./gradlew nativeCompile needs a GraalVM JDK with native-image (GRAALVM_HOME, or a GraalVM toolchain); the binary is written to build/native/nativeCompile/.
            graalvmNative {
                binaries {
                    named("main") {
                        imageName.set("${n.kebab}")
                        mainClass.set("$pkg.MainKt")
                        // -Os (GraalVM 23 or newer): about a third smaller than the default binary. Remove it for GraalVM 21, which rejects it, or for the fastest code.
                        buildArgs.add("-Os")
                    }
                }
            }

""" else "\n"}            tasks.test { useJUnitPlatform() }

            // ./gradlew jlinkRuntime: a slim Java runtime (jlink) with only the modules this app uses, plus the app's jars, in build/jlink.
            // Build it on the OS the container runs (an Alpine JDK image for an Alpine container). Add a module with -PjlinkAddModules=jdk.crypto.ec
            // java.naming is here because the SQL pool (HikariCP) loads javax.naming at startup, even for a plain JDBC URL.
            val jlinkModules = listOf("java.base", "java.logging", "java.management", "java.naming", "java.net.http", "java.sql", "jdk.unsupported")
            tasks.register("jlinkRuntime") {
                group = "kest"; description = "Builds a slim Java runtime (jlink) and the app's jars into build/jlink"
                dependsOn("installDist")
                doLast {
                    val jdk = javaToolchains.launcherFor { languageVersion.set(org.gradle.jvm.toolchain.JavaLanguageVersion.of(21)) }.get().metadata.installationPath.asFile
                    val out = layout.buildDirectory.dir("jlink").get().asFile
                    delete(out)
                    val modules = (jlinkModules + (providers.gradleProperty("jlinkAddModules").orNull?.split(",") ?: emptyList())).map { it.trim() }.filter { it.isNotEmpty() }.distinct().joinToString(",")
                    val runtime = File(out, "runtime")
                    val jlink = ProcessBuilder(File(jdk, "bin/jlink").path, "--add-modules", modules, "--strip-java-debug-attributes", "--no-header-files", "--no-man-pages", "--compress=zip-9", "--output", runtime.path).inheritIO().start()
                    check(jlink.waitFor() == 0) { "jlink failed; the JDK at ${'$'}jdk must be a full JDK 21" }
                    copy { from(tasks.named<Sync>("installDist").get().destinationDir); into(File(out, "app")) }
                    println("jlink runtime: ${'$'}{runtime.path} (modules: ${'$'}modules); app jars: ${'$'}{File(out, "app").path}")
                }
            }

            // ./gradlew kest --args="g resource orders"      the command line tool, inside this project
            tasks.register<JavaExec>("kest") {
                group = "kest"; description = "Runs the kest command line tool: ./gradlew kest --args=\"g controller users\""
                classpath = kestCli; mainClass.set("io.kest.cli.MainKt"); workingDir = projectDir
            }
${if (orm != null && orm != "mongo") """
            // ./gradlew migrationGenerate -Pname=add_phone | migrationRun | migrationRevert
            listOf("generate", "run", "revert").forEach { action ->
                tasks.register<JavaExec>("migration${'$'}{action.replaceFirstChar { it.uppercase() }}") {
                    group = "kest"; classpath = sourceSets["main"].runtimeClasspath; mainClass.set("$pkg.MigrationsKt")
                    args = listOf(action, providers.gradleProperty("name").orNull ?: "migration")   // -Pname=..., not the project name
                }
            }
""" else ""}""".trimIndent() + "\n"
        files["gradle.properties"] = "ksp.useKSP2=true\nkotlin.code.style=official\n"
        files[".gitignore"] = "build/\n.gradle/\n.idea/\n*.iml\n.env\n"
        files["README.md"] = "# ${n.pascal}\n\nA Kest application.\n\n```\n./gradlew run                                   # start it\n./gradlew test\n" + (if (nativeImage) "./gradlew nativeCompile                         # native executable (needs GraalVM)\n" else "") + "./gradlew kest --args=\"g resource orders\"       # generate code\n```\n" + RUN_NOTES
        files[".env"] = "PORT=8080\n"
        val main = "src/main/kotlin/$pkgPath"
        files["$main/AppModule.kt"] = "package $pkg\n\nimport io.kest.core.Module\nimport io.kest.json.jackson.JacksonJsonModule\nimport io.kest.validation.ValidationModule\n\n@Module(\n    imports = [JacksonJsonModule::class, ValidationModule::class],\n    controllers = [${if (template == "api") "HealthController::class" else ""}],\n    providers = [${if (template == "microservice") "MessageHandlers::class" else ""}],\n)\nclass AppModule\n"
        files["$main/Main.kt"] = when (template) {
            "microservice" -> "package $pkg\n\nimport io.kest.microservices.TcpOptions\nimport io.kest.microservices.createMicroservice\n\n/** NestJS `NestFactory.createMicroservice`: no HTTP server, it answers messages on its transport (TCP here; PORT, default 4000). */\nfun main(args: Array<String>) {\n    val service = createMicroservice<AppModule>(TcpOptions(port = (System.getenv(\"PORT\") ?: \"4000\").toInt()))\n    service.listen()\n    service.await()\n}\n"
            "worker" -> "package $pkg\n\nimport io.kest.core.Kest\n\n/** No HTTP server: a process that runs queue workers, schedules and event handlers. Start several of them to add capacity. */\nfun main(args: Array<String>) {\n    Kest.run<AppModule>(args)\n    Thread.currentThread().join()\n}\n"
            else -> "package $pkg\n\nimport io.kest.config.ConfigModule\nimport io.kest.config.ConfigService\nimport io.kest.core.Kest\nimport io.kest.http.http\nimport io.kest.http.netty.NettyHttpAdapter\nimport io.kest.validation.ValidationPipe\n${ormImports(orm)}\nfun main(args: Array<String>) {\n    val app = Kest.run<AppModule>(args) { import(ConfigModule.forRoot { }${ormModule(orm)}) }\n    val port = app.get(ConfigService::class).getAs<Int>(\"PORT\", 8080)     // PORT from the environment, or .env, default 8080\n    app.http(NettyHttpAdapter(port = port)) {\n        usePipes(ValidationPipe::class)\n        useInterceptors(RequestLog())                                  // one line per request: method, path, handler, time\n    }\n    Thread.currentThread().join()\n}\n"
        }
        if (template == "microservice") {
            files["$main/MessageHandlers.kt"] = "package $pkg\n\nimport io.kest.core.Injectable\nimport io.kest.microservices.EventPattern\nimport io.kest.microservices.MessagePattern\n\n@Injectable\nclass MessageHandlers {\n    /** A request: the caller waits for the answer. */\n    @MessagePattern(\"ping\") fun ping(): String = \"pong\"\n\n    /** An event: nobody waits, and a failure is retried according to the transport's handler retry. */\n    @EventPattern(\"greeted\") fun greeted(name: String) { println(\"greeted \$name\") }\n}\n"
            files["src/test/kotlin/$pkgPath/MessagingTest.kt"] = "package $pkg\n\nimport io.kest.microservices.ClientsModule\nimport io.kest.microservices.Clients\nimport io.kest.microservices.TcpOptions\nimport io.kest.microservices.createMicroservice\nimport io.kest.testing.Testing\nimport java.net.ServerSocket\nimport kotlin.test.Test\nimport kotlin.test.assertEquals\n\nclass MessagingTest {\n    @Test fun `a client gets the answer from the microservice`() {\n        val port = ServerSocket(0).use { it.localPort }\n        val service = createMicroservice<AppModule>(TcpOptions(port)).listen()\n        try {\n            Testing.createModule<AppModule> { import(ClientsModule.register { client(\"MESSAGES\", TcpOptions(port)) }) }.use { app ->\n                assertEquals(\"pong\", app.get<Clients>()[\"MESSAGES\"].send<String>(\"ping\"))\n            }\n        } finally { service.close() }\n    }\n}\n"
        }
        if (template == "api") files["$main/RequestLog.kt"] = REQUEST_LOG_SOURCE.replace("PACKAGE", pkg)
        if (template == "api") files["$main/HealthController.kt"] = "package $pkg\n\nimport io.kest.core.Controller\nimport io.kest.http.Get\n\n@Controller(\"/\")\nclass HealthController {\n    @Get fun hello(): Map<String, String> = mapOf(\"app\" to \"${n.kebab}\", \"status\" to \"ok\")\n}\n"
        if (orm != null && orm != "mongo") files["$main/Migrations.kt"] = migrationsMain(pkg, orm)
        files["src/test/kotlin/$pkgPath/AppTest.kt"] = if (orm == null) "package $pkg\n\nimport io.kest.testing.Testing\nimport kotlin.test.Test\nimport kotlin.test.assertTrue\n\nclass AppTest {\n    @Test fun `the application starts`() {\n        val module = Testing.createModule<AppModule>()\n        try { assertTrue(true) } finally { module.close() }\n    }\n}\n"
        else "package $pkg\n\nimport io.kest.core.Kest\nimport kotlin.test.Test\nimport kotlin.test.assertNotNull\n\nclass AppTest {\n    // The application needs a database to start. Point a test at one (or override the repositories with fakes using Testing.createModule { overrideProvider(...) }); this only checks that the module graph is valid.\n    @Test fun `the module graph is valid`() { assertNotNull(Kest.descriptorOf(AppModule::class)) }\n}\n"
        files["kest.json"] = "{\n  \"name\": \"${n.kebab}\",\n  \"package\": \"$pkg\",\n  \"template\": \"$template\"\n}\n"
        if (build == "maven") {
            listOf("settings.gradle.kts", "build.gradle.kts", "gradle.properties").forEach { files.remove(it) }
            files["pom.xml"] = mavenPom(n.kebab, pkg, version, deps, source)
            files[".gitignore"] = "target/\n.idea/\n*.iml\n.env\n"
            val sourceNote = when (source) {
                KestSource.JITPACK -> "The Kest packages come from JitPack, which needs no token"
                KestSource.GITHUB -> "The Kest packages are on GitHub Packages (a token with `read:packages` in `~/.m2/settings.xml`, server id `github`)"
                KestSource.LOCAL -> "The Kest packages come from `~/.m2`, where `./gradlew publishToMavenLocal` in a Kest checkout put them"
            }
            files["README.md"] = "# ${n.pascal}\n\nA Kest application, built with Maven.\n\n```\nmvn test\nmvn compile exec:java        # start it\n```\n\n$sourceNote.\nMigration tasks and `./gradlew kest` are Gradle conveniences; install the `kest` tool to generate code.\n" + RUN_NOTES
        }
        files.forEach { (f, text) -> File(dir, f).also { it.parentFile.mkdirs() }.writeText(text) }
        return files.keys.toList()
    }

    /** A Maven build: the Kest plugin generates the wiring, the Kotlin plugin compiles it with your code. */
    private fun mavenPom(artifact: String, pkg: String, version: String, deps: List<String>, source: KestSource): String {
        // Maven reads ~/.m2 by default, so a local publish needs no repository entry
        val repository = when (source) {
            KestSource.JITPACK -> "<repository><id>jitpack.io</id><url>https://jitpack.io</url></repository>"
            KestSource.GITHUB -> "<repository><id>github</id><url>https://maven.pkg.github.com/jamie-codez/kest</url></repository>"
            KestSource.LOCAL -> ""
        }
        val pluginRepository = when (source) {
            KestSource.JITPACK -> "<pluginRepository><id>jitpack.io</id><url>https://jitpack.io</url></pluginRepository>"
            KestSource.GITHUB -> "<pluginRepository><id>github</id><url>https://maven.pkg.github.com/jamie-codez/kest</url></pluginRepository>"
            KestSource.LOCAL -> ""
        }
        return """
        <?xml version="1.0" encoding="UTF-8"?>
        <project xmlns="http://maven.apache.org/POM/4.0.0" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance" xsi:schemaLocation="http://maven.apache.org/POM/4.0.0 https://maven.apache.org/xsd/maven-4.0.0.xsd">
          <modelVersion>4.0.0</modelVersion>
          <groupId>$pkg</groupId><artifactId>$artifact</artifactId><version>1.0.0</version>
          <properties>
            <kest.version>${source.versionOf(version)}</kest.version>
            <kotlin.version>2.3.21</kotlin.version>
            <project.build.sourceEncoding>UTF-8</project.build.sourceEncoding>
          </properties>
          <repositories>
            $repository
          </repositories>
          <pluginRepositories>
            $pluginRepository
          </pluginRepositories>
          <dependencyManagement><dependencies>
            <dependency><groupId>${source.group}</groupId><artifactId>bom</artifactId><version>${'$'}{kest.version}</version><type>pom</type><scope>import</scope></dependency>
          </dependencies></dependencyManagement>
          <dependencies>
${deps.joinToString("\n") { "            <dependency><groupId>${source.group}</groupId><artifactId>$it</artifactId></dependency>" }}
            <dependency><groupId>org.jetbrains.kotlin</groupId><artifactId>kotlin-stdlib</artifactId><version>${'$'}{kotlin.version}</version></dependency>
            <dependency><groupId>${source.group}</groupId><artifactId>testing</artifactId><scope>test</scope></dependency>
            <dependency><groupId>org.jetbrains.kotlin</groupId><artifactId>kotlin-test-junit5</artifactId><version>${'$'}{kotlin.version}</version><scope>test</scope></dependency>
            <dependency><groupId>org.junit.jupiter</groupId><artifactId>junit-jupiter</artifactId><version>5.11.3</version><scope>test</scope></dependency>
          </dependencies>
          <build>
            <sourceDirectory>${'$'}{project.basedir}/src/main/kotlin</sourceDirectory>
            <testSourceDirectory>${'$'}{project.basedir}/src/test/kotlin</testSourceDirectory>
            <plugins>
              <plugin>
                <groupId>${source.group}</groupId><artifactId>maven-plugin</artifactId><version>${'$'}{kest.version}</version>
                <executions><execution><goals><goal>process</goal></goals></execution></executions>
              </plugin>
              <plugin>
                <groupId>org.jetbrains.kotlin</groupId><artifactId>kotlin-maven-plugin</artifactId><version>${'$'}{kotlin.version}</version>
                <configuration><jvmTarget>21</jvmTarget></configuration>
                <executions>
                  <execution><id>compile</id><phase>compile</phase><goals><goal>compile</goal></goals>
                    <configuration><sourceDirs><sourceDir>${'$'}{project.basedir}/src/main/kotlin</sourceDir><sourceDir>${'$'}{project.build.directory}/generated-sources/kest</sourceDir></sourceDirs></configuration></execution>
                  <execution><id>test-compile</id><phase>test-compile</phase><goals><goal>test-compile</goal></goals>
                    <configuration><sourceDirs><sourceDir>${'$'}{project.basedir}/src/test/kotlin</sourceDir></sourceDirs></configuration></execution>
                </executions>
              </plugin>
              <plugin><groupId>org.apache.maven.plugins</groupId><artifactId>maven-surefire-plugin</artifactId><version>3.5.2</version></plugin>
              <plugin><groupId>org.codehaus.mojo</groupId><artifactId>exec-maven-plugin</artifactId><version>3.5.0</version><configuration><mainClass>$pkg.MainKt</mainClass></configuration></plugin>
            </plugins>
          </build>
        </project>
    """.trimIndent() + "\n"
    }

    private fun ormImports(orm: String?) = when (orm) {
        "postgres", "mysql", "mongo" -> "import io.kest.orm.OrmModule\n"
        else -> ""
    }
    private fun ormModule(orm: String?) = when (orm) {
        "postgres" -> ", OrmModule.forRoot { synchronize = true; postgres(\"main\", System.getenv(\"DB_URL\") ?: \"jdbc:postgresql://localhost:5432/app\", System.getenv(\"DB_USER\") ?: \"app\", System.getenv(\"DB_PASSWORD\") ?: \"app\") }"
        "mysql" -> ", OrmModule.forRoot { synchronize = true; mysql(\"main\", System.getenv(\"DB_URL\") ?: \"jdbc:mysql://localhost:3306/app\", System.getenv(\"DB_USER\") ?: \"app\", System.getenv(\"DB_PASSWORD\") ?: \"app\") }"
        "mongo" -> ", OrmModule.forRoot { synchronize = true; mongo(\"main\", System.getenv(\"MONGO_URI\") ?: \"mongodb://localhost:27017\", database = \"app\") }"
        else -> ""
    }

    private fun migrationsMain(pkg: String, orm: String): String {
        val builder = if (orm == "postgres") "postgres(\"main\", System.getenv(\"DB_URL\") ?: \"jdbc:postgresql://localhost:5432/app\", System.getenv(\"DB_USER\") ?: \"app\", System.getenv(\"DB_PASSWORD\") ?: \"app\")" else "mysql(\"main\", System.getenv(\"DB_URL\") ?: \"jdbc:mysql://localhost:3306/app\", System.getenv(\"DB_USER\") ?: \"app\", System.getenv(\"DB_PASSWORD\") ?: \"app\")"
        return """
            package $pkg

            import io.kest.core.Kest
            import io.kest.orm.Orm
            import io.kest.orm.OrmModule
            import io.kest.orm.migrations.Migration
            import io.kest.orm.migrations.MigrationGenerator
            import io.kest.orm.migrations.Migrator
            import java.io.File

            /** `./gradlew migrationGenerate -Pname=add_phone`: compares your entities with the database and writes the migration; `migrationRun` applies; `migrationRevert` undoes the last one. */
            fun main(args: Array<String>) {
                val action = args.firstOrNull() ?: "run"
                val dir = File("src/main/resources/db/migration")
                val app = Kest.create<AppModule> { import(OrmModule.forRoot { $builder }) }   // no HTTP server: just the container, so the entities are registered
                try {
                    val orm = app.get(Orm::class)
                    when (action) {
                        "generate" -> println(MigrationGenerator(orm, "main").generate(args.getOrNull(1) ?: "migration", dir)?.changes?.joinToString("\n", "Wrote a migration:\n") ?: "The database already matches the entities.")
                        "run" -> println("Applied ${'$'}{Migrator(orm, "main").migrate(Migration.fromClasspath("db/migration")).applied.size} migration(s)")
                        "revert" -> println("Reverted ${'$'}{Migrator(orm, "main").revert(Migration.fromClasspath("db/migration")).size} migration(s)")
                        else -> error("unknown action ${'$'}action")
                    }
                } finally { app.close() }
            }
        """.trimIndent() + "\n"
    }
}
