package io.kest.config

import io.kest.core.DynamicModule
import io.kest.core.Module
import io.kest.core.ProviderDef
import java.io.File
import java.util.Properties

class ConfigException(message: String) : RuntimeException(message)

/**
 * Injects one configuration value into a constructor parameter, converted to the parameter's type (Spring's `@Value`, NestJS `configService.get(...)`):
 * ```
 * @Injectable
 * class Mailer(@Value("mail.host") val host: String, @Value("mail.port", default = "587") val port: Int, @Value("mail.cc") val cc: List<String>?)
 * ```
 * A parameter with no default and a non-null type fails start-up with the key's name when the value is missing; a nullable parameter gets null.
 * Needs `ConfigModule.forRoot { ... }` imported, as any use of [ConfigService] does. Works in Kotlin and Java (the processor generates the lookup)
 * and in Scala and Groovy (read at start-up).
 */
@Target(AnnotationTarget.VALUE_PARAMETER)
@Retention(AnnotationRetention.RUNTIME)
annotation class Value(val value: String, val default: String = NONE) {
    companion object { const val NONE = "\u0000" }
}

class ConfigOptions {
    /** `.env` files; for a key in more than one, the first file listed wins (NestJS `envFilePath`). */
    var envFiles: List<String> = listOf(".env")
    var ignoreEnvFile = false
    /** Do not read the process environment. */
    var ignoreEnvVars = false
    /** NestJS `override`: values from `.env` files replace variables already set in the process environment (which win by default). */
    var override = false
    /** Replace `${OTHER}` in values with the value of OTHER. */
    var expandVariables = true
    /** Throw if any of these keys is missing: a quick form of [validate]. */
    var required: List<String> = emptyList()

    internal val loaders = ArrayList<() -> Map<String, Any?>>()
    internal var validator: ((Map<String, String>) -> Unit)? = null

    /**
     * Adds a source of values (lowest priority). Nested maps are flattened with dots, like NestJS `registerAs`:
     * `load { mapOf("database" to mapOf("port" to 5432)) }` is read as `database.port`.
     */
    fun load(vararg loader: () -> Map<String, Any?>) { loaders += loader }

    /** Reads a `.properties` file (skipped if missing). */
    fun properties(path: String) { loaders += { readProperties(path) } }

    /** Reads a YAML file (skipped if missing). Nested keys become dotted keys; scalar lists are readable with `getList`. */
    fun yaml(path: String) { loaders += { readTree(path, yamlMapper) } }

    /** Reads a JSON file (skipped if missing), flattened like [yaml]. */
    fun json(path: String) { loaders += { readTree(path, jsonMapper) } }

    /** Picks the reader from the extension: `.yaml`/`.yml`, `.json`, `.properties`, anything else is a `.env` style file. */
    fun file(path: String) {
        when (path.substringAfterLast('.', "").lowercase()) {
            "yaml", "yml" -> yaml(path)
            "json" -> json(path)
            "properties" -> properties(path)
            else -> envFiles = envFiles + path
        }
    }

    internal val factories = ArrayList<ConfigFactory<*>>()

    /** Adds namespaced, typed configuration objects (NestJS `registerAs`); inject them by token, see [ConfigFactory]. */
    fun register(vararg factory: ConfigFactory<*>) { factories += factory }

    /** Runs after loading; throw to stop startup with a clear message (NestJS `validate` / Joi schema). */
    fun validate(check: (Map<String, String>) -> Unit) { validator = check }
}

/**
 * NestJS `registerAs("database", () => ({ ... }))`: a typed configuration object built from the [ConfigService], injectable by token.
 * ```
 * val database = registerAs("database") { c -> DatabaseConfig(c.getOrThrow("db.url"), c.getAs("db.pool", 10)) }
 * ConfigModule.forRoot { yaml("app.yaml"); register(database) }
 *
 * @Injectable class Repo(@Inject("config:database") private val db: DatabaseConfig)
 * OrmModule.forRootAsync { r -> val db = r.get(database.token); postgres("main", db.url, ...) }
 * ```
 */
class ConfigFactory<T : Any>(val namespace: String, internal val build: (ConfigService) -> T) {
    val token: io.kest.core.Token<T> = io.kest.core.Token("config:$namespace")
}

fun <T : Any> registerAs(namespace: String, build: (ConfigService) -> T): ConfigFactory<T> = ConfigFactory(namespace, build)

