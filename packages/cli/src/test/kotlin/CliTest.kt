import io.kest.cli.*
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.*

class CliTest {
    private fun project(vararg args: String): File {
        val dir = createTempDirectory("kest-cli").toFile().also { it.deleteOnExit() }
        val target = File(dir, "shop")
        Project.create(target, "shop", Options.parse(listOf("--package", "com.acme.shop") + args))
        return target
    }
    private fun gen(root: File, schematic: String, name: String, vararg more: String) = Generator(root).generate(schematic, name, null)

    @Test fun `new writes a project with a module, main, build file, config and a test`() {
        val p = project("--orm", "postgres", "--kest-version", "2.1.0")
        for (f in listOf("settings.gradle.kts", "build.gradle.kts", ".env", "kest.json", "src/main/kotlin/com/acme/shop/AppModule.kt", "src/main/kotlin/com/acme/shop/Main.kt", "src/main/kotlin/com/acme/shop/Migrations.kt", "src/test/kotlin/com/acme/shop/AppTest.kt"))
            assertTrue(File(p, f).isFile, "$f exists")
        val build = File(p, "build.gradle.kts").readText()
        assertTrue("com.github.jamie-codez.kest:orm-postgres" in build && "migrationGenerate" in build && "tasks.register<JavaExec>(\"kest\")" in build)
        assertTrue("tasks.register(\"jlinkRuntime\")" in build && "\"java.naming\"" in build, "the jlink runtime task is generated, with java.naming for the SQL pool")
        assertTrue(build.indexOf("val kestCli") < build.indexOf("add(\"kestCli\""), "the configuration is declared before it is used")
        assertFailsWith<CliException> { Project.create(p, "shop", Options.parse(emptyList())) }          // not empty
        assertFailsWith<CliException> { project("--template", "nonsense") }
    }

    @Test fun `new builds a native executable through the GraalVM plugin, which only runs on nativeCompile`() {
        val build = File(project(), "build.gradle.kts").readText()
        assertTrue("org.graalvm.buildtools.native" in build && "graalvmNative" in build && "binaries" in build && "nativeCompile" in build && "-Os" in build, "the native image block is generated")
    }

    @Test fun `a project pinned to a release without native metadata gets no native block, and keeps the JVM build`() {
        val p = project("--kest-version", "2.5.0")
        val build = File(p, "build.gradle.kts").readText()
        assertFalse("org.graalvm.buildtools.native" in build || "graalvmNative" in build || "nativeCompile" in build, "no GraalVM plugin or native block for an older pin")
        assertTrue("tasks.register(\"jlinkRuntime\")" in build, "the rest of the build file is unchanged")
        assertFalse("nativeCompile" in File(p, "README.md").readText(), "the README does not advertise nativeCompile")
        assertTrue("nativeCompile" in File(project("--kest-version", "2.6.0"), "README.md").readText(), "a pin with native metadata advertises it")
    }

    @Test fun `a --local checkout keeps the native block whatever pin is given, because its own processor runs`() {
        val checkout = File(".").canonicalPath
        val p = project("--local", checkout, "--kest-version", "2.5.0")
        assertTrue("includeBuild(" in File(p, "settings.gradle.kts").readText(), "the checkout is an included build")
        val build = File(p, "build.gradle.kts").readText()
        assertTrue("graalvmNative" in build && "nativeCompile" in build, "the checkout's processor writes the native metadata, so the native block stays")
    }

    @Test fun `native support is decided by the release number, not by string order`() {
        assertFalse(supportsNativeImage("2.5.0"))
        assertFalse(supportsNativeImage("v2.5.9"))
        assertTrue(supportsNativeImage("2.6.0"))
        assertTrue(supportsNativeImage("2.10.0"), "2.10 is newer than 2.6, though it sorts before it as text")
        assertTrue(supportsNativeImage("3.0.0"))
        assertTrue(supportsNativeImage("0.1.0-SNAPSHOT"), "a snapshot build of the CLI is treated as current")
    }

