package io.kest.grpcdocs

import com.squareup.wire.schema.EnumType
import com.squareup.wire.schema.Field
import com.squareup.wire.schema.MessageType
import com.squareup.wire.schema.ProtoType
import com.squareup.wire.schema.Schema
import io.kest.core.Json
import io.kest.http.*
import io.kest.microservices.grpc.GrpcClient
import io.kest.microservices.grpc.ProtoSchema
import kotlin.reflect.typeOf

class GrpcDocsOptions {
    var title = "gRPC API"
    var description = ""
    var path = "/grpc-docs"
    /** The gRPC server the sandbox calls (through this application, because browsers cannot speak gRPC). Without it the page is documentation only. */
    var targetHost: String? = null
    var targetPort: Int = 0
    var sandbox = true
    /** Streams are cut after this many messages in the sandbox. */
    var maxStreamMessages = 50
    var timeoutSeconds = 10L
    /** Check a request before the sandbox proxies it, e.g. to require a login: throw to refuse. */
    var authorize: (HttpRequest) -> Unit = {}
}

/** The documentation model of a set of `.proto` files, as plain maps (also served as JSON at `<path>/schema.json`). */
object GrpcDescriber {
    fun describe(proto: ProtoSchema, title: String = "gRPC API", description: String = ""): Map<String, Any?> {
        val schema = proto.schema
        val services = proto.services().map { s ->
            mapOf("name" to s.name, "fullName" to s.type.toString(), "doc" to s.documentation.trim(), "rpcs" to s.rpcs.map { r ->
                val kind = when { r.requestStreaming && r.responseStreaming -> "bidi"; r.requestStreaming -> "clientStream"; r.responseStreaming -> "serverStream"; else -> "unary" }
                mapOf("name" to r.name, "doc" to r.documentation.trim(), "kind" to kind, "requestType" to r.requestType.toString(), "responseType" to r.responseType.toString(),
                    "request" to message(schema, r.requestType, 0, HashSet()), "response" to message(schema, r.responseType, 0, HashSet()),
                    "example" to example(schema, r.requestType, 0, HashSet()))
            })
        }
        return mapOf("title" to title, "description" to description, "services" to services)
    }

    private fun message(schema: Schema, t: ProtoType?, depth: Int, seen: Set<String>): Map<String, Any?>? {
        if (t == null) return null
        return when (val type = schema.getType(t)) {
            is MessageType -> mapOf("name" to t.toString(), "doc" to type.documentation.trim(), "fields" to type.fieldsAndOneOfFields.map { f -> field(schema, f, depth, seen + t.toString()) })
            is EnumType -> mapOf("name" to t.toString(), "enum" to type.constants.map { it.name })
            else -> null
        }
    }

    private fun field(schema: Schema, f: Field, depth: Int, seen: Set<String>): Map<String, Any?> {
        val t = f.type
        val map = t?.isMap == true
        val typeName = when { t == null -> "?"; map -> "map<${t.keyType}, ${t.valueType}>"; else -> t.toString() }
        val element = if (map) t!!.valueType else t
        val nested = if (element != null && !element.isScalar && depth < 4 && element.toString() !in seen) message(schema, element, depth + 1, seen) else null
        return mapOf("name" to f.name, "tag" to f.tag, "type" to typeName, "repeated" to f.isRepeated, "optional" to (f.label?.name == "OPTIONAL"), "doc" to f.documentation.trim(), "message" to nested)
    }

    /** A request skeleton: zero values for scalars, one element for lists, the first value of an enum. */
    private fun example(schema: Schema, t: ProtoType?, depth: Int, seen: Set<String>): Any? {
        if (t == null) return null
        if (t.isScalar) return when (t.toString()) {
            "string" -> ""; "bool" -> false; "bytes" -> ""; "double", "float" -> 0.0
            else -> 0
        }
        return when (val type = schema.getType(t)) {
            is EnumType -> type.constants.firstOrNull()?.name ?: ""
            is MessageType -> if (depth > 3 || t.toString() in seen) emptyMap<String, Any?>() else type.fieldsAndOneOfFields.associate { f ->
                val ft = f.type
                f.name to when {
                    ft?.isMap == true -> emptyMap<String, Any?>()
                    f.isRepeated -> listOf(example(schema, ft, depth + 1, seen + t.toString()))
                    else -> example(schema, ft, depth + 1, seen + t.toString())
                }
            }
            else -> emptyMap<String, Any?>()
        }
    }
}

