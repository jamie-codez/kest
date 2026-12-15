package io.kest.cli

import java.io.File

/** One thing `kest generate` can write. [files] returns (relative file name, source) for a class called [Names.pascal] in [pkg]. */
class Schematic(val name: String, val alias: String, val description: String, val files: (Names, String) -> List<Pair<String, String>>, val kind: Kind = Kind.PLAIN, val needs: List<String> = emptyList()) {
    /** Where the new class is added in the nearest module: providers, controllers, imports, or nowhere. */
    enum class Kind { PLAIN, PROVIDER, CONTROLLER, MODULE, RESOURCE }
}

class Names(raw: String) {
    private val words = raw.substringAfterLast('/').split(Regex("[-_\\s]+|(?<=[a-z0-9])(?=[A-Z])")).filter { it.isNotEmpty() }
    val pascal = words.joinToString("") { it.lowercase().replaceFirstChar { c -> c.uppercase() } }
    val camel = pascal.replaceFirstChar { it.lowercase() }
    val kebab = words.joinToString("-") { it.lowercase() }
    val lower = words.joinToString("") { it.lowercase() }
    /** "users" -> "User", for item types in a resource. */
    val singular = pascal.let { if (it.endsWith("ies")) it.dropLast(3) + "y" else if (it.endsWith("ses")) it.dropLast(2) else if (it.endsWith("s") && !it.endsWith("ss")) it.dropLast(1) else it }
}

object Schematics {
    private fun one(name: String, alias: String, description: String, kind: Schematic.Kind, suffix: String, body: (Names, String) -> String) =
        Schematic(name, alias, description, { n, pkg -> listOf("${n.pascal}$suffix.kt" to body(n, pkg)) }, kind)