/**
 * Typed access to configuration. Priority, highest first: process environment, `.env` files, loaders.
 * Keys are matched exactly; nested loader values use dotted keys (`database.port`).
 */
@io.kest.core.Provided   // registered by ConfigModule.forRoot at start-up, so a constructor can take it like NestJS's ConfigService
class ConfigService(private val values: Map<String, String>, private val prefix: String = "") {
    private fun k(key: String) = prefix + key
    /** An environment-style name wins: `app.port` is overridden by `APP_PORT`, the usual way to configure a deployed app. */
    fun get(key: String): String? = k(key).let { full -> values[full.uppercase().replace('.', '_').replace('-', '_')] ?: values[full] }
    fun getString(key: String, default: String): String = get(key) ?: default
    fun getInt(key: String): Int? = get(key)?.toIntOrNull()
    fun getInt(key: String, default: Int): Int = getInt(key) ?: default
    fun getLong(key: String, default: Long): Long = get(key)?.toLongOrNull() ?: default
    fun getDouble(key: String, default: Double): Double = get(key)?.toDoubleOrNull() ?: default
    fun getBoolean(key: String, default: Boolean): Boolean = get(key)?.lowercase()?.let { it == "true" || it == "1" || it == "yes" || it == "on" } ?: default

    /**
     * NestJS `configService.get<number>("PORT")`: `config.get<Int>("port")`, `get<String>("name")`, `get<Duration>("timeout")`, `get<List<Int>>("ports")`, `get<MyEnum>("mode")`.
     * Null when the key is missing; a value that does not convert is an error naming the key.
     */
    @kotlin.jvm.JvmName("getTyped")
    inline fun <reified T : Any> get(key: String): T? = convertType(key, kotlin.reflect.typeOf<T>())
    /** `config.get<Int>("port", 3000)`. */
    @kotlin.jvm.JvmName("getTypedOr")
    inline fun <reified T : Any> get(key: String, default: T): T = convertType(key, kotlin.reflect.typeOf<T>()) ?: default
    /** NestJS `configService.getOrThrow<number>("PORT")`. */
    @kotlin.jvm.JvmName("getOrThrowTyped")
    inline fun <reified T : Any> getOrThrow(key: String): T = convertType(key, kotlin.reflect.typeOf<T>()) ?: throw ConfigException("Missing required configuration '${prefix0(key)}'")
    @PublishedApi internal fun prefix0(key: String) = k(key)

    /** What `@Value` calls: the value of [key] converted to [type], else [default] (converted the same way), else null when [optional], else an error naming the key. */
    fun injected(key: String, type: kotlin.reflect.KType, default: String?, optional: Boolean): Any? {
        val source = if (default != null && get(key) == null) ConfigService(values + (k(key) to default), "") else this
        val found = source.convertType<Any>(if (source === this) key else k(key), type)
        return found ?: if (optional) null else throw ConfigException("Missing required configuration '${k(key)}' (needed by @Value)")
    }

    /** Java: `config.get("port", Integer.class)`. */
    fun <T : Any> get(key: String, type: Class<T>): T? = convert(key, type.kotlin)
    fun <T : Any> getOrThrow(key: String, type: Class<T>): T = convert(key, type.kotlin) ?: throw ConfigException("Missing required configuration '${k(key)}'")

    @PublishedApi @Suppress("UNCHECKED_CAST")
    internal fun <T : Any> convertType(key: String, type: kotlin.reflect.KType): T? {
        val cls = type.classifier as? kotlin.reflect.KClass<*> ?: throw ConfigException("Cannot convert configuration '${k(key)}' to $type")
        if (cls == List::class || cls == Set::class || cls == Collection::class) {
            val elem = type.arguments.firstOrNull()?.type
            val items = get(key)?.let { getList(key) } ?: return null
            val converted = items.map { convertValue(key, it, (elem?.classifier as? kotlin.reflect.KClass<*>) ?: String::class) }
            return (if (cls == Set::class) converted.toSet() else converted) as T
        }
        return convert(key, cls as kotlin.reflect.KClass<T>)
    }

