package io.kest.ksp

import com.google.devtools.ksp.getDeclaredFunctions
import com.google.devtools.ksp.getAllSuperTypes
import com.google.devtools.ksp.getDeclaredProperties
import com.google.devtools.ksp.isPublic
import com.google.devtools.ksp.symbol.KSAnnotated
import com.google.devtools.ksp.symbol.KSAnnotation
import com.google.devtools.ksp.symbol.KSClassDeclaration
import com.google.devtools.ksp.symbol.KSFunctionDeclaration
import com.google.devtools.ksp.symbol.KSType

const val MODULE = "io.kest.core.Module"
const val INJECTABLE = "io.kest.core.Injectable"
const val CONTROLLER = "io.kest.core.Controller"
const val PROVIDED = "io.kest.core.Provided"

/** A constructor parameter (or `by inject()` property) the container must satisfy. */
class Dep(
    val name: String,
    val type: KSClassDeclaration,
    val hasDefault: Boolean,
    val nullable: Boolean,
    val lazy: Boolean,        // `by inject()` property: validated for visibility, but not a constructor arg / not part of cycles
    val token: String? = null,   // `@Inject("name")`: resolved by token at runtime, not checked against the module graph
    val typeText: String = "",   // the parameter type as source, for the cast on a token lookup
    /** A Kotlin expression that builds the value (`@InjectRepository`), instead of asking the container for a provider. */
    val expr: String? = null,
    /** A `ForwardRef<T>` parameter: T is checked for visibility but resolved on first use, so it is left out of the cycle check. */
    val forward: Boolean = false,
) {
    /** May be absent from the container without it being a compile error. */
    val optional: Boolean get() = hasDefault || nullable
}

/** How one handler parameter is filled: PARAM | QUERY | HEADER | BODY | REQUEST | CONTEXT. */
class ParamInfo(val kind: String, val name: String, val type: KSType, val default: String? = null, val optional: Boolean = type.isMarkedNullable, val groups: List<String> = emptyList(), val objectBinding: Boolean = false, /** Pipe classes named on the parameter (`@PathParam("id", ParseIntPipe::class)`). */ val pipes: List<String> = emptyList())

class RouteInfo(
    val fn: KSFunctionDeclaration,
    val method: String,       // GET, POST, ...
    val path: String,
    val params: List<ParamInfo>,
    val returnType: KSType?,  // null when the function returns Unit/void
    val sse: Boolean = false, // @Sse: the result is streamed as server-sent events
)

class ProviderInfo(
    val decl: KSClassDeclaration,
    val binds: List<KSClassDeclaration>,
    val scope: String,        // "SINGLETON" | "TRANSIENT"
    val deps: List<Dep>,
    val basePath: String? = null,          // non-null only for @Controller classes
    val host: String = "",                  // @Controller(host = ...)
    val routes: List<RouteInfo> = emptyList(),
    /** Source of the factory body when the provider is not built by calling its constructor (generated repositories). */
    val factory: String? = null,
) {
    val fqn: String get() = decl.fqn
    /** Every type this provider can be requested as. */
    val keys: List<KSClassDeclaration> get() = listOf(decl) + binds
}

class ModuleInfo(
    val decl: KSClassDeclaration,
    val imports: List<KSClassDeclaration>,
    val providers: List<ProviderInfo>,
    val controllers: List<ProviderInfo>,
    val exports: List<KSClassDeclaration>,
    val global: Boolean,
    val forwardImports: List<KSClassDeclaration> = emptyList(),
) {
    val fqn: String get() = decl.fqn
    val allProviders: List<ProviderInfo> get() = providers + controllers
}

val KSClassDeclaration.fqn: String get() = qualifiedName?.asString() ?: simpleName.asString()

fun KSAnnotated.annotation(fqn: String): KSAnnotation? =
    annotations.firstOrNull { it.annotationType.resolve().declaration.qualifiedName?.asString() == fqn }
        // a stereotype: an annotation that is itself annotated @Injectable (like Spring's @Component), e.g. `@Resolver`
        ?: if (fqn == INJECTABLE) (annotations.firstNotNullOfOrNull { a -> a.annotationType.resolve().declaration.annotations.firstOrNull { it.annotationType.resolve().declaration.qualifiedName?.asString() == INJECTABLE } }
            // @Repository on a class is a stereotype of @Injectable too (on an interface it is the ORM repository, handled before this check)
            ?: annotations.firstOrNull { it.annotationType.resolve().declaration.qualifiedName?.asString() == ORM_REPOSITORY }) else null