    @Test fun `new logs every request with a project-owned interceptor, and reads the port from configuration, in both build tools`() {
        for (build in listOf("gradle", "maven")) {
            // any pinned release, a checkout and a snapshot all get the same project-owned log
            for (version in listOf("2.2.1", "2.3.0", "0.1.0-SNAPSHOT")) {
                val p = project("--build", build, "--kest-version", version)
                val main = File(p, "src/main/kotlin/com/acme/shop/Main.kt").readText()
                val log = File(p, "src/main/kotlin/com/acme/shop/RequestLog.kt").readText()
                assertTrue("useInterceptors(RequestLog())" in main, "$build/$version: the project registers its own request log")
                assertFalse("LoggingInterceptor" in main, "$build/$version: the framework's interceptor is not used, so its release does not matter")
                assertTrue("class RequestLog : Interceptor" in log, "$build/$version: RequestLog.kt is generated")
                assertTrue("package com.acme.shop" in log, "$build/$version: RequestLog.kt is in the application's package")
                assertTrue("getAs<Int>(\"PORT\", 8080)" in main, "$build/$version: PORT comes from the environment or .env")
                assertTrue("RequestLog.kt" in File(p, "README.md").readText(), "$build/$version: the README says where the log is")
            }
        }
    }

    @Test fun `the generated request log escapes control characters and line separators in the path`() {
        val log = File(project(), "src/main/kotlin/com/acme/shop/RequestLog.kt").readText()
        assertTrue("c == '\\n' -> append(\"\\\\n\")" in log, "a line break is written as an escape")
        assertTrue("c.code in 0x7f..0x9f || c == '\\u2028' || c == '\\u2029'" in log, "C1 controls and the Unicode separators are escaped")
        assertFalse("\$" in log, "the generated source has no string templates to get wrong")
    }

    @Test fun `new resolves Kest from JitPack by default, and from GitHub Packages with --repo github`() {
        val jit = File(project("--kest-version", "2.1.0"), "build.gradle.kts").readText()
        assertTrue("maven { url = uri(\"https://jitpack.io\") }" in jit, "JitPack is the repository")
        assertTrue("implementation(platform(\"com.github.jamie-codez.kest:bom:v2.1.0\"))" in jit, "the tag of the release is the version")
        assertTrue("io.kest.framework" !in jit && "maven.pkg.github.com" !in jit, "no GitHub Packages line without --repo github")

        val gh = File(project("--repo", "github", "--kest-version", "2.1.0"), "build.gradle.kts").readText()
        assertTrue("https://maven.pkg.github.com/jamie-codez/kest" in gh && "implementation(platform(\"io.kest.framework:bom:2.1.0\"))" in gh, "GitHub Packages with its own coordinates")
        assertTrue("jitpack" !in gh, "no JitPack line with --repo github")
        assertFailsWith<CliException> { project("--repo", "nowhere") }
    }

    @Test fun `a local checkout is built against its own group, not JitPack's`() {
        val checkout = createTempDirectory("kest-checkout").toFile().also { it.deleteOnExit() }
        val build = File(project("--local", checkout.path), "build.gradle.kts").readText()
        assertTrue("implementation(\"io.kest.framework:core\")" in build && "jitpack" !in build, "a composite build substitutes by the checkout's group")
    }

    @Test fun `a Maven project resolves Kest from the same source`() {
        val pom = File(project("--build", "maven", "--kest-version", "2.1.0"), "pom.xml").readText()
        assertTrue("<repository><id>jitpack.io</id><url>https://jitpack.io</url></repository>" in pom)
        assertTrue("<kest.version>v2.1.0</kest.version>" in pom)
        assertTrue("<groupId>com.github.jamie-codez.kest</groupId><artifactId>bom</artifactId>" in pom)
    }

    @Test fun `a snapshot CLI resolves Kest from mavenLocal under the checkout's own group`() {
        val build = File(project("--kest-version", "0.1.0-SNAPSHOT"), "build.gradle.kts").readText()
        assertTrue("implementation(platform(\"io.kest.framework:bom:0.1.0-SNAPSHOT\"))" in build, "the checkout's group and version")
        assertTrue("mavenLocal()" in build && "jitpack" !in build && "maven.pkg.github.com" !in build, "no remote repository for a local publish")

        val pom = File(project("--build", "maven", "--kest-version", "0.1.0-SNAPSHOT"), "pom.xml").readText()
        assertTrue("<groupId>io.kest.framework</groupId><artifactId>bom</artifactId>" in pom && "<kest.version>0.1.0-SNAPSHOT</kest.version>" in pom, "the Maven coordinates of the checkout")
        assertTrue("maven.pkg.github.com" !in pom && "jitpack" !in pom, "Maven reads ~/.m2 with no remote repository entry")
    }

    @Test fun `a snapshot is refused for JitPack, which builds release tags only`() {
        assertFailsWith<CliException> { project("--repo", "jitpack", "--kest-version", "0.1.0-SNAPSHOT") }
    }