    private fun convertValue(key: String, raw: String, type: kotlin.reflect.KClass<*>): Any = try {
        when {
            type == String::class -> raw; type == Int::class -> raw.trim().toInt(); type == Long::class -> raw.trim().toLong()
            type == Short::class -> raw.trim().toShort(); type == Byte::class -> raw.trim().toByte()
            type == Double::class -> raw.trim().toDouble(); type == Float::class -> raw.trim().toFloat()
            type == Boolean::class -> when (raw.trim().lowercase()) { "true", "1", "yes", "on" -> true; "false", "0", "no", "off" -> false; else -> throw NumberFormatException() }
            type == java.math.BigDecimal::class -> java.math.BigDecimal(raw.trim()); type == java.math.BigInteger::class -> java.math.BigInteger(raw.trim())
            type == java.time.Duration::class -> parseDuration(raw.trim())
            type == java.net.URI::class -> java.net.URI(raw.trim()); type == java.nio.file.Path::class -> java.nio.file.Path.of(raw.trim()); type == java.io.File::class -> java.io.File(raw.trim())
            type == java.util.UUID::class -> java.util.UUID.fromString(raw.trim())
            type == java.time.Instant::class -> java.time.Instant.parse(raw.trim())
            type == java.time.LocalDate::class -> java.time.LocalDate.parse(raw.trim())
            type.java.isEnum -> type.java.enumConstants.firstOrNull { (it as Enum<*>).name.equals(raw.trim(), ignoreCase = true) } ?: throw NumberFormatException()
            else -> throw ConfigException("Cannot convert configuration '${k(key)}' to ${type.simpleName}")
        }
    } catch (e: ConfigException) { throw e } catch (e: Exception) { throw ConfigException("Configuration '${k(key)}' is '$raw', which is not a valid ${type.simpleName}") }

    /** `30s`, `500ms`, `5m`, `2h`, `1d`, a plain number (seconds) or an ISO-8601 `PT30S`. */
    private fun parseDuration(s: String): java.time.Duration {
        if (s.startsWith("P", ignoreCase = true)) return java.time.Duration.parse(s)
        val m = Regex("^(\\d+(?:\\.\\d+)?)\\s*(ms|s|m|h|d)?$").matchEntire(s) ?: throw NumberFormatException()
        val n = m.groupValues[1].toDouble()
        val ms = when (m.groupValues[2]) { "ms" -> n; "m" -> n * 60_000; "h" -> n * 3_600_000; "d" -> n * 86_400_000; else -> n * 1000 }
        return java.time.Duration.ofMillis(ms.toLong())
    }

    /** NestJS `getOrThrow`. */
    fun getRequired(key: String): String = get(key) ?: throw ConfigException("Missing required configuration '${k(key)}'")
    /** NestJS `configService.getOrThrow("DATABASE_URL")`. */
    fun getOrThrow(key: String): String = getRequired(key)

    /** NestJS `configService.get<number>("PORT")`: the value converted to [T] (`String`, `Int`, `Long`, `Double`, `Boolean`, `List<String>`), or null when missing. A value that does not convert is an error naming the key. */
    inline fun <reified T : Any> getAs(key: String): T? = convert(key, T::class)
    inline fun <reified T : Any> getAs(key: String, default: T): T = convert(key, T::class) ?: default
    /** Like [getAs], failing when the key is missing: `config.getOrThrowAs<Int>("db.port")`. */
    inline fun <reified T : Any> getOrThrowAs(key: String): T = convert(key, T::class) ?: throw ConfigException("Missing required configuration '$key'")

    @PublishedApi @Suppress("UNCHECKED_CAST")
    internal fun <T : Any> convert(key: String, type: kotlin.reflect.KClass<T>): T? {
        val raw = get(key) ?: return null
        if (type == List::class) return getList(key) as T
        return convertValue(key, raw, type) as T
    }

    /**
     * Binds a whole section to a class, like `@Inject(databaseConfig.KEY)` or `registerAs`: `config.bind<DbSettings>("database")` reads
     * `database.host`, `database.port`... into a data class (names are matched case-insensitively and `snake_case` equals `camelCase`).
     */
    inline fun <reified T : Any> bind(namespace: String = ""): T = bindTo(T::class.java, namespace)
    fun <T : Any> bindTo(type: Class<T>, namespace: String = ""): T {
        val section = if (namespace.isEmpty()) this else namespace(namespace)
        val tree = LinkedHashMap<String, Any?>()
        for ((k, v) in section.asMap()) {
            val parts = k.split('.').map(::camel)
            var node = tree
            for (p in parts.dropLast(1)) {
                @Suppress("UNCHECKED_CAST")
                node = (node[p] as? LinkedHashMap<String, Any?>) ?: LinkedHashMap<String, Any?>().also { node[p] = it }
            }
            node[parts.last()] = v
        }
        return try { binder.convertValue(tree, type) } catch (e: IllegalArgumentException) { throw ConfigException("Cannot bind '${namespace.ifEmpty { "<root>" }}' to ${type.simpleName}: ${e.cause?.message ?: e.message}") }
    }
    private fun camel(s: String) = s.lowercase().replace(Regex("[_-]([a-z0-9])")) { it.groupValues[1].uppercase() }

