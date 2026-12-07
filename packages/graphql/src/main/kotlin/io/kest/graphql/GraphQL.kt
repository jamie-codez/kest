package io.kest.graphql

import graphql.ExecutionInput
import graphql.ExecutionResult
import graphql.GraphQL
import graphql.schema.DataFetcher
import graphql.schema.idl.RuntimeWiring
import graphql.schema.idl.SchemaGenerator
import graphql.schema.idl.SchemaParser
import io.kest.core.*
import io.kest.http.*
import io.kest.core.Json
import kotlin.reflect.KClass
import kotlin.reflect.KType

/**
 * Marks a class as holding resolvers, the way `@Controller` marks routes: `@Resolver class UserResolver(private val users: UserService)`. No `@Injectable` needed; list it in a module's `providers`.
 * `@Authenticated` / `@Roles` on the class or on single methods protect them, exactly as on controllers.
 */
@Injectable
@Discoverable
@Target(AnnotationTarget.CLASS) @Retention(AnnotationRetention.RUNTIME)
annotation class Resolver(val value: String = "")

/**
 * Answers the `Query` field named [value] (default: the method name). Parameters are bound by NAME to the field's arguments:
 * `@Query fun user(id: String): User?` serves `user(id: "1")`.
 */
@Discoverable
@Target(AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class Query(val value: String = "")

/**
 * Serves the `Subscription` field named [value] (default: the method name). Return a `org.reactivestreams.Publisher` of the events; each is resolved against the
 * subscription's selection set and pushed to the client over WebSocket (`graphql-transport-ws`). [Topics] gives a ready-made publisher per topic.
 */
@Discoverable
@Target(AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class Subscription(val value: String = "")

@Discoverable
@Target(AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class Mutation(val value: String = "")

/** Resolves an entity of a federated type from the key fields another subgraph sent: `@ResolveReference("Product") fun product(id: String): Product? = products.find(id)`. Parameters bind by name to the representation's fields. */
@Discoverable
@Target(AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class ResolveReference(val value: String)

/** Computes [field] of object type [type] (e.g. `User.orders`). The first parameter is the parent object; others bind to the field's arguments. */
@Discoverable
@Target(AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class ResolveField(val type: String, val field: String = "")

/**
 * A batch loader, like the `DataLoader` of NestJS GraphQL apps: `@BatchLoader("authors") fun authors(ids: List<String>): List<Author?>` receives the keys asked for
 * while one request is being resolved, ALL AT ONCE, and returns one value per key in the same order (or a `Map<key, value>`).
 * A resolver asks for it with a parameter named after the loader: `@ResolveField("Post") fun author(post: Post, authors: DataLoader<String, Author?>) = authors.load(post.authorId)`,
 * so a list of 50 posts makes ONE call to `authors`, not 50. Each request has its own loaders, so values are never shared between users.
 */
@Discoverable
@Target(AnnotationTarget.FUNCTION) @Retention(AnnotationRetention.RUNTIME)
annotation class BatchLoader(val value: String)

class GraphQLOptions {
    /** The schema in GraphQL SDL. */
    var schema: String = ""
    var path: String = "/graphql"
    /** Serve the explorer page on `GET <path>` for browsers. */
    var explorer: Boolean = true
    /** Apply the application's global guards (authentication) to the endpoint. Default off: guard in resolvers or set this. */
    var applyGlobalGuards: Boolean = false
    /** Accept `graphql-transport-ws` subscriptions on the same path (a WebSocket upgrade to [path]). Needs the Netty engine. */
    var subscriptions: Boolean = true
    /** Longest chain of nested fields a query may have; deeper queries are refused with an error (0 = no limit). Stops `{ a { b { a { b ... } } } }` attacks on a public API. */
    var maxDepth: Int = 12
    /** Highest total of the fields a query selects (each field counts 1) before it is refused (0 = no limit). */
    var maxComplexity: Int = 1000
    /**
     * Build the generated schema from only these resolver classes, like NestJS `GraphQLSchemaFactory.create([...])`. Empty (the default) uses every resolver.
     * Only used when no [schema] is written.
     */
    var resolvers: List<kotlin.reflect.KClass<*>> = emptyList()
    /** Write the generated schema to this file when the app starts, like NestJS `autoSchemaFile`, so it can be reviewed or committed. Empty (the default) writes nothing. */
    var autoSchemaFile: String = ""
    internal val customScalars = LinkedHashMap<String, graphql.schema.GraphQLScalarType>()
    internal val middleware = ArrayList<(graphql.schema.DataFetchingEnvironment, () -> Any?) -> Any?>()
    internal val plugins = ArrayList<graphql.execution.instrumentation.Instrumentation>()
    internal val directives = LinkedHashMap<String, (Map<String, Any?>, graphql.schema.DataFetchingEnvironment, () -> Any?) -> Any?>()
    /** Extra entries for the response's `extensions` (a trace id, a request cost, ...), computed for every result. */
    var responseExtensions: ((graphql.ExecutionResult) -> Map<String, Any?>)? = null
    /** Serve this application as an Apollo Federation subgraph: adds `_service { sdl }` and `_entities`, and resolves `@key` types with `@ResolveReference` methods. */
    var federation: Boolean = false
    /**
     * Wraps every resolver call (`@Query`, `@Mutation`, `@Subscription`, `@ResolveField`): `middleware { env, next -> val t = nanoTime(); try { next() } finally { log(env.field.name, nanoTime() - t) } }`.
     * Several run in the order added, the first outermost. It sees the result and may change it or throw; it does not see plain property reads.
     */
    fun middleware(m: (graphql.schema.DataFetchingEnvironment, () -> Any?) -> Any?) { middleware += m }
    /** A graphql-java `Instrumentation`: tracing, metrics, persisted queries, field-level caching, and so on. */
    fun plugin(instrumentation: graphql.execution.instrumentation.Instrumentation) { plugins += instrumentation }
    /**
     * A schema directive that wraps the field it is put on. Declare it in the SDL (`directive @upper on FIELD_DEFINITION`), use it (`name: String @upper`), and implement it here:
     * `directive("upper") { args, env, next -> (next() as String).uppercase() }`. [args] are the arguments written at the use site (`@auth(role: "admin")`).
     */
    fun directive(name: String, handler: (args: Map<String, Any?>, env: graphql.schema.DataFetchingEnvironment, next: () -> Any?) -> Any?) { directives[name] = handler }
    /** A custom scalar for the SDL's `scalar Name`; the ready-made ones (`DateTime`, `Date`, `Long`, `BigDecimal`, `UUID`, `JSON`) need no registration. */
    fun scalar(type: graphql.schema.GraphQLScalarType) { customScalars[type.name] = type }
}

/**
 * Serves GraphQL: `container.http(adapter) { useGraphQL { schema = "type Query { hello: String }" } }`.
 * POST `{"query": "...", "variables": {...}, "operationName": "..."}`; GET with `?query=` also works.
 */
fun HttpConfig.useGraphQL(configure: GraphQLOptions.() -> Unit) {
    val o = GraphQLOptions().apply(configure)
    // no schema written: generate it from the resolvers and the classes they use (code-first)
    val sdl = o.schema.ifBlank {
        SdlGenerator.generate(container, o.resolvers).also {
            require(it.isNotBlank()) { "No schema given and no @Query, @Mutation or @Subscription methods found to generate one from" }
            if (o.autoSchemaFile.isNotBlank()) java.io.File(o.autoSchemaFile).also { f -> f.absoluteFile.parentFile?.mkdirs() }.writeText(it)
        }
    }
    val codec = container.get(Codec::class)
    val log = Logger("GraphQL")

    val loaders = container.methodsWith<BatchLoader>()

    /**
     * Builds an `@ArgsType` object from the arguments the request gave. Only the ones it gave are passed on, so a field left out takes its Kotlin default.
     */
    fun argsObject(t: KType, env: graphql.schema.DataFetchingEnvironment): Any? {
        val given = LinkedHashMap<String, Any?>()
        for (prop in gqlProps(t.classifier as KClass<*>)) {
            if (env.containsArgument(prop.sdlName)) env.getArgument<Any?>(prop.sdlName)?.let { given[prop.kotlinName] = toKotlinInput(it, prop.type) }
        }
        return codec.decode(Json.stringify(given).toByteArray(), t)
    }

    fun arguments(m: MethodRef, env: graphql.schema.DataFetchingEnvironment, parentFirst: Boolean): Array<Any?> {
        val out = arrayOfNulls<Any?>(m.params.size)
        m.params.forEachIndexed { i, p ->
            out[i] = when {
                parentFirst && i == 0 -> env.getSource<Any?>()
                p.type.classifier == graphql.schema.DataFetchingEnvironment::class -> env
                p.type.classifier == org.dataloader.DataLoader::class -> env.getDataLoader<Any, Any?>(p.name) ?: throw IllegalStateException("No @BatchLoader named '${p.name}'. Declared: ${loaders.joinToString { it.annotation.value }.ifEmpty { "none" }}")
                (p.type.classifier as? KClass<*>)?.java?.isAnnotationPresent(GqlArgs::class.java) == true -> argsObject(p.type, env)
                else -> gqlArgName(p).let { argName -> if (env.containsArgument(argName)) env.getArgument<Any?>(argName).let { v ->
                    if (v == null) null else codec.decode(Json.stringify(toKotlinInput(v, p.type)).toByteArray(), p.type)
                } else null }
            }
        }
        return out
    }

    val loaderThreads = Threads.executor()
    /** Fresh loaders for one request: their caches and batches live and die with it. */
    fun loaderRegistry() = org.dataloader.DataLoaderRegistry().also { reg ->
        for (b in loaders) reg.register(b.annotation.value, org.dataloader.DataLoaderFactory.newDataLoader<Any, Any?> { keys ->
            java.util.concurrent.CompletableFuture.supplyAsync({
                when (val r = runSuspend { b.invoke(keys.toList()) }) {
                    is Map<*, *> -> keys.map { r[it] }
                    is List<*> -> { require(r.size == keys.size) { "@BatchLoader ${b.annotation.value} returned ${r.size} values for ${keys.size} keys: it must return one per key, in order" }; r }
                    else -> throw IllegalStateException("@BatchLoader ${b.annotation.value} must return a List (one per key, in order) or a Map")
                }
            }, loaderThreads)
        })
    }

    val wiring = RuntimeWiring.newRuntimeWiring()
    // a field named differently from its property (`@GqlField(name = "full_name")`) reads that property; every other field reads its own name, as before
    wiring.codeRegistry(graphql.schema.GraphQLCodeRegistry.newCodeRegistry().defaultDataFetcher(graphql.schema.DataFetcherFactory<Any?> { factoryEnv ->
        val field = factoryEnv.fieldDefinition.name; val byName = graphql.schema.PropertyDataFetcher<Any?>(field)
        DataFetcher<Any?> { env -> val property = renamedProperty(env.getSource(), field); if (property != null) graphql.schema.PropertyDataFetcher<Any?>(property).get(env) else byName.get(env) }
    }))
    val guardCache = java.util.concurrent.ConcurrentHashMap<kotlin.reflect.KClass<*>, Guard>()
    @Suppress("UNCHECKED_CAST")
    fun guardOf(t: kotlin.reflect.KClass<*>): Guard = guardCache.getOrPut(t) { (container.getOrNull(t as kotlin.reflect.KClass<Any>) ?: builtinFor(t, container)) as? Guard ?: throw KestException("Guard ${t.qualifiedName} is not a provider") }
    /** Runs the guards on the resolver's class and method (`@Authenticated`, `@Roles`, `@UseGuards`) before it is called. */
    suspend fun guard(b: BoundMethod<*>, env: graphql.schema.DataFetchingEnvironment) {
        val guards = (b.handlers.guards + b.method.guards).distinct()
        if (guards.isEmpty()) return
        val http = env.graphQlContext.get<HttpContext>("kest.http") ?: throw UnauthorizedException("Authentication required")
        val exec = ExecutionContext(http, b.owner, b.method.name, b.method.metadata, b.handlers.metadata, type = "graphql")
        for (g in guards) {
            // a request-scoped guard is built for this request, from the request's scope, as the HTTP route pipeline does
            val guard = if (container.isRequestScopedType(g)) http.scope.get(g as kotlin.reflect.KClass<Any>) as Guard else guardOf(g)
            if (!guard.canActivate(exec)) throw ForbiddenException("Forbidden resource")
        }
    }
    fun fetcher(b: BoundMethod<*>, parent: Boolean) = DataFetcher<Any?> { env ->
        val base: () -> Any? = { runSuspend { guard(b, env); b.invoke(*arguments(b.method, env, parent)) }.takeIf { it != Unit } }
        o.middleware.foldRight(base) { m, next -> { m(env, next) } }()
    }
    for (b in container.methodsWith<Query>()) wiring.type("Query") { it.dataFetcher(b.annotation.value.ifEmpty { b.method.name }, fetcher(b, false)) }
    val subscriptionMethods = container.methodsWith<Subscription>()
    for (b in subscriptionMethods) wiring.type("Subscription") { it.dataFetcher(b.annotation.value.ifEmpty { b.method.name }, fetcher(b, false)) }
    for (b in container.methodsWith<Mutation>()) wiring.type("Mutation") { it.dataFetcher(b.annotation.value.ifEmpty { b.method.name }, fetcher(b, false)) }
    for (b in container.methodsWith<ResolveField>()) wiring.type(b.annotation.type) { it.dataFetcher(b.annotation.field.ifEmpty { b.method.name }, fetcher(b, true)) }

    // federation: the subgraph fields, appended to the schema the application wrote
    var schemaText = sdl
    if (o.federation) {
        val keyed = Regex("""type\s+(\w+)[^{]*@key""").findAll(sdl).map { it.groupValues[1] }.distinct().toList()
        val decl = listOf("key" to "directive @key(fields: String!, resolvable: Boolean = true) repeatable on OBJECT | INTERFACE", "extends" to "directive @extends on OBJECT | INTERFACE", "external" to "directive @external on OBJECT | FIELD_DEFINITION",
            "requires" to "directive @requires(fields: String!) on FIELD_DEFINITION", "provides" to "directive @provides(fields: String!) on FIELD_DEFINITION", "shareable" to "directive @shareable repeatable on FIELD_DEFINITION | OBJECT")
            .filter { (n, _) -> !Regex("directive\\s+@$n\\b").containsMatchIn(sdl) }.joinToString("\n") { it.second }
        schemaText = sdl + "\n" + decl + "\nscalar _Any\ntype _Service { sdl: String }\n" + (if (keyed.isEmpty()) "" else "union _Entity = ${keyed.joinToString(" | ")}\n") +
            "extend type Query { _service: _Service!" + (if (keyed.isEmpty()) "" else "  _entities(representations: [_Any!]!): [_Entity]!") + " }\n"
        o.scalar(graphql.schema.GraphQLScalarType.newScalar().name("_Any").coercing(object : graphql.schema.Coercing<Any, Any> {
            override fun serialize(r: Any): Any = r; override fun parseValue(i: Any): Any = i; override fun parseLiteral(i: Any): Any = Scalars.literal(i as graphql.language.Value<*>) ?: emptyMap<String, Any?>() }).build())
        wiring.type("Query") { it.dataFetcher("_service") { _ -> mapOf("sdl" to sdl) } }
        if (keyed.isNotEmpty()) {
            val refs = container.methodsWith<ResolveReference>().associateBy { it.annotation.value }
            wiring.type("Query") { it.dataFetcher("_entities") { env ->
                @Suppress("UNCHECKED_CAST") (env.getArgument<List<Map<String, Any?>>>("representations") ?: emptyList()).map { rep ->
                    val typeName = rep["__typename"]?.toString() ?: throw BadRequestException("A representation needs __typename")
                    val b = refs[typeName] ?: throw NotFoundException("No @ResolveReference(\"$typeName\") method")
                    val args = b.method.params.map { p -> rep[p.name]?.let { v -> codec.decode(Json.stringify(v).toByteArray(), p.type) } }.toTypedArray()
                    runSuspend { b.invoke(*args) }?.let { entity -> if (entity is Map<*, *>) entity + ("__typename" to typeName) else entity }
                } } }
        }
    }
    // custom directives wrap the field's data fetcher
    for ((dname, handler) in o.directives) wiring.directive(dname, object : graphql.schema.idl.SchemaDirectiveWiring {
        override fun onField(w: graphql.schema.idl.SchemaDirectiveWiringEnvironment<graphql.schema.GraphQLFieldDefinition>): graphql.schema.GraphQLFieldDefinition {
            val field = w.element; val coords = graphql.schema.FieldCoordinates.coordinates(w.fieldsContainer.name, field.name)
            val original = w.codeRegistry.getDataFetcher(coords, field)
            val args = w.appliedDirective?.arguments?.associate { it.name to it.getValue<Any?>() } ?: emptyMap()
            w.codeRegistry.dataFetcher(coords, DataFetcher<Any?> { env -> handler(args, env) { original.get(env) } })
            return field
        }
    })
    val registry = SchemaParser().parse(schemaText)
    // scalars declared in the SDL: yours first, then the ready-made ones
    for (name in registry.scalars().keys) {
        if (name in setOf("Int", "Float", "String", "Boolean", "ID")) continue
        val impl = o.customScalars[name] ?: Scalars.all[name] ?: throw KestException("The schema declares `scalar $name` but nothing implements it. Add `scalar(...)` to the GraphQL options (ready-made: ${Scalars.all.keys.joinToString()}).")
        wiring.scalar(impl)
    }
    // interfaces and unions: the concrete type is the object's class name, or its `__typename` entry when it is a map
    val typeResolver = graphql.schema.TypeResolver { env ->
        val obj = env.getObject<Any?>()
        val name = (obj as? Map<*, *>)?.get("__typename")?.toString() ?: obj?.javaClass?.let { k -> k.getAnnotation(GqlType::class.java)?.name?.ifEmpty { null } ?: k.simpleName }
        env.schema.getObjectType(name) ?: throw KestException("Cannot tell which GraphQL type ${obj?.javaClass?.name} is: name its class after the type, or return a map with a __typename entry")
    }
    for (name in registry.getTypes(graphql.language.InterfaceTypeDefinition::class.java).map { it.name } + registry.getTypes(graphql.language.UnionTypeDefinition::class.java).map { it.name }) wiring.type(name) { it.typeResolver(typeResolver) }
    val limits = o.plugins + listOfNotNull<graphql.execution.instrumentation.Instrumentation>(
        o.maxDepth.takeIf { it > 0 }?.let { graphql.analysis.MaxQueryDepthInstrumentation(it) },
        o.maxComplexity.takeIf { it > 0 }?.let { graphql.analysis.MaxQueryComplexityInstrumentation(it) })
    val builder = GraphQL.newGraphQL(SchemaGenerator().makeExecutableSchema(registry, wiring.build())).defaultDataFetcherExceptionHandler(KestExceptionHandler(log))
    if (limits.isNotEmpty()) builder.instrumentation(graphql.execution.instrumentation.ChainedInstrumentation(limits))
    val graphql = builder.build()

    fun run(query: String, variables: Map<String, Any?>, operation: String?, http: HttpContext? = null): HttpResponse {
        val input = ExecutionInput.newExecutionInput().query(query).variables(variables).dataLoaderRegistry(loaderRegistry()).also { b -> operation?.let(b::operationName) }
            .graphQLContext(if (http != null) mapOf("kest.http" to http) else emptyMap<String, Any>()).build()
        val result = graphql.execute(input)
        result.errors.forEach { log.debug("GraphQL error: ${it.message}") }
        val spec = result.toSpecification().toMutableMap()
        o.responseExtensions?.invoke(result)?.takeIf { it.isNotEmpty() }?.let { extra -> @Suppress("UNCHECKED_CAST") spec["extensions"] = ((spec["extensions"] as? Map<String, Any?>) ?: emptyMap()) + extra }
        return HttpResponse(200, mapOf("content-type" to "application/json"), Json.stringify(spec).toByteArray())
    }

    if (o.subscriptions && subscriptionMethods.isNotEmpty()) mountWebSocket(o.path, SubscriptionSocket(graphql, ::loaderRegistry, log) { session -> HttpContext(session.handshake, emptyMap(), codec) { container.newRequestScope() } })

    @Suppress("UNCHECKED_CAST")
    mount(HttpMethod.POST, o.path, o.applyGlobalGuards) { ctx ->
        val body = try { Json.parseObject(String(ctx.request.body)) } catch (e: Exception) { throw BadRequestException("The body must be JSON: {\"query\": \"...\"}") }
        run(body["query"] as? String ?: throw BadRequestException("Missing \"query\""), body["variables"] as? Map<String, Any?> ?: emptyMap(), body["operationName"] as? String, ctx)
    }
    mount(HttpMethod.GET, o.path, o.applyGlobalGuards) { ctx ->
        val q = ctx.request.query["query"]?.firstOrNull()
        when {
            q != null -> run(q, ctx.request.query["variables"]?.firstOrNull()?.let { Json.parseObject(it) } ?: emptyMap(), ctx.request.query["operationName"]?.firstOrNull(), ctx)
            o.explorer && ctx.request.header("accept")?.contains("text/html") == true -> HttpResponse(200, mapOf("content-type" to "text/html; charset=utf-8"), EXPLORER.replace("{{path}}", o.path).toByteArray())
            else -> throw BadRequestException("Pass ?query=...")
        }
    }
}

private const val EXPLORER = """<!doctype html><html><head><meta charset="utf-8"><title>GraphQL</title><meta name="viewport" content="width=device-width,initial-scale=1">
<style>body{font:15px system-ui,sans-serif;margin:0;display:grid;grid-template-columns:1fr 1fr;height:100vh}textarea,pre{margin:0;padding:16px;border:0;font:13px ui-monospace,monospace;overflow:auto}
textarea{resize:none;border-right:1px solid #ccc;outline:none}header{grid-column:1/3;padding:10px 16px;border-bottom:1px solid #ccc;display:flex;gap:12px;align-items:center}
button{padding:6px 16px;border-radius:6px;border:0;background:#4560e6;color:#fff;font-weight:600;cursor:pointer}</style></head><body>
<header><b>GraphQL explorer</b><button id="run">Run (Ctrl+Enter)</button><span id="ms"></span></header>
<textarea id="q" spellcheck="false">{ __typename }</textarea><pre id="out">Press Run.</pre>
<script>const q=document.getElementById('q'),out=document.getElementById('out');async function run(){const t=performance.now();
const r=await fetch('{{path}}',{method:'POST',headers:{'content-type':'application/json'},body:JSON.stringify({query:q.value})});
out.textContent=JSON.stringify(await r.json(),null,2);document.getElementById('ms').textContent=Math.round(performance.now()-t)+' ms'}
document.getElementById('run').onclick=run;q.addEventListener('keydown',e=>{if(e.key==='Enter'&&(e.ctrlKey||e.metaKey))run()})</script></body></html>"""

/** A named in-process topic per name, to publish events to GraphQL subscriptions: `topics.publish("orders", order)` and `@Subscription fun orderCreated() = topics.publisher<Order>("orders")`. One instance only: use a broker to cross processes. */
@Injectable
class Topics {
    private val topics = java.util.concurrent.ConcurrentHashMap<String, TopicImpl>()
    private class TopicImpl {
        val subscribers = java.util.concurrent.CopyOnWriteArrayList<org.reactivestreams.Subscriber<Any?>>()
    }
    fun publish(topic: String, event: Any?) { topics[topic]?.subscribers?.forEach { s -> runCatching { s.onNext(event) } } }
    fun subscribers(topic: String): Int = topics[topic]?.subscribers?.size ?: 0
    @Suppress("UNCHECKED_CAST")
    fun <T> publisher(topic: String): org.reactivestreams.Publisher<T> = org.reactivestreams.Publisher<T> { subscriber ->
        val t = topics.computeIfAbsent(topic) { TopicImpl() }
        val s = subscriber as org.reactivestreams.Subscriber<Any?>
        t.subscribers += s
        s.onSubscribe(object : org.reactivestreams.Subscription { override fun request(n: Long) {}; override fun cancel() { t.subscribers -= s } })
    }
}

/** The WebSocket side of subscriptions: the `graphql-transport-ws` protocol (connection_init, subscribe, next, complete, ping/pong). */
internal class SubscriptionSocket(private val graphql: GraphQL, private val loaders: () -> org.dataloader.DataLoaderRegistry, private val log: Logger, private val httpContext: (io.kest.http.WebSocketSession) -> HttpContext) : io.kest.http.WebSocketHandler {
    private val subscriptions = java.util.concurrent.ConcurrentHashMap<String, MutableMap<String, org.reactivestreams.Subscription>>()
    /** The context of each running operation, keyed by connection and operation id: it holds the request scope its guards were built in. */
    private val operations = java.util.concurrent.ConcurrentHashMap<String, HttpContext>()

    private fun endOperation(sessionId: String, id: String) { operations.remove("$sessionId/$id")?.disposeScope() }

    override fun onOpen(session: io.kest.http.WebSocketSession) { subscriptions[session.id] = java.util.concurrent.ConcurrentHashMap() }
    override fun onClose(session: io.kest.http.WebSocketSession) {
        subscriptions.remove(session.id)?.values?.forEach { runCatching { it.cancel() } }
        operations.keys.filter { it.startsWith("${session.id}/") }.forEach { key -> operations.remove(key)?.disposeScope() }
    }

    private fun send(s: io.kest.http.WebSocketSession, type: String, id: String? = null, payload: Any? = null) {
        val m = linkedMapOf<String, Any?>("type" to type); if (id != null) m["id"] = id; if (payload != null) m["payload"] = payload
        synchronized(s) { runCatching { s.send(Json.stringify(m)) } }
    }

    @Suppress("UNCHECKED_CAST")
    override fun onMessage(session: io.kest.http.WebSocketSession, text: String) {
        val msg = try { Json.parseObject(text) } catch (e: Exception) { session.close(4400, "Invalid message"); return }
        val id = msg["id"] as? String
        when (msg["type"]) {
            "connection_init" -> send(session, "connection_ack")
            "ping" -> send(session, "pong")
            "pong" -> {}
            "complete" -> id?.let { subscriptions[session.id]?.remove(it)?.cancel(); endOperation(session.id, it) }
            "subscribe" -> {
                val payload = msg["payload"] as? Map<String, Any?> ?: return session.close(4400, "Missing payload")
                if (id == null) return session.close(4400, "Missing id")
                val mine = subscriptions[session.id] ?: return
                if (mine.containsKey(id)) return session.close(4409, "Subscriber for $id already exists")
                // each operation has its own request scope: a request-scoped guard is built once for it, and the scope closes when it ends
                val http = httpContext(session)
                operations["${session.id}/$id"] = http
                val input = ExecutionInput.newExecutionInput().query(payload["query"] as? String ?: "").variables(payload["variables"] as? Map<String, Any?> ?: emptyMap())
                    .dataLoaderRegistry(loaders()).graphQLContext(mapOf("kest.http" to http)).also { b -> (payload["operationName"] as? String)?.let(b::operationName) }.build()
                val result = graphql.execute(input)
                val stream = try { result.getData<org.reactivestreams.Publisher<ExecutionResult>?>() } catch (e: Exception) { null }
                if (result.errors.isNotEmpty() || stream == null) {   // a query or mutation here, or a validation error: one answer, then done
                    if (stream == null && result.errors.isEmpty()) { send(session, "next", id, result.toSpecification()); send(session, "complete", id) }
                    else send(session, "error", id, result.errors.map { it.toSpecification() })
                    endOperation(session.id, id)
                    return
                }
                stream.subscribe(object : org.reactivestreams.Subscriber<ExecutionResult> {
                    override fun onSubscribe(s: org.reactivestreams.Subscription) { mine[id] = s; s.request(Long.MAX_VALUE) }
                    override fun onNext(er: ExecutionResult) { send(session, "next", id, er.toSpecification()) }
                    override fun onError(t: Throwable) { send(session, "error", id, listOf(mapOf("message" to (t.message ?: "error")))); mine.remove(id); endOperation(session.id, id) }
                    override fun onComplete() { send(session, "complete", id); mine.remove(id); endOperation(session.id, id) }
                })
            }
            else -> session.close(4400, "Unknown message type")
        }
    }
}

@Module(providers = [Topics::class], exports = [Topics::class])
class GraphQLModule


/** Turns what resolvers throw into GraphQL errors with a clean message and `extensions.code` / `extensions.status`: 401 -> UNAUTHENTICATED, 403 -> FORBIDDEN, validation -> BAD_USER_INPUT. */
internal class KestExceptionHandler(private val log: Logger) : graphql.execution.DataFetcherExceptionHandler {
    override fun handleException(p: graphql.execution.DataFetcherExceptionHandlerParameters): java.util.concurrent.CompletableFuture<graphql.execution.DataFetcherExceptionHandlerResult> {
        val e = generateSequence(p.exception) { it.cause?.takeIf { c -> c !== it } }.firstOrNull { it is HttpException } ?: p.exception
        val ext = LinkedHashMap<String, Any?>()
        val message = if (e is HttpException) {
            ext["status"] = e.status
            ext["code"] = when (e.status) { 401 -> "UNAUTHENTICATED"; 403 -> "FORBIDDEN"; 400, 422 -> "BAD_USER_INPUT"; 404 -> "NOT_FOUND"; 409 -> "CONFLICT"; 429 -> "TOO_MANY_REQUESTS"; else -> "INTERNAL_SERVER_ERROR" }
            if (e.details.isNotEmpty()) ext["details"] = e.details
            e.message ?: "Error"
        } else { log.error("Resolver ${p.path} failed: $e", e); io.kest.core.ErrorHooks.report(e, "graphql", mapOf("path" to p.path.toString())); ext["code"] = "INTERNAL_SERVER_ERROR"; "Internal server error" }
        val error = graphql.GraphqlErrorBuilder.newError().message(message).path(p.path).location(p.sourceLocation).extensions(ext).build()
        return java.util.concurrent.CompletableFuture.completedFuture(graphql.execution.DataFetcherExceptionHandlerResult.newResult().error(error).build())
    }
}