fun KSAnnotation.arg(name: String): Any? = arguments.firstOrNull { it.name?.asString() == name }?.value

fun KSAnnotation.classList(name: String): List<KSClassDeclaration> = when (val v = arg(name)) {
    is List<*> -> v.mapNotNull { (it as? KSType)?.declaration as? KSClassDeclaration }
    is KSType -> listOfNotNull(v.declaration as? KSClassDeclaration)      // Java: `@A(Foo.class)` is a single value, not an array
    else -> emptyList()
}

fun KSAnnotation.bool(name: String): Boolean = arg(name) as? Boolean ?: false

fun KSAnnotation.string(name: String): String = arg(name) as? String ?: ""
fun KSAnnotation.int(name: String, default: Int): Int = (arg(name) as? Number)?.toInt() ?: default
fun KSAnnotation.long(name: String, default: Long = 0): Long = (arg(name) as? Number)?.toLong() ?: default
fun KSAnnotation.strings(name: String): List<String> = when (val v = arg(name)) { is List<*> -> v.map { it.toString() }; is String -> listOf(v); else -> emptyList() }

/** A Kotlin string literal for [s]. */
fun kstr(s: String): String = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"").replace("$", "\\$").replace("\n", "\\n").replace("\r", "\\r").replace("\t", "\\t") + "\""

/** Renders a type as compilable source: fully qualified, with type arguments and nullability. */
/**
 * False for a type that cannot be written in source: an unresolved (error) type, or one with such an argument. The compiler infers these for expression-bodied
 * handlers such as `fun f() = mapOf("a" to 1, "b" to "x")` (the value type is an intersection). Generated code then declares no result type, and the value is encoded by what it is at run time.
 */
fun KSType.isDenotable(): Boolean = !isError && declaration.qualifiedName != null && arguments.all { a -> a.type?.resolve()?.isDenotable() ?: true }

/**
 * True for `kotlin.Lazy<T>`. KSP sometimes hands back a Java or not-yet-resolved type whose declaration has no qualified name, so the
 * written name is checked too: a relation declared `Lazy<List<X>>` must never be treated as a plain list.
 */
fun KSType.isLazyType(): Boolean {
    val q = declaration.qualifiedName?.asString()
    if (q == "kotlin.Lazy") return true
    if (q != null && q != "kotlin.Lazy" && !isError) return false
    return declaration.simpleName.asString() == "Lazy" || toString().let { it.startsWith("Lazy<") || it.contains("Lazy<") && isError }
}

fun KSType.render(): String {
    val d = declaration
    val base = d.qualifiedName?.asString() ?: d.simpleName.asString()
    val args = if (arguments.isEmpty()) "" else arguments.joinToString(", ", "<", ">") { a -> a.type?.resolve()?.render() ?: "*" }
    return base + args + if (isMarkedNullable) "?" else ""
}

fun joinPaths(base: String, path: String): String =
    "/" + (base.split('/') + path.split('/')).filter { it.isNotEmpty() }.joinToString("/")

private const val HTTP = "io.kest.http."
private val HTTP_METHODS = mapOf(HTTP + "Get" to "GET", HTTP + "Post" to "POST", HTTP + "Put" to "PUT", HTTP + "Patch" to "PATCH", HTTP + "Delete" to "DELETE", HTTP + "Sse" to "GET")
private val PARAM_KINDS = mapOf(
    HTTP + "PathParam" to "PARAM", HTTP + "QueryParam" to "QUERY", HTTP + "Header" to "HEADER", HTTP + "Body" to "BODY",
    HTTP + "Cookie" to "COOKIE", HTTP + "FormFile" to "FILE", HTTP + "FormFiles" to "FILES",
)

/** A type bound from a whole query string or path as one object (a data class), not a single scalar. */
private fun isObjectType(t: KSType): Boolean {
    val d = t.declaration as? KSClassDeclaration ?: return false
    val q = d.qualifiedName?.asString() ?: return false
    return d.classKind == com.google.devtools.ksp.symbol.ClassKind.CLASS && !q.startsWith("kotlin.") && !q.startsWith("java.")
}