/**
 * A documentation site for your gRPC services, generated from the `.proto` files you already load: every service and RPC with its comments, field tables, a request
 * skeleton, and (when you give it the server address) a sandbox that sends the request and shows the reply. Like trpc-ui, but for gRPC.
 * ```
 * val proto = ProtoSchema.load("protos/shop.proto")
 * container.http(adapter) { useGrpcDocs(proto) { title = "Shop gRPC API"; targetHost = "localhost"; targetPort = 5000 } }     // http://localhost:8080/grpc-docs
 * ```
 * The sandbox runs unary and server-streaming calls, and client-streaming calls from a list of requests; bidirectional streams are documented but not callable here.
 * Protect or disable it in production (`sandbox = false`, or `authorize`): it lets whoever opens the page call your gRPC server.
 */
fun HttpConfig.useGrpcDocs(proto: ProtoSchema, configure: GrpcDocsOptions.() -> Unit = {}) {
    val o = GrpcDocsOptions().apply(configure)
    val base = "/" + o.path.trim('/')
    val model by lazy { GrpcDescriber.describe(proto, o.title, o.description) }
    val client by lazy {
        val codec = container.get(Codec::class)
        GrpcClient(o.targetHost!!, o.targetPort, proto) { codec }
    }
    val canCall = o.sandbox && o.targetHost != null

    mount(HttpMethod.GET, base) { _ -> HttpResponse(200, mapOf("content-type" to "text/html; charset=utf-8"), PAGE.replace("{{base}}", base).replace("{{title}}", o.title.replace("<", "&lt;")).replace("{{sandbox}}", canCall.toString()).toByteArray()) }
    mount(HttpMethod.GET, "$base/schema.json") { _ -> HttpResponse(200, mapOf("content-type" to "application/json"), Json.stringify(model).toByteArray()) }
    if (canCall) mount(HttpMethod.POST, "$base/call") { ctx ->
        o.authorize(ctx.request)
        @Suppress("UNCHECKED_CAST") val body = try { Json.parseObject(String(ctx.request.body)) } catch (e: Exception) { throw BadRequestException("Expected JSON: {service, method, request, metadata}") }
        val service = body["service"] as? String ?: throw BadRequestException("Missing service"); val method = body["method"] as? String ?: throw BadRequestException("Missing method")
        val rpc = proto.services().firstOrNull { it.name == service || it.type.toString() == service }?.rpcs?.firstOrNull { it.name == method } ?: throw NotFoundException("No rpc $service/$method")
        @Suppress("UNCHECKED_CAST") val metadata = (body["metadata"] as? Map<String, Any?>).orEmpty().mapValues { it.value.toString() }
        @Suppress("UNCHECKED_CAST") val request = body["request"] as? Map<String, Any?> ?: emptyMap()
        val started = System.nanoTime()
        fun ok(payload: Any?) = HttpResponse(200, mapOf("content-type" to "application/json"), Json.stringify(mapOf("ok" to true, "ms" to (System.nanoTime() - started) / 1_000_000, "response" to payload)).toByteArray())
        fun failed(e: Throwable) = HttpResponse(200, mapOf("content-type" to "application/json"), Json.stringify(mapOf("ok" to false, "ms" to (System.nanoTime() - started) / 1_000_000, "error" to (e.message ?: e.javaClass.simpleName))).toByteArray())
        try {
            when {
                rpc.requestStreaming && rpc.responseStreaming -> throw BadRequestException("Bidirectional streams cannot be called from the sandbox")
                rpc.requestStreaming -> {
                    val items = (body["requests"] as? List<*>)?.map { it as Map<*, *> } ?: listOf(request)
                    ok(client.clientStream<Map<String, Any?>>(service, method, items, typeOf<Map<String, Any?>>(), java.time.Duration.ofSeconds(o.timeoutSeconds)))
                }
                rpc.responseStreaming -> {
                    val it = client.serverStream<Map<String, Any?>>(service, method, request, typeOf<Map<String, Any?>>(), java.time.Duration.ofSeconds(o.timeoutSeconds))
                    val out = ArrayList<Map<String, Any?>>(); while (it.hasNext() && out.size < o.maxStreamMessages) out += it.next()
                    ok(out)
                }
                else -> ok(client.unary<Map<String, Any?>>(service, method, request, typeOf<Map<String, Any?>>(), java.time.Duration.ofSeconds(o.timeoutSeconds), metadata))
            }
        } catch (e: HttpException) { throw e } catch (e: Throwable) { failed(e) }
    }
}