    fun getList(key: String, separator: Char = ','): List<String> = get(key)?.split(separator)?.map { it.trim() }?.filter { it.isNotEmpty() } ?: emptyList()

    /** `config.namespace("database").getInt("port")` reads `database.port`. */
    fun namespace(name: String) = ConfigService(values, "$prefix$name.")

    fun asMap(): Map<String, String> = if (prefix.isEmpty()) values else values.filterKeys { it.startsWith(prefix) }.mapKeys { it.key.removePrefix(prefix) }
}

/** `imports = [ConfigModule::class]` plus `Kest.run<AppModule> { import(ConfigModule.forRoot { ... }) }`. [ConfigService] is then injectable everywhere. */
@Module(global = true)
class ConfigModule {
    companion object {
        @JvmStatic fun register(configure: ConfigOptions.() -> Unit = {}): DynamicModule = forRoot(configure)
        @JvmStatic fun forRootAsync(configure: ConfigOptions.(io.kest.core.Resolver) -> Unit): DynamicModule =
            DynamicModule.async(ConfigModule::class, listOf(ConfigService::class)) { r -> forRoot { configure(r) } }
        @JvmStatic fun registerAsync(configure: ConfigOptions.(io.kest.core.Resolver) -> Unit): DynamicModule = forRootAsync(configure)
        @JvmStatic fun forRoot(configure: ConfigOptions.() -> Unit = {}): DynamicModule {
            val options = ConfigOptions().apply(configure)
            val service = ConfigService(load(options))
            return DynamicModule(ConfigModule::class, listOf(ProviderDef(type = ConfigService::class, factory = { service })) +
                options.factories.map { f -> ProviderDef(type = Any::class, token = f.token, factory = { f.build(service) }) })
        }

        /**
         * NestJS `ConfigModule.forFeature(registerAs(...))`: a feature module registers its own namespaced config. It is built from the [ConfigService]
         * when first needed, so (unlike NestJS) there is no initialisation-order caveat.
         */
        @JvmStatic fun forFeature(vararg factories: ConfigFactory<*>): DynamicModule = DynamicModule(ConfigModule::class,
            factories.map { f -> ProviderDef(type = Any::class, token = f.token, factory = { r -> f.build(r.get(ConfigService::class)) }) })

        @JvmStatic fun forRoot(configure: java.util.function.Consumer<ConfigOptions>): DynamicModule = forRoot { configure.accept(this) }

        /** Loads and validates without a container: handy in `main` before the app starts. */
        @JvmStatic fun load(o: ConfigOptions): Map<String, String> {
            val merged = LinkedHashMap<String, String>()
            o.loaders.forEach { l -> flatten("", l(), merged) }
            val fromFiles = LinkedHashMap<String, String>()
            if (!o.ignoreEnvFile) o.envFiles.reversed().forEach { fromFiles.putAll(readEnvFile(it)) }   // reversed, so the first file listed wins
            if (o.override) { if (!o.ignoreEnvVars) merged.putAll(System.getenv()); merged.putAll(fromFiles) }
            else { merged.putAll(fromFiles); if (!o.ignoreEnvVars) merged.putAll(System.getenv()) }
            val result = if (o.expandVariables) merged.mapValues { (_, v) -> expand(v, merged) } else merged
            o.required.firstOrNull { it !in result }?.let { throw ConfigException("Missing required configuration '$it'") }
            o.validator?.invoke(result)
            return result
        }

        private fun flatten(prefix: String, map: Map<String, Any?>, out: MutableMap<String, String>) {
            for ((k, v) in map) when (v) {
                null -> {}
                is Map<*, *> -> @Suppress("UNCHECKED_CAST") flatten("$prefix$k.", v as Map<String, Any?>, out)
                is List<*> -> {
                    // `key` = comma-joined scalars (for getList), `key.0`, `key.1`... for each element, objects flattened below it
                    if (v.all { it !is Map<*, *> && it !is List<*> }) out["$prefix$k"] = v.filterNotNull().joinToString(",")
                    v.forEachIndexed { i, e -> flatten("$prefix$k.", mapOf(i.toString() to e), out) }
                }
                else -> out["$prefix$k"] = v.toString()
            }
        }

        private fun expand(v: String, all: Map<String, String>): String = Regex("\\$\\{([A-Za-z_][A-Za-z0-9_.]*)(:-([^}]*))?}").replace(v) { m ->
            all[m.groupValues[1]] ?: m.groupValues[3]
        }
    }
}