    @Test fun `a tag is read as its release, and each source writes the release in its own form`() {
        val gh = File(project("--repo", "github", "--kest-version", "v2.2.0"), "build.gradle.kts").readText()
        assertTrue("implementation(platform(\"io.kest.framework:bom:2.2.0\"))" in gh, "GitHub Packages publishes without the tag's v")
        val jit = File(project("--kest-version", "v2.2.0"), "build.gradle.kts").readText()
        assertTrue("implementation(platform(\"com.github.jamie-codez.kest:bom:v2.2.0\"))" in jit, "JitPack builds the tag")
    }

    @Test fun `a local publish keeps the version it was published with, even with a leading v`() {
        val build = File(project("--repo", "local", "--kest-version", "v2.2.0-SNAPSHOT"), "build.gradle.kts").readText()
        assertTrue("implementation(platform(\"io.kest.framework:bom:v2.2.0-SNAPSHOT\"))" in build, "mavenLocal holds the version the checkout published")
    }

    @Test fun `a library in a prefixed local publish names the application's BOM for both configurations`() {
        val p = project("--repo", "local", "--kest-version", "v2.2.0-SNAPSHOT")
        gen(p, "library", "billing-core")
        val lib = File(p, "libs/billing-core/build.gradle.kts").readText()
        assertEquals(2, Regex("io\\.kest\\.framework:bom:v2\\.2\\.0-SNAPSHOT").findAll(lib).count(), "implementation and ksp use the published BOM")
        assertFalse("bom:2.2.0-SNAPSHOT" in lib, "the prefix is not stripped")
    }

    @Test fun `--local is refused with another source, since the checkout names its own artifacts`() {
        val checkout = createTempDirectory("kest-checkout").toFile().also { it.deleteOnExit() }
        assertFailsWith<CliException> { project("--local", checkout.path, "--repo", "jitpack") }
        assertFailsWith<CliException> { project("--local", checkout.path, "--repo", "github") }
    }

    @Test fun `generate writes the file and adds it to the nearest module`() {
        val p = project()
        val app = File(p, "src/main/kotlin/com/acme/shop/AppModule.kt")
        assertEquals(listOf("CREATE src/main/kotlin/com/acme/shop/users/UsersService.kt", "UPDATE src/main/kotlin/com/acme/shop/AppModule.kt").map { it.replace('/', File.separatorChar) }.size, gen(p, "service", "users").size)
        val svc = File(p, "src/main/kotlin/com/acme/shop/users/UsersService.kt").readText()
        assertTrue("package com.acme.shop.users" in svc && "class UsersService" in svc && "@Injectable" in svc)
        val m = app.readText()
        assertTrue("providers = [UsersService::class]" in m, m); assertTrue("import com.acme.shop.users.UsersService" in m, m)
        gen(p, "guard", "auth"); assertTrue("providers = [UsersService::class, AuthGuard::class]" in app.readText(), app.readText())
        gen(p, "controller", "users"); assertTrue("controllers = [HealthController::class, UsersController::class]" in app.readText(), app.readText())
        assertTrue("@Controller(\"/users\")" in File(p, "src/main/kotlin/com/acme/shop/users/UsersController.kt").readText())
        // a second run does not overwrite, and a name clash is an error
        assertFailsWith<CliException> { gen(p, "service", "users") }
    }

    @Test fun `resource writes a CRUD module and imports it into the app module`() {
        val p = project()
        val out = gen(p, "resource", "orders")
        assertTrue(out.any { it.endsWith("OrdersService.kt") } && out.any { it.endsWith("CreateOrderDto.kt") } && out.any { it.endsWith("OrdersModule.kt") }, out.toString())
        val dir = File(p, "src/main/kotlin/com/acme/shop/orders")
        val controller = File(dir, "OrdersController.kt").readText()
        assertTrue("@Post fun create(@Body dto: CreateOrderDto)" in controller && "@Get(\"/{id}\")" in controller && "class OrdersController(private val service: OrdersService)" in controller)
        assertTrue("data class Order(" in File(dir, "Order.kt").readText())
        assertTrue("imports = [JacksonJsonModule::class, ValidationModule::class, OrdersModule::class]" in File(p, "src/main/kotlin/com/acme/shop/AppModule.kt").readText())
        assertTrue("providers = [OrdersService::class]" in File(dir, "OrdersModule.kt").readText())
        // a service generated inside the resource folder goes into the resource's own module
        gen(p, "guard", "orders/approval"); val own = File(dir, "OrdersModule.kt").readText()
        assertTrue("ApprovalGuard::class" in own, own)
    }