    val all: List<Schematic> = listOf(
        one("module", "mo", "A @Module", Schematic.Kind.MODULE, "Module") { n, p -> "package $p\n\nimport io.kest.core.Module\n\n@Module\nclass ${n.pascal}Module\n" },
        one("controller", "co", "A @Controller with a first route", Schematic.Kind.CONTROLLER, "Controller") { n, p ->
            "package $p\n\nimport io.kest.core.Controller\nimport io.kest.http.Get\n\n@Controller(\"/${n.kebab}\")\nclass ${n.pascal}Controller {\n    @Get\n    fun findAll(): List<String> = emptyList()\n}\n" },
        one("service", "s", "An @Injectable service", Schematic.Kind.PROVIDER, "Service") { n, p -> "package $p\n\nimport io.kest.core.Injectable\n\n@Injectable\nclass ${n.pascal}Service {\n}\n" },
        one("guard", "gu", "A Guard", Schematic.Kind.PROVIDER, "Guard") { n, p ->
            "package $p\n\nimport io.kest.core.Injectable\nimport io.kest.http.ExecutionContext\nimport io.kest.http.Guard\n\n@Injectable\nclass ${n.pascal}Guard : Guard {\n    override suspend fun canActivate(ctx: ExecutionContext): Boolean {\n        return true\n    }\n}\n" },
        one("interceptor", "itc", "An Interceptor", Schematic.Kind.PROVIDER, "Interceptor") { n, p ->
            "package $p\n\nimport io.kest.core.Injectable\nimport io.kest.http.CallHandler\nimport io.kest.http.ExecutionContext\nimport io.kest.http.Interceptor\n\n@Injectable\nclass ${n.pascal}Interceptor : Interceptor {\n    override suspend fun intercept(ctx: ExecutionContext, next: CallHandler): Any? {\n        // before the handler\n        val result = next.handle()\n        // after the handler\n        return result\n    }\n}\n" },
        one("pipe", "pi", "A Pipe", Schematic.Kind.PROVIDER, "Pipe") { n, p ->
            "package $p\n\nimport io.kest.core.Injectable\nimport io.kest.http.ArgumentMetadata\nimport io.kest.http.Pipe\n\n@Injectable\nclass ${n.pascal}Pipe : Pipe {\n    override fun transform(value: Any?, meta: ArgumentMetadata): Any? {\n        return value\n    }\n}\n" },
        one("filter", "f", "An ExceptionFilter", Schematic.Kind.PROVIDER, "Filter") { n, p ->
            "package $p\n\nimport io.kest.core.Injectable\nimport io.kest.http.ExceptionFilter\nimport io.kest.http.ExecutionContext\nimport io.kest.http.HttpResponse\n\n@Injectable\nclass ${n.pascal}Filter : ExceptionFilter {\n    override suspend fun catch(exception: Throwable, ctx: ExecutionContext): HttpResponse? {\n        return null   // null: let the next filter, or the default handler, answer\n    }\n}\n" },
        one("middleware", "mi", "A Middleware", Schematic.Kind.PROVIDER, "Middleware") { n, p ->
            "package $p\n\nimport io.kest.core.Injectable\nimport io.kest.http.HttpRequest\nimport io.kest.http.HttpResponse\nimport io.kest.http.Middleware\n\n@Injectable\nclass ${n.pascal}Middleware : Middleware {\n    override suspend fun handle(request: HttpRequest, next: suspend (HttpRequest) -> HttpResponse): HttpResponse {\n        return next(request)\n    }\n}\n" },
        Schematic("decorator", "d", "A parameter decorator (annotation + resolver), like createParamDecorator", { n, p -> listOf(
            "${n.pascal}.kt" to "package $p\n\nimport io.kest.http.HttpContext\nimport io.kest.http.ParamDecorator\nimport io.kest.http.ParamResolver\n\n/** Use it on a handler parameter: `fun me(@${n.pascal} value: String?)`. */\n@ParamDecorator(${n.pascal}Resolver::class)\n@Target(AnnotationTarget.VALUE_PARAMETER)\n@Retention(AnnotationRetention.RUNTIME)\nannotation class ${n.pascal}\n\nclass ${n.pascal}Resolver : ParamResolver<${n.pascal}> {\n    override fun resolve(annotation: ${n.pascal}, ctx: HttpContext): Any? {\n        return ctx.request.header(\"x-${n.kebab}\")\n    }\n}\n") }),
        Schematic("aspect", "as", "A method decorator (annotation + wrapper), like @Cacheable or @Retry", { n, p -> listOf(
            "${n.pascal}.kt" to "package $p\n\nimport io.kest.core.AspectWrapper\nimport io.kest.core.MethodAspect\nimport io.kest.core.MethodCall\n\n/** Put it on an `open` method of an `open` @Injectable class: `@${n.pascal} open fun work() { ... }`. */\n@MethodAspect(${n.pascal}Aspect::class)\n@Target(AnnotationTarget.FUNCTION, AnnotationTarget.CLASS)\n@Retention(AnnotationRetention.RUNTIME)\nannotation class ${n.pascal}\n\nclass ${n.pascal}Aspect : AspectWrapper {\n    override fun around(annotation: Annotation, call: MethodCall): Any? {\n        // before\n        val result = call.proceed()\n        // after\n        return result\n    }\n}\n") }),
        one("resolver", "rs", "A GraphQL resolver, declared like a controller", Schematic.Kind.CONTROLLER, "Resolver") { n, p ->
            "package $p\n\nimport io.kest.graphql.Query\nimport io.kest.graphql.Resolver\n\n@Resolver\nclass ${n.pascal}Resolver {\n    @Query\n    fun ${n.camel}(): String = \"hello\"\n}\n" }.let { Schematic(it.name, it.alias, it.description, it.files, it.kind, listOf("graphql")) },
        one("gateway", "ga", "A WebSocket gateway, declared like a controller", Schematic.Kind.CONTROLLER, "Gateway") { n, p ->
            "package $p\n\nimport io.kest.websocket.SubscribeMessage\nimport io.kest.websocket.WebSocketGateway\n\n@WebSocketGateway(\"/${n.kebab}\")\nclass ${n.pascal}Gateway {\n    @SubscribeMessage(\"message\")\n    fun onMessage(text: String): String = text\n}\n" }.let { Schematic(it.name, it.alias, it.description, it.files, it.kind, listOf("websocket")) },
        one("entity", "e", "An ORM @Entity", Schematic.Kind.PLAIN, "") { n, p ->
            "package $p\n\nimport io.kest.orm.Entity\nimport io.kest.orm.Generated\nimport io.kest.orm.Id\n\n@Entity(\"${n.kebab.replace('-', '_')}\")\ndata class ${n.pascal}(\n    @Id @Generated val id: String? = null,\n    val name: String,\n)\n" },
        one("repository", "r", "A @Repository interface", Schematic.Kind.PROVIDER, "Repository") { n, p ->
            "package $p\n\nimport io.kest.orm.CrudRepository\nimport io.kest.orm.Repository\n\n/** The entity must exist: `kest g entity ${n.pascal}`. */\n@Repository\ninterface ${n.pascal}Repository : CrudRepository<${n.pascal}, String>\n" },
        one("dto", "dt", "A validated DTO", Schematic.Kind.PLAIN, "Dto") { n, p ->
            "package $p\n\nimport io.kest.validation.NotBlank\n\ndata class ${n.pascal}Dto(\n    @param:NotBlank val name: String,\n)\n" },
        one("processor", "pr", "A queue @Processor", Schematic.Kind.PROVIDER, "Processor") { n, p ->
            "package $p\n\nimport io.kest.core.Injectable\nimport io.kest.queue.Process\nimport io.kest.queue.Processor\n\n@Injectable\n@Processor(\"${n.kebab}\", concurrency = 2)\nclass ${n.pascal}Processor {\n    @Process(\"run\")\n    fun run(data: String) {\n    }\n}\n" }.let { Schematic(it.name, it.alias, it.description, it.files, it.kind, listOf("queue")) },
        one("class", "cl", "A plain class", Schematic.Kind.PLAIN, "") { n, p -> "package $p\n\nclass ${n.pascal}\n" },
        one("interface", "itf", "An interface", Schematic.Kind.PLAIN, "") { n, p -> "package $p\n\ninterface ${n.pascal}\n" },
        Schematic("resource", "res", "A CRUD resource: module, controller, service, model and DTOs", { n, p -> listOf(
            "${n.pascal}Module.kt" to "package $p\n\nimport io.kest.core.Module\n\n@Module(\n    providers = [${n.pascal}Service::class],\n    controllers = [${n.pascal}Controller::class],\n    exports = [${n.pascal}Service::class],\n)\nclass ${n.pascal}Module\n",
            "${n.singular}.kt" to "package $p\n\n\ndata class ${n.singular}(val id: String, val name: String)\n",
            "dto/Create${n.singular}Dto.kt" to "package $p.dto\n\nimport io.kest.validation.NotBlank\n\ndata class Create${n.singular}Dto(@param:NotBlank val name: String)\n",
            "dto/Update${n.singular}Dto.kt" to "package $p.dto\n\nimport io.kest.validation.NotBlank\n\ndata class Update${n.singular}Dto(@param:NotBlank val name: String)\n",
            "${n.pascal}Service.kt" to "package $p\n\nimport $p.dto.Create${n.singular}Dto\nimport $p.dto.Update${n.singular}Dto\nimport io.kest.core.Injectable\nimport io.kest.http.NotFoundException\nimport java.util.UUID\nimport java.util.concurrent.ConcurrentHashMap\n\n@Injectable\nclass ${n.pascal}Service {\n    private val items = ConcurrentHashMap<String, ${n.singular}>()\n\n    fun create(dto: Create${n.singular}Dto): ${n.singular} = ${n.singular}(UUID.randomUUID().toString(), dto.name).also { items[it.id] = it }\n    fun findAll(): List<${n.singular}> = items.values.toList()\n    fun findOne(id: String): ${n.singular} = items[id] ?: throw NotFoundException(\"${n.singular} \$id not found\")\n    fun update(id: String, dto: Update${n.singular}Dto): ${n.singular} = findOne(id).copy(name = dto.name).also { items[id] = it }\n    fun remove(id: String) { items.remove(id) ?: throw NotFoundException(\"${n.singular} \$id not found\") }\n}\n",
            "${n.pascal}Controller.kt" to "package $p\n\nimport $p.dto.Create${n.singular}Dto\nimport $p.dto.Update${n.singular}Dto\nimport io.kest.core.Controller\nimport io.kest.http.Body\nimport io.kest.http.Delete\nimport io.kest.http.Get\nimport io.kest.http.PathParam\nimport io.kest.http.Patch\nimport io.kest.http.Post\n\n@Controller(\"/${n.kebab}\")\nclass ${n.pascal}Controller(private val service: ${n.pascal}Service) {\n    @Post fun create(@Body dto: Create${n.singular}Dto) = service.create(dto)\n    @Get fun findAll() = service.findAll()\n    @Get(\"/{id}\") fun findOne(@PathParam id: String) = service.findOne(id)\n    @Patch(\"/{id}\") fun update(@PathParam id: String, @Body dto: Update${n.singular}Dto) = service.update(id, dto)\n    @Delete(\"/{id}\") fun remove(@PathParam id: String) = service.remove(id)\n}\n",
        ) }, Schematic.Kind.RESOURCE),
        Schematic("library", "lib", "A Gradle subproject under libs/ with a module and a service", { n, p -> listOf(
            "build.gradle.kts" to "plugins {\n    kotlin(\"jvm\")\n    id(\"com.google.devtools.ksp\")\n}\n\nrepositories { mavenCentral() }\nkotlin { jvmToolchain(21) }\n\ndependencies {\n    implementation(platform(\"io.kest.framework:bom:0.1.0-SNAPSHOT\"))\n    implementation(\"io.kest.framework:core\")\n    ksp(\"io.kest.framework:processor\")\n}\n",
            "src/main/kotlin/${n.lower}/${n.pascal}Service.kt" to "package ${n.lower}\n\nimport io.kest.core.Injectable\n\n@Injectable\nclass ${n.pascal}Service\n",
            "src/main/kotlin/${n.lower}/${n.pascal}Module.kt" to "package ${n.lower}\n\nimport io.kest.core.Module\n\n@Module(providers = [${n.pascal}Service::class], exports = [${n.pascal}Service::class])\nclass ${n.pascal}Module\n") }),
    )
    fun find(name: String) = all.firstOrNull { it.name == name || it.alias == name }
}