internal fun readEnvFile(path: String): Map<String, String> {
    val f = File(path); if (!f.isFile) return emptyMap()
    val out = LinkedHashMap<String, String>()
    for (raw in f.readLines()) {
        val line = raw.trim()
        if (line.isEmpty() || line.startsWith("#")) continue
        val eq = line.indexOf('='); if (eq <= 0) continue
        val key = line.substring(0, eq).trim().removePrefix("export ").trim()
        var value = line.substring(eq + 1).trim()
        if (value.length >= 2 && (value.first() == '"' && value.last() == '"' || value.first() == '\'' && value.last() == '\'')) {
            value = value.substring(1, value.length - 1).let { if (line.substring(eq + 1).trim().first() == '"') it.replace("\\n", "\n") else it }
        } else value = value.substringBefore(" #").trim()
        out[key] = value
    }
    return out
}

internal fun readProperties(path: String): Map<String, Any?> {
    val f = File(path); if (!f.isFile) return emptyMap()
    val p = Properties().also { props -> f.inputStream().use { props.load(it) } }
    return p.stringPropertyNames().associateWith { p.getProperty(it) }
}

private val binder by lazy {
    com.fasterxml.jackson.databind.ObjectMapper().registerModule(com.fasterxml.jackson.module.kotlin.KotlinModule.Builder().build())
        .configure(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)
        .configure(com.fasterxml.jackson.databind.MapperFeature.ACCEPT_CASE_INSENSITIVE_PROPERTIES, true)
        .configure(com.fasterxml.jackson.databind.DeserializationFeature.ACCEPT_SINGLE_VALUE_AS_ARRAY, true)
        .findAndRegisterModules()
}
private val yamlMapper by lazy { com.fasterxml.jackson.databind.ObjectMapper(com.fasterxml.jackson.dataformat.yaml.YAMLFactory()) }
private val jsonMapper by lazy { com.fasterxml.jackson.databind.ObjectMapper() }

@Suppress("UNCHECKED_CAST")
internal fun readTree(path: String, mapper: com.fasterxml.jackson.databind.ObjectMapper): Map<String, Any?> {
    val f = File(path); if (!f.isFile || f.length() == 0L) return emptyMap()
    val root = try { mapper.readValue(f, Any::class.java) } catch (e: Exception) { throw ConfigException("Cannot parse $path: ${e.message?.lineSequence()?.first()}") }
    return when (root) {
        null -> emptyMap()
        is Map<*, *> -> root as Map<String, Any?>
        else -> throw ConfigException("$path must contain an object at the top level")
    }
}

/** NestJS `ConditionalModule.registerWhen(Module, "FEATURE_ON")`: the module is only registered when the condition holds. */
object ConditionalModule {
    /** Registers [module] unless the config key is `false`/`0`/`no`/`off` or missing (when [defaultOn] is false). Reads the environment and `.env` files like [ConfigModule.forRoot] does. */
    @JvmStatic @JvmOverloads fun registerWhen(module: DynamicModule, key: String, defaultOn: Boolean = true, options: ConfigOptions.() -> Unit = {}): DynamicModule =
        registerWhen(module) { cfg -> cfg.get(key)?.lowercase()?.let { it !in setOf("false", "0", "no", "off") } ?: defaultOn }

    /** Registers [module] when [condition] holds for the loaded configuration. */
    @JvmStatic fun registerWhen(module: DynamicModule, condition: (ConfigService) -> Boolean): DynamicModule {
        val on = condition(ConfigService(ConfigModule.load(ConfigOptions())))
        return if (on) module else DynamicModule(module.module, emptyList(), emptyList(), emptyList(), module.global)
    }
}