private fun isPrincipal(t: KSType): Boolean {
    val d = t.declaration as? KSClassDeclaration ?: return false
    return d.qualifiedName?.asString() == HTTP + "Principal" || d.getAllSuperTypes().any { it.declaration.qualifiedName?.asString() == HTTP + "Principal" }
}

/** Finds @Get/@Post/... functions on a controller and works out how each parameter is bound. */
fun buildRoutes(decl: KSClassDeclaration, report: (String) -> Unit): List<RouteInfo> =
    decl.getDeclaredFunctions().mapNotNull { fn ->
        val (httpMethod, ann) = HTTP_METHODS.entries.firstNotNullOfOrNull { (fqn, m) -> fn.annotation(fqn)?.let { m to it } }
            ?: return@mapNotNull null
        val where = "${decl.fqn}.${fn.simpleName.asString()}"
        val params = fn.parameters.mapNotNull { p ->
            val t = p.type.resolve()
            val bound = PARAM_KINDS.entries.firstNotNullOfOrNull { (fqn, kind) -> p.annotation(fqn)?.let { kind to it } }
            val typeName = t.declaration.qualifiedName?.asString()
            val custom = p.annotations.firstNotNullOfOrNull { a ->
                val ad = a.annotationType.resolve().declaration as? KSClassDeclaration ?: return@firstNotNullOfOrNull null
                val pd = ad.annotation(HTTP + "ParamDecorator") ?: return@firstNotNullOfOrNull null
                val resolver = pd.classList("resolver").firstOrNull() ?: return@firstNotNullOfOrNull null
                resolver.fqn to (renderAnnotationOrNull(a) ?: run { report("$where: the annotation @${ad.simpleName.asString()} has an argument the processor cannot copy into generated code"); "null" })
            }
            when {
                // a parameter decorator of your own: the annotation names a resolver
                custom != null -> ParamInfo("CUSTOM", custom.first, t, default = custom.second, optional = t.isMarkedNullable)
                bound != null && bound.first == "BODY" -> ParamInfo("BODY", bound.second.string("value"), t, groups = p.annotation(HTTP + "Validated")?.classList("groups")?.map { it.fqn } ?: emptyList())
                bound != null -> ParamInfo(bound.first, bound.second.string("value").ifBlank { p.name?.asString() ?: "" }, t,
                    objectBinding = bound.second.string("value").isEmpty() && (bound.first == "QUERY" || bound.first == "PARAM") && isObjectType(t),
                    pipes = bound.second.classList("pipes").map { it.fqn },
                    groups = p.annotation(HTTP + "Validated")?.classList("groups")?.map { it.fqn } ?: emptyList(),
                    default = if (bound.first == "FILE" || bound.first == "FILES") ((bound.second.arg("maxSize") as? Number)?.toLong() ?: 2097152L).toString()      // the size limit
                        else bound.second.string("defaultValue").takeIf { it.isNotEmpty() && it != "\u0000" },
                    // Java has no `T?`: a parameter annotated @Nullable (any package) is optional.
                    optional = t.isMarkedNullable || p.annotations.any { it.shortName.asString() == "Nullable" })
                p.annotation(HTTP + "Ip") != null -> ParamInfo("IP", "", t)
                p.annotation(HTTP + "Response") != null || typeName == HTTP + "RawResponse" ->
                    ParamInfo("RESPONSE", if (p.annotation(HTTP + "Response")?.arg("passthrough") == true) "passthrough" else "", t)
                p.annotation(HTTP + "Request") != null && typeName != HTTP + "HttpContext" -> ParamInfo("REQUEST", "", t)
                // A parameter typed Principal (or a subtype such as JwtPrincipal) receives the authenticated caller.
                isPrincipal(t) -> ParamInfo("PRINCIPAL", "", t)
                typeName == HTTP + "Session" -> ParamInfo("SESSION", "", t)
                typeName == HTTP + "HttpRequest" -> ParamInfo("REQUEST", "", t)
                typeName == HTTP + "HttpContext" -> ParamInfo("CONTEXT", "", t)
                else -> { report("$where: parameter '${p.name?.asString()}' needs @PathParam, @QueryParam, @Header, @Cookie, @Ip, @FormFile or @Body"); null }
            }
        }
        val ret = fn.returnType?.resolve()
        val isUnit = ret == null || ret.declaration.qualifiedName?.asString() == "kotlin.Unit"
        RouteInfo(fn, httpMethod, ann.string("value"), params, if (isUnit) null else ret, sse = fn.annotation(HTTP + "Sse") != null)
    }.toList()