/** Writes schematics into a project and wires them into the nearest `@Module`. */
class Generator(private val root: File) {
    companion object {
        /** The directory holding `settings.gradle.kts` (or `build.gradle.kts`), searching upwards. */
        fun projectRoot(start: File): File = generateSequence(start.canonicalFile) { it.parentFile }.firstOrNull { File(it, "settings.gradle.kts").isFile || File(it, "settings.gradle").isFile || File(it, "build.gradle.kts").isFile }
            ?: fail("this is not inside a Gradle project (no settings.gradle.kts found above ${start.canonicalPath})")
        private val SOURCE_ROOTS = listOf("src/main/kotlin", "src/main/java")
    }

    private fun sourceRoot(): File = SOURCE_ROOTS.map { File(root, it) }.firstOrNull { it.isDirectory } ?: fail("no src/main/kotlin in ${root.path}")

    /** The package of the application's root module, which new code goes beside. */
    private fun basePackage(): String {
        val app = sourceRoot().walkTopDown().firstOrNull { it.isFile && it.extension == "kt" && Regex("class\\s+AppModule\\b").containsMatchIn(it.readText()) }
            ?: sourceRoot().walkTopDown().firstOrNull { it.isFile && it.extension == "kt" && Regex("@Module\\b").containsMatchIn(it.readText()) }
        return app?.let { Regex("^package\\s+([\\w.]+)", RegexOption.MULTILINE).find(it.readText())?.groupValues?.get(1) } ?: "app"
    }

