package io.kest.cli

import java.io.File

/** `kest new`: writes a runnable Kest project. */
object Project {
    fun create(dir: File, name: String, o: Options): List<String> {
        if (!Regex("[a-zA-Z][a-zA-Z0-9_-]*").matches(name)) fail("'$name' is not a usable project name (letters, digits, - and _)")
        if (dir.exists() && dir.list()?.isNotEmpty() == true) fail("${dir.path} already exists and is not empty")
        val n = Names(name)
        val pkg = o.flag("package") ?: "app.${n.lower}"
        val template = o.flag("template") ?: "api"
        if (template !in setOf("api", "worker", "microservice")) fail("--template must be api, worker or microservice")
        val orm = o.flag("orm")
        if (orm != null && orm !in setOf("postgres", "mysql", "mongo")) fail("--orm must be postgres, mysql or mongo")
        val version = o.flag("kest-version") ?: (Main::class.java.`package`.implementationVersion ?: "0.1.0-SNAPSHOT")      // the CLI's own version: a project starts on the release it was made with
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
        files["build.gradle.kts"] = """
            plugins {
                kotlin("jvm") version "2.3.21"
                id("com.google.devtools.ksp") version "2.3.13"
                application
            }

            repositories {
                mavenCentral()${if (local == null) """
                mavenLocal()                                       // after ./gradlew publishToMavenLocal in a Kest checkout
                maven {                                            // Kest releases are on GitHub Packages, which needs a token (scope read:packages)
                    url = uri("https://maven.pkg.github.com/jamie-codez/kest")
                    credentials {
                        username = providers.gradleProperty("gpr.user").orNull ?: System.getenv("GITHUB_ACTOR")
                        password = providers.gradleProperty("gpr.token").orNull ?: System.getenv("GITHUB_TOKEN")
                    }
                }""" else ""}
            }
            kotlin { jvmToolchain(21) }

            val kestCli by configurations.creating

            dependencies {
                implementation(platform("io.kest.framework:bom:$version"))
${deps.joinToString("\n") { "                implementation(\"io.kest.framework:$it\")" }}
                ksp(platform("io.kest.framework:bom:$version"))      // the BOM must be applied to ksp as well as implementation
                ksp("io.kest.framework:processor")
                testImplementation(kotlin("test"))
                testImplementation("io.kest.framework:testing")
                testImplementation("org.junit.jupiter:junit-jupiter:5.11.3")
                testRuntimeOnly("org.junit.platform:junit-platform-launcher")
                add("kestCli", "io.kest.framework:cli:$version")
            }

            application { mainClass.set("$pkg.MainKt") }
            tasks.test { useJUnitPlatform() }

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
                    args = listOf(action, (findProperty("name") as String?) ?: "migration")
                }
            }
""" else ""}""".trimIndent() + "\n"
        files["gradle.properties"] = "ksp.useKSP2=true\nkotlin.code.style=official\n"
        files[".gitignore"] = "build/\n.gradle/\n.idea/\n*.iml\n.env\n"
        files["README.md"] = "# ${n.pascal}\n\nA Kest application.\n\n```\n./gradlew run                                   # start it\n./gradlew test\n./gradlew kest --args=\"g resource orders\"       # generate code\n```\n"
        files[".env"] = "PORT=8080\n"
        val main = "src/main/kotlin/$pkgPath"
        files["$main/AppModule.kt"] = "package $pkg\n\nimport io.kest.core.Module\nimport io.kest.json.jackson.JacksonJsonModule\nimport io.kest.validation.ValidationModule\n\n@Module(\n    imports = [JacksonJsonModule::class, ValidationModule::class],\n    controllers = [${if (template == "api") "HealthController::class" else ""}],\n)\nclass AppModule\n"
        files["$main/Main.kt"] = when (template) {
            "worker" -> "package $pkg\n\nimport io.kest.core.Kest\n\n/** No HTTP server: a process that runs queue workers, schedules and event handlers. Start several of them to add capacity. */\nfun main(args: Array<String>) {\n    Kest.run<AppModule>(args)\n    Thread.currentThread().join()\n}\n"
            else -> "package $pkg\n\nimport io.kest.config.ConfigModule\nimport io.kest.core.Kest\nimport io.kest.http.http\nimport io.kest.http.netty.NettyHttpAdapter\nimport io.kest.validation.ValidationPipe\n${ormImports(orm)}\nfun main(args: Array<String>) {\n    val app = Kest.run<AppModule>(args) { import(ConfigModule.forRoot { }${ormModule(orm)}) }\n    val port = (System.getenv(\"PORT\") ?: \"8080\").toInt()\n    app.http(NettyHttpAdapter(port = port)) { usePipes(ValidationPipe::class) }\n    Thread.currentThread().join()\n}\n"
        }
        if (template == "api") files["$main/HealthController.kt"] = "package $pkg\n\nimport io.kest.core.Controller\nimport io.kest.http.Get\n\n@Controller(\"/\")\nclass HealthController {\n    @Get fun hello(): Map<String, String> = mapOf(\"app\" to \"${n.kebab}\", \"status\" to \"ok\")\n}\n"
        if (orm != null && orm != "mongo") files["$main/Migrations.kt"] = migrationsMain(pkg, orm)
        files["src/test/kotlin/$pkgPath/AppTest.kt"] = if (orm == null) "package $pkg\n\nimport io.kest.testing.Testing\nimport kotlin.test.Test\nimport kotlin.test.assertTrue\n\nclass AppTest {\n    @Test fun `the application starts`() {\n        val module = Testing.createModule<AppModule>()\n        try { assertTrue(true) } finally { module.close() }\n    }\n}\n"
        else "package $pkg\n\nimport io.kest.core.Kest\nimport kotlin.test.Test\nimport kotlin.test.assertNotNull\n\nclass AppTest {\n    // The application needs a database to start. Point a test at one (or override the repositories with fakes using Testing.createModule { overrideProvider(...) }); this only checks that the module graph is valid.\n    @Test fun `the module graph is valid`() { assertNotNull(Kest.descriptorOf(AppModule::class)) }\n}\n"
        files["kest.json"] = "{\n  \"name\": \"${n.kebab}\",\n  \"package\": \"$pkg\",\n  \"template\": \"$template\"\n}\n"
        files.forEach { (f, text) -> File(dir, f).also { it.parentFile.mkdirs() }.writeText(text) }
        return files.keys.toList()
    }

    private fun ormImports(orm: String?) = when (orm) {
        "postgres" -> "import io.kest.orm.OrmModule\nimport io.kest.orm.postgres.postgres\n"
        "mysql" -> "import io.kest.orm.OrmModule\nimport io.kest.orm.mysql.mysql\n"
        "mongo" -> "import io.kest.orm.OrmModule\nimport io.kest.orm.mongo.mongo\n"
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
        val imp = if (orm == "postgres") "io.kest.orm.postgres.postgres" else "io.kest.orm.mysql.mysql"
        return """
            package $pkg

            import io.kest.core.Kest
            import io.kest.orm.Orm
            import io.kest.orm.OrmModule
            import $imp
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