/** Enum-typed annotation args come back as a KSType (KSP1) or KSClassDeclaration entry (KSP2); handle both. */
fun KSAnnotation.enumName(name: String, default: String): String = when (val v = arg(name)) {
    is KSType -> v.declaration.simpleName.asString()
    is KSClassDeclaration -> v.simpleName.asString()
    null -> default
    else -> v.toString().substringAfterLast('.')
}

/** Builds the dependency list of a provider from its primary constructor and `by` -delegated properties. */
fun buildProvider(decl: KSClassDeclaration, report: (String) -> Unit): ProviderInfo {
    if (decl.classKind == com.google.devtools.ksp.symbol.ClassKind.INTERFACE && decl.annotation(ORM_REPOSITORY) != null) {
        // A @Repository interface: the processor generates `<Name>_Impl(orm)`; the Orm instance comes from the container.
        return ProviderInfo(decl, emptyList(), "SINGLETON", emptyList(), factory = (decl.packageName.asString().let { if (it.isEmpty()) "" else "$it." }) + "${decl.simpleName.asString()}_Impl(r.get(io.kest.orm.Orm::class))")
    }
    val inj = decl.annotation(INJECTABLE)
    val binds = inj?.classList("binds") ?: emptyList()
    val scope = inj?.enumName("scope", "SINGLETON") ?: "SINGLETON"

    val deps = ArrayList<Dep>()
    // Java classes have no primary constructor: use the public constructor with the most parameters.
    val ctor = decl.primaryConstructor ?: decl.declarations.filterIsInstance<com.google.devtools.ksp.symbol.KSFunctionDeclaration>()
        .filter { it.simpleName.asString() == "<init>" && it.isPublic() }.maxByOrNull { it.parameters.size }
    ctor?.parameters?.forEach { p ->
        val t = p.type.resolve()
        val target = t.declaration as? KSClassDeclaration
        val injectRepo = p.annotation("io.kest.orm.InjectRepository")
        if (injectRepo != null && target != null) {
            val entity = injectRepo.classList("entity").firstOrNull()
            val entityAnn = entity?.entityAnn()
            val kind = when (target.fqn) { "io.kest.orm.sql.Repository" -> "io.kest.orm.sql.SqlRepositories"; "io.kest.orm.mongo.MongoRepository" -> "io.kest.orm.mongo.MongoRepositories"; else -> null }
            val arg = t.arguments.firstOrNull()?.type?.resolve()?.declaration as? KSClassDeclaration
            when {
                entity == null || entityAnn == null -> report("${decl.fqn}: @InjectRepository on '${p.name?.asString()}' must name an @Entity class")
                kind == null -> report("${decl.fqn}: '${p.name?.asString()}' has @InjectRepository, so its type must be Repository<${entity.simpleName.asString()}> (io.kest.orm.sql, for SQL data sources) or MongoRepository<${entity.simpleName.asString()}> (io.kest.orm.mongo)")
                arg != null && arg.fqn != entity.fqn -> report("${decl.fqn}: '${p.name?.asString()}' is declared as ${target.simpleName.asString()}<${arg.simpleName.asString()}> but @InjectRepository names ${entity.simpleName.asString()}")
                else -> {
                    val written = injectRepo.string("connection")          // as written: the token key, see repositoryToken
                    val conn = written.ifBlank { entityAnn.string("connection") }
                    val meta = (entity.packageName.asString().let { if (it.isEmpty()) "" else "$it." }) + entity.simpleName.asString() + "_Entity"
                    // an `OrmModule.forFeature` that the class's module can see provides the repository (overridable under
                    // repositoryToken(Entity::class)); otherwise the repository is built here, so no forFeature is needed
                    deps += Dep(p.name!!.asString(), target, hasDefault = false, nullable = false, lazy = false,
                        expr = "(r.getOrNull(io.kest.orm.repositoryToken(${entity.fqn}::class, ${kstr(written)})) as? ${target.fqn}<${entity.fqn}>) ?: $kind.of(r.get(io.kest.orm.Orm::class), $meta, ${kstr(conn)})")
                }
            }
            return@forEach
        }
        val value = p.annotation("io.kest.config.Value")
        if (value != null) {
            val key = value.string("value"); val dflt = value.string("default").takeIf { it != "\u0000" }
            val text = t.makeNotNullable().render()
            deps += Dep(p.name!!.asString(), target ?: decl, hasDefault = false, nullable = t.isMarkedNullable, lazy = false,
                expr = "(r.get(io.kest.config.ConfigService::class).injected(${kstr(key)}, kotlin.reflect.typeOf<$text>(), ${dflt?.let { kstr(it) } ?: "null"}, ${t.isMarkedNullable}) as $text${if (t.isMarkedNullable) "?" else ""})")
        } else if (target?.fqn == "io.kest.core.ForwardRef") {
            val inner = t.arguments.firstOrNull()?.type?.resolve()?.declaration as? KSClassDeclaration
            if (inner == null) report("${decl.fqn}: '${p.name?.asString()}' is a ForwardRef of a type Kest cannot inject")
            else deps += Dep(p.name!!.asString(), inner, hasDefault = false, nullable = false, lazy = false, forward = true,
                expr = "io.kest.core.ForwardRef { r.get(${inner.fqn}::class) }")
        } else if (target == null) {
            report("${decl.fqn}: constructor parameter '${p.name?.asString()}' has a type Kest cannot inject")
        } else {
            deps += Dep(p.name!!.asString(), target, hasDefault = p.hasDefault, nullable = t.isMarkedNullable, lazy = false,
                token = p.annotation("io.kest.core.Inject")?.string("value"), typeText = t.makeNotNullable().render())
        }
    }
    // `private val tokens: TokenService by inject()`: we can see the declared type, not the initializer.
    decl.getDeclaredProperties().filter { it.isDelegated() }.forEach { prop ->
        val t = prop.type.resolve()
        val target = t.declaration as? KSClassDeclaration ?: return@forEach
        // Ignore delegates that are clearly not injection (lazy { }, etc.): only types the user marks injectable count.
        if (target.annotation(INJECTABLE) != null || target.annotation(CONTROLLER) != null || target.classKind == com.google.devtools.ksp.symbol.ClassKind.INTERFACE) {
            deps += Dep(prop.simpleName.asString(), target, hasDefault = false, nullable = false, lazy = true)
        }
    }
    val controller = decl.annotation(CONTROLLER)
    return ProviderInfo(
        decl, binds, scope, deps,
        basePath = controller?.let { versionedPath(it.string("version"), it.string("value")) },
        host = controller?.string("host") ?: "",
        routes = if (controller != null) buildRoutes(decl, report) else emptyList(),
    )
}

/** `versionedPath("v1", "users")` is `/v1/users`. An empty version leaves the path as written. */
internal fun versionedPath(version: String, path: String): String {
    val v = version.trim('/').ifEmpty { return path }
    val rest = path.trim('/')
    return if (rest.isEmpty()) "/$v" else "/$v/$rest"
}

/** Loads a module from either source or a compiled library (BINARY-retention annotations are readable). */
fun loadModule(decl: KSClassDeclaration, report: (String) -> Unit): ModuleInfo? {
    val a = decl.annotation(MODULE) ?: return null
    fun providersOf(names: String) = a.classList(names).mapNotNull { c ->
        if (c.annotation(INJECTABLE) == null && c.annotation(CONTROLLER) == null && c.annotation(ORM_REPOSITORY) == null) {
            report("${decl.fqn}: '${c.fqn}' is listed in '$names' but is not annotated with @Injectable, @Controller or @Repository")
            null
        } else buildProvider(c, report)
    }
    return ModuleInfo(
        decl = decl,
        imports = a.classList("imports"),
        providers = providersOf("providers"),
        controllers = providersOf("controllers"),
        exports = a.classList("exports"),
        global = a.bool("global"),
        forwardImports = a.classList("forwardImports"),
    )
}