    /**
     * A library's build file. It takes the Kest version and the repositories from the application's build file, so the library resolves
     * exactly what the application resolves (a `mavenLocal()` or a private repository included).
     */
    private fun libraryBuild(appBuild: String): String {
        // The application's BOM coordinate is already in its source's form (a tag keeps its v, a local publish keeps its version), so the library reuses it as written
        val source = KestSource.inBuild(appBuild)
        val bom = Regex("(?:io\\.kest\\.framework|com\\.github\\.jamie-codez\\.kest):bom:[^\"\\s)]+").find(appBuild)?.value
            ?: source.coordinate("bom", Main::class.java.`package`.implementationVersion ?: "0.1.0-SNAPSHOT")
        val repositories = repositoriesBlock(appBuild) ?: "repositories {\n    mavenCentral()\n}"
        return listOf(
            "plugins {",
            "    kotlin(\"jvm\")",
            "    id(\"com.google.devtools.ksp\")",
            "}",
            "",
            repositories,
            "",
            "kotlin { jvmToolchain(21) }",
            "",
            "dependencies {",
            "    implementation(platform(\"$bom\"))",
            "    implementation(\"${source.group}:core\")",
            "    ksp(platform(\"$bom\"))   // the BOM must be applied to ksp as well",
            "    ksp(\"${source.group}:processor\")",
            "}",
            "",
        ).joinToString("\n")
    }