private const val PAGE = """<!doctype html><html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>{{title}}</title>
<style>
:root{--bg:#fff;--fg:#17181c;--mut:#6b7280;--line:#e5e7eb;--acc:#4560e6;--code:#f4f5f7}@media(prefers-color-scheme:dark){:root{--bg:#101114;--fg:#e8e9ec;--mut:#9aa0ab;--line:#272a31;--acc:#7d93ff;--code:#1a1c21}}
*{box-sizing:border-box}body{margin:0;font:14px/1.5 system-ui,sans-serif;background:var(--bg);color:var(--fg);display:grid;grid-template-columns:280px 1fr;min-height:100vh}
nav{border-right:1px solid var(--line);padding:16px;overflow:auto;position:sticky;top:0;height:100vh}nav h1{font-size:15px;margin:0 0 12px}nav h2{font-size:12px;text-transform:uppercase;letter-spacing:.06em;color:var(--mut);margin:16px 0 4px}
nav a{display:flex;gap:6px;align-items:center;padding:4px 8px;border-radius:6px;color:inherit;text-decoration:none;cursor:pointer}nav a:hover,nav a.on{background:var(--code)}
.tag{font:600 10px ui-monospace,monospace;padding:1px 5px;border-radius:4px;background:var(--code);color:var(--mut)}main{padding:28px 36px;max-width:980px}h3{margin:28px 0 8px}
code,pre,textarea,input{font:12.5px ui-monospace,SFMono-Regular,monospace}pre,textarea{background:var(--code);border:1px solid var(--line);border-radius:8px;padding:12px;margin:0;width:100%;overflow:auto;color:var(--fg)}textarea{min-height:140px;resize:vertical}
table{border-collapse:collapse;width:100%;margin:6px 0}td,th{border-bottom:1px solid var(--line);padding:5px 8px;text-align:left;vertical-align:top}th{color:var(--mut);font-weight:600;font-size:12px}
button{background:var(--acc);color:#fff;border:0;border-radius:8px;padding:8px 16px;font-weight:600;cursor:pointer}input{background:var(--code);color:var(--fg);border:1px solid var(--line);border-radius:6px;padding:6px 8px;width:100%}
.mut{color:var(--mut)}.err{color:#d33}.ok{color:#2a9d5c}details{margin:2px 0 2px 14px}summary{cursor:pointer}@media(max-width:760px){body{grid-template-columns:1fr}nav{position:static;height:auto}main{padding:16px}}
</style></head><body><nav id="nav"></nav><main id="main"><p class="mut">Loading…</p></main>
<script>
const BASE='{{base}}',SANDBOX={{sandbox}};let model,cur;const esc=s=>String(s).replace(/[&<>]/g,c=>({'&':'&amp;','<':'&lt;','>':'&gt;'}[c]));
const kindLabel={unary:'unary',serverStream:'server stream',clientStream:'client stream',bidi:'bidi stream'};
function fields(m,pad){if(!m)return'';if(m.enum)return'<div class="mut">enum: '+m.enum.map(esc).join(' | ')+'</div>';
 return '<table><tr><th>field</th><th>type</th><th>#</th><th></th></tr>'+m.fields.map(f=>'<tr><td><code>'+esc(f.name)+'</code></td><td><code>'+(f.repeated?'repeated ':'')+esc(f.type)+'</code>'+(f.message?'<details><summary class="mut">fields</summary>'+fields(f.message)+'</details>':'')+'</td><td>'+f.tag+'</td><td class="mut">'+esc(f.doc||'')+'</td></tr>').join('')+'</table>'}
function show(si,ri){cur={si,ri};const s=model.services[si],r=s.rpcs[ri];document.querySelectorAll('nav a').forEach(a=>a.classList.toggle('on',a.dataset.k==si+'.'+ri));
 const sandbox=SANDBOX&&r.kind!=='bidi'?'<h3>Try it</h3><div class="mut">metadata (one <code>name: value</code> per line)</div><textarea id="md" style="min-height:48px" placeholder="authorization: Bearer …"></textarea><div class="mut" style="margin-top:8px">request'+(r.kind==='clientStream'?' (a JSON array of messages)':'')+'</div><textarea id="req">'+esc(JSON.stringify(r.kind==='clientStream'?[r.example]:r.example,null,2))+'</textarea><p><button onclick="call()">Send</button> <span id="st" class="mut"></span></p><pre id="out" style="display:none"></pre>':(r.kind==='bidi'?'<p class="mut">Bidirectional streams are documented here but cannot be called from the sandbox.</p>':'<p class="mut">Sandbox off: give <code>targetHost</code> and <code>targetPort</code> to call this server from the page.</p>');
 document.getElementById('main').innerHTML='<div class="mut">'+esc(s.fullName)+'</div><h2 style="margin:4px 0">'+esc(r.name)+' <span class="tag">'+kindLabel[r.kind]+'</span></h2><p>'+esc(r.doc||s.doc||'')+'</p><h3>Request <code>'+esc(r.requestType)+'</code></h3>'+fields(r.request)+'<h3>Response <code>'+esc(r.responseType)+'</code></h3>'+fields(r.response)+sandbox}
async function call(){const s=model.services[cur.si],r=s.rpcs[cur.ri],st=document.getElementById('st'),out=document.getElementById('out');let req;try{req=JSON.parse(document.getElementById('req').value)}catch(e){st.textContent='Invalid JSON: '+e.message;st.className='err';return}
 const md={};document.getElementById('md').value.split('\n').forEach(l=>{const i=l.indexOf(':');if(i>0)md[l.slice(0,i).trim()]=l.slice(i+1).trim()});st.textContent='…';st.className='mut';
 const body={service:s.fullName,method:r.name,metadata:md};if(r.kind==='clientStream')body.requests=req;else body.request=req;
 try{const res=await fetch(BASE+'/call',{method:'POST',headers:{'content-type':'application/json'},body:JSON.stringify(body)});const j=await res.json();out.style.display='block';
  if(j.ok){st.textContent='OK · '+j.ms+' ms';st.className='ok';out.textContent=JSON.stringify(j.response,null,2)}else{st.textContent=(j.error?'Error · ':'HTTP '+res.status+' · ')+j.ms+' ms';st.className='err';out.textContent=j.error||j.message||JSON.stringify(j,null,2)}}catch(e){st.textContent=e.message;st.className='err'}}
fetch(BASE+'/schema.json').then(r=>r.json()).then(m=>{model=m;document.title=m.title;document.getElementById('nav').innerHTML='<h1>'+esc(m.title)+'</h1>'+(m.description?'<div class="mut">'+esc(m.description)+'</div>':'')+m.services.map((s,i)=>'<h2>'+esc(s.name)+'</h2>'+s.rpcs.map((r,j)=>'<a data-k="'+i+'.'+j+'" onclick="show('+i+','+j+')">'+esc(r.name)+' <span class="tag">'+kindLabel[r.kind]+'</span></a>').join('')).join('');
 if(m.services[0]&&m.services[0].rpcs[0])show(0,0);else document.getElementById('main').innerHTML='<p class="mut">No services found in the loaded .proto files.</p>'})</script></body></html>"""