    @Test fun `decorators, aspects, gateways, entities, libraries and names with dashes`() {
        val p = project()
        gen(p, "decorator", "current-user"); val d = File(p, "src/main/kotlin/com/acme/shop/currentuser/CurrentUser.kt").readText()
        assertTrue("@ParamDecorator(CurrentUserResolver::class)" in d && "ParamResolver<CurrentUser>" in d && "x-current-user" in d)
        gen(p, "aspect", "audited"); assertTrue("@MethodAspect(AuditedAspect::class)" in File(p, "src/main/kotlin/com/acme/shop/audited/Audited.kt").readText())
        gen(p, "gateway", "chat-room"); File(p, "src/main/kotlin/com/acme/shop/chatroom/ChatRoomGateway.kt").readText().let { g -> assertTrue("@WebSocketGateway(\"/chat-room\")" in g && "@Injectable" !in g, "a gateway is declared like a controller") }
        gen(p, "resolver", "order"); File(p, "src/main/kotlin/com/acme/shop/order/OrderResolver.kt").readText().let { r -> assertTrue("@Resolver" in r && "@Injectable" !in r) }
        File(p, "src/main/kotlin/com/acme/shop/AppModule.kt").readText().let { m -> assertTrue(Regex("controllers\\s*=\\s*\\[[^\\]]*ChatRoomGateway::class").containsMatchIn(m) && Regex("controllers\\s*=\\s*\\[[^\\]]*OrderResolver::class").containsMatchIn(m), "both are listed under controllers: $m") }
        gen(p, "entity", "product"); assertTrue("@Entity(\"product\")" in File(p, "src/main/kotlin/com/acme/shop/product/Product.kt").readText())
        File(p, "settings.gradle.kts").appendText("")
        val lib = gen(p, "library", "billing-core"); assertTrue(File(p, "libs/billing-core/build.gradle.kts").isFile && lib.any { it == "UPDATE settings.gradle.kts" }); assertTrue("include(\":libs:billing-core\")" in File(p, "settings.gradle.kts").readText()); assertTrue("implementation(project(\":libs:billing-core\"))" in File(p, "build.gradle.kts").readText(), "a JitPack app depends on its library")
        assertFailsWith<CliException> { gen(p, "nothing", "x") }
        assertEquals("OrderLines", Names("order-lines").pascal); assertEquals("order-lines", Names("OrderLines").kebab); assertEquals("Category", Names("categories").singular); assertEquals("Order", Names("orders").singular)
    }

    @Test fun `module editing handles empty, single-line and multi-line module annotations`() {
        assertEquals("@Module(providers = [A::class])\nclass M", ModuleEdit.add("@Module\nclass M", "providers", "A", null))
        assertEquals("@Module(providers = [A::class])\nclass M", ModuleEdit.add("@Module()\nclass M", "providers", "A", null))
        assertEquals("@Module(imports = [X::class], providers = [A::class])\nclass M", ModuleEdit.add("@Module(imports = [X::class])\nclass M", "providers", "A", null))
        assertEquals("@Module(providers = [B::class, A::class])\nclass M", ModuleEdit.add("@Module(providers = [B::class])\nclass M", "providers", "A", null))
        assertNull(ModuleEdit.add("@Module(providers = [A::class])\nclass M", "providers", "A", null), "already listed")
        val multi = ModuleEdit.add("@Module(\n    providers = [\n        B::class,\n    ],\n)\nclass M", "providers", "A", null)!!
        assertTrue("B::class" in multi && "A::class" in multi, multi)
        assertTrue("import a.b.A" in ModuleEdit.add("package p\n\nimport x.Y\n\n@Module\nclass M", "providers", "A", "a.b.A")!!)
    }
}

class CliTasksTest {
    @Test fun `task commands become gradle tasks, per project in a workspace`() {
        val root = createTempDirectory("kest-tasks").toFile().also { it.deleteOnExit() }
        File(root, "gradlew").writeText("#!/bin/sh\n")
        fun cmd(c: String, vararg a: String) = Tasks.command(root, c, Options.parse(a.toList()))
        assertEquals(listOf(File(root, "gradlew").absolutePath, "build"), cmd("build"))
        assertEquals(listOf(File(root, "gradlew").absolutePath, ":orders:test"), cmd("test", "--project", "orders"))
        assertEquals(listOf(File(root, "gradlew").absolutePath, "-t", ":api:run", "--console=plain"), cmd("dev", "--project", ":api"))
        assertEquals(listOf(File(root, "gradlew").absolutePath, "migrationRun", "-Pname=x"), cmd("run", "migrationRun", "-Pname=x"))
        assertFailsWith<CliException> { cmd("run") }
    }
}