    /** The first top-level `repositories { … }` block of a build file, with its braces, or null. */
    private fun repositoriesBlock(build: String): String? {
        val start = Regex("^repositories\\s*\\{", RegexOption.MULTILINE).find(build) ?: return null
        var depth = 0
        for (i in start.range.last until build.length) {
            when (build[i]) {
                '{' -> depth++
                '}' -> { depth--; if (depth == 0) return build.substring(start.range.first, i + 1) }
            }
        }
        return null
    }

    fun generate(schematicName: String, rawName: String, path: String?, update: Boolean = true): List<String> {
        val s = Schematics.find(schematicName) ?: fail("no schematic '$schematicName'. Available: ${Schematics.all.joinToString { it.name }}")
        val n = Names(rawName)
        if (n.pascal.isEmpty()) fail("'$rawName' is not a usable name")
        val log = ArrayList<String>()
        if (s.name == "library") {
            val dir = File(root, "libs/${n.kebab}")
            if (dir.exists()) fail("libs/${n.kebab} already exists")
            val appBuild = File(root, "build.gradle.kts").takeIf { it.isFile }?.readText().orEmpty()
            s.files(n, "").forEach { (f, src) ->
                val text = if (f == "build.gradle.kts") libraryBuild(appBuild) else src
                File(dir, f).also { it.parentFile.mkdirs() }.writeText(text); log += "CREATE libs/${n.kebab}/$f"
            }
            val settings = File(root, "settings.gradle.kts")
            if (settings.isFile) { settings.appendText("\ninclude(\":libs:${n.kebab}\")\n"); log += "UPDATE settings.gradle.kts" }
            // the application uses it
            val build = File(root, "build.gradle.kts")
            if (build.isFile) {
                val t = build.readText(); val group = KestSource.inBuild(t).group
                val a = Regex("^(\\s*)ksp\\(\"${Regex.escape(group)}:processor\"\\)", RegexOption.MULTILINE).find(t)
                if (a != null) { build.writeText(t.substring(0, a.range.first) + "${a.groupValues[1]}implementation(project(\":libs:${n.kebab}\"))\n" + t.substring(a.range.first)); log += "UPDATE build.gradle.kts" }
            }
            log += "Add ${n.pascal}Module::class to the imports of your AppModule (import ${n.lower}.${n.pascal}Module)."
            return log
        }
        val src = sourceRoot()
        val base = basePackage()
        // `kest g controller admin/users` goes to <base>/admin/users; `kest g controller users` to <base>/users
        val rel = (path ?: rawName.substringBeforeLast('/', "").ifEmpty { null } ?: n.kebab.replace('-', '_').lowercase().let { if (s.kind == Schematic.Kind.PLAIN || s.kind == Schematic.Kind.PROVIDER || s.kind == Schematic.Kind.CONTROLLER || s.kind == Schematic.Kind.MODULE || s.kind == Schematic.Kind.RESOURCE) n.lower else it })
        val dir = File(src, base.replace('.', '/') + "/" + rel)
        val pkg = base + "." + rel.replace('/', '.')
        val files = s.files(n, pkg)
        for ((f, text) in files) { if (File(dir, f).exists()) fail("${dir.relativeTo(root).path}/$f already exists") }
        for ((f, text) in files) { File(dir, f).also { it.parentFile.mkdirs() }.writeText(text); log += "CREATE ${File(dir, f).relativeTo(root).path}" }
        if (update && s.kind != Schematic.Kind.PLAIN) wire(s, n, pkg, dir, log)
        addDependencies(s.needs, log)
        return log
    }

    /** Adds `implementation("<group>:<artifact>")` to the build file for what the generated code imports, when it is not there yet. The group is the one the build already uses. */
    private fun addDependencies(artifacts: List<String>, log: MutableList<String>) {
        val build = File(root, "build.gradle.kts").takeIf { it.isFile } ?: return
        var text = build.readText(); var changed = false
        val group = KestSource.inBuild(text).group
        for (a in artifacts) {
            if (text.contains("$group:$a\"")) continue
            val anchor = Regex("^(\\s*)ksp\\(\"${Regex.escape(group)}:processor\"\\)", RegexOption.MULTILINE).find(text) ?: continue
            text = text.substring(0, anchor.range.first) + "${anchor.groupValues[1]}implementation(\"$group:$a\")\n" + text.substring(anchor.range.first); changed = true
        }
        if (changed) { build.writeText(text); log += "UPDATE build.gradle.kts" }
    }

    /** Adds the new class to the `@Module` nearest to it: the module in the same folder, else the closest one above, else the root module. */
    private fun wire(s: Schematic, n: Names, pkg: String, dir: File, log: MutableList<String>) {
        val src = sourceRoot()
        val modules = src.walkTopDown().filter { it.isFile && it.extension == "kt" && Regex("@Module\\b").containsMatchIn(it.readText()) }.toList()
        // the generated module itself is wired into its parent module's imports; everything else into the module of its own folder
        val own = if (s.kind == Schematic.Kind.MODULE || s.kind == Schematic.Kind.RESOURCE) File(dir, "${n.pascal}Module.kt") else null
        val candidates = generateSequence(if (own != null) dir.parentFile else dir) { it.parentFile.takeIf { p -> p.canonicalPath.startsWith(src.canonicalPath) && p.canonicalPath != src.parentFile.canonicalPath } }
        val target = candidates.firstNotNullOfOrNull { d -> modules.firstOrNull { it.parentFile == d && it != own } } ?: modules.firstOrNull { it != own && Regex("class\\s+AppModule\\b").containsMatchIn(it.readText()) } ?: return
        val (array, symbol) = when (s.kind) {
            Schematic.Kind.MODULE, Schematic.Kind.RESOURCE -> "imports" to "${n.pascal}Module"
            Schematic.Kind.CONTROLLER -> "controllers" to "${n.pascal}${s.name.replaceFirstChar { it.uppercase() }}"
            else -> "providers" to "${n.pascal}${s.name.replaceFirstChar { it.uppercase() }}"
        }
        val text = target.readText()
        val targetPkg = Regex("^package\\s+([\\w.]+)", RegexOption.MULTILINE).find(text)?.groupValues?.get(1)
        val updated = ModuleEdit.add(text, array, symbol, importFqn = if (targetPkg != pkg) "$pkg.$symbol" else null) ?: return
        target.writeText(updated); log += "UPDATE ${target.relativeTo(root).path}"
    }
}

/** Edits the arguments of `@Module(...)` as text: inserts `X::class` into `providers = [...]` and friends, creating the argument when missing. */
object ModuleEdit {
    fun add(source: String, array: String, symbol: String, importFqn: String?): String? {
        val start = Regex("@Module\\b").find(source)?.range?.last?.plus(1) ?: return null
        var text = source
        val item = "$symbol::class"
        if (text.contains(Regex("\\b" + Regex.escape(symbol) + "::class"))) return null
        if (start < text.length && text[start] == '(') {
            // find the matching close of the annotation arguments
            var depth = 0; var end = start
            while (end < text.length) { when (text[end]) { '(' -> depth++; ')' -> { depth--; if (depth == 0) break } }; end++ }
            val args = text.substring(start + 1, end)
            val arr = Regex("\\b$array\\s*=\\s*\\[([^\\]]*)]").find(args)
            val newArgs = if (arr != null) {
                val inner = arr.groupValues[1].trim().trimEnd(',')
                val multi = arr.groupValues[1].contains('\n')
                val replaced = if (inner.isEmpty()) "[$item]" else if (multi) "[${arr.groupValues[1].trimEnd().trimEnd(',')},\n        $item,\n    ]" else "[$inner, $item]"
                args.replaceRange(arr.range, "$array = $replaced")
            } else if (args.isBlank()) "$array = [$item]" else {
                val multi = args.contains('\n')
                if (multi) args.trimEnd().trimEnd(',') + ",\n    $array = [$item],\n" else "${args.trim()}, $array = [$item]"
            }
            text = text.replaceRange(start + 1, end, newArgs)
        } else text = text.substring(0, start) + "($array = [$item])" + text.substring(start)
        return if (importFqn != null) addImport(text, importFqn) else text
    }

    fun addImport(text: String, fqn: String): String {
        if (Regex("^import\\s+" + Regex.escape(fqn) + "\\s*$", RegexOption.MULTILINE).containsMatchIn(text)) return text
        val imports = Regex("^import\\s+.*$", RegexOption.MULTILINE).findAll(text).toList()
        return if (imports.isNotEmpty()) { val last = imports.last(); text.substring(0, last.range.last + 1) + "\nimport $fqn" + text.substring(last.range.last + 1) }
        else Regex("^package\\s+.*$", RegexOption.MULTILINE).find(text)?.let { text.substring(0, it.range.last + 1) + "\n\nimport $fqn" + text.substring(it.range.last + 1) } ?: "import $fqn\n$text"
    }
}
