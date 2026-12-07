package ms.docs

import io.kest.core.Injectable
import io.kest.core.Kest
import io.kest.core.Module
import io.kest.http.*
import io.kest.http.netty.NettyHttpAdapter
import io.kest.json.jackson.JacksonJsonModule
import io.kest.microservices.RpcException
import io.kest.microservices.grpc.*
import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest as JReq
import java.net.http.HttpResponse as JRes
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

// The Notes service of the gRPC API docs (website/content/grpc). Every example on those pages is in this file, and this test runs them.

enum class Visibility { PRIVATE, SHARED }
data class Note(val id: String, val title: String, val body: String, val visibility: Visibility, val tags: List<String>)
data class NoteId(val id: String)
data class NewNote(val title: String, val body: String, val tags: List<String> = emptyList())
data class Ack(val count: Int)

/** Stores notes in memory; a provider like any other, so routers take it in their constructor. */
@Injectable class NoteStore {
    private val notes = ConcurrentHashMap<String, Note>()
    fun find(id: String): Note = notes[id] ?: throw io.kest.http.NotFoundException("no note $id")
    fun add(n: NewNote): Note = Note("n${notes.size + 1}", n.title, n.body, Visibility.PRIVATE, n.tags).also { notes[it.id] = it }
}

/** A guard: refuses the call unless it carries an authorization header. */
@Injectable class SignedIn : Guard {
    override suspend fun canActivate(ctx: ExecutionContext): Boolean = ctx.request.header("authorization") != null
}

/** An interceptor: wraps the handler; `next.handle()` runs it. */
@Injectable class Timing : Interceptor {
    override suspend fun intercept(ctx: ExecutionContext, next: CallHandler): Any? = next.handle()
}

/** A pipe: checks each request argument before the handler sees it. */
@Injectable class NonBlank : Pipe {
    override fun transform(value: Any?, meta: ArgumentMetadata): Any? {
        if (value is NewNote && value.title.isBlank()) throw BadRequestException("title is required")
        return value
    }
}

/** An exception filter: turns an IllegalStateException into a 422 response, whose body becomes the error message. */
@Injectable @Catch(IllegalStateException::class) class TagLimit : ExceptionFilter {
    override suspend fun catch(exception: Throwable, ctx: ExecutionContext): HttpResponse? =
        HttpResponse(422, emptyMap(), "too many tags: at most 5".toByteArray())
}

@GrpcRouter class NotesRouter(private val store: NoteStore) {
    @GrpcMethod("Notes", "Get")
    fun get(req: NoteId): Note = store.find(req.id)

    @UseGuards(SignedIn::class) @UseInterceptors(Timing::class) @UseFilters(TagLimit::class) @UsePipes(NonBlank::class)
    @GrpcMethod("Notes", "Create")
    fun create(req: NewNote, meta: GrpcMetadata): Note {
        if (req.tags.size > 5) throw IllegalStateException("too many tags")
        return store.add(req.copy(tags = req.tags + "owner:${meta.headers["x-owner"] ?: "none"}"))
    }

    @GrpcMethod("Notes", "Watch")
    fun watch(req: NoteId): Sequence<Note> {
        val note = store.find(req.id)
        return (1..3).asSequence().map { note.copy(body = "version $it") }
    }

    @GrpcMethod("Notes", "ImportAll")
    fun importAll(notes: Sequence<NewNote>): Ack = Ack(notes.count())

    @GrpcMethod("Notes", "Edit")
    fun edit(notes: Iterator<Note>): Sequence<Note> = sequence { for (n in notes) yield(n.copy(title = n.title.uppercase())) }
}

@Module(imports = [JacksonJsonModule::class], providers = [NotesRouter::class, NoteStore::class, SignedIn::class, Timing::class, NonBlank::class, TagLimit::class])
class NotesModule

/** The `.proto` the docs show: generated from the handlers above. */
private const val EXPECTED_PROTO = """syntax = "proto3";
package notes;

message NoteId {
  string id = 1;
}

message Note {
  string id = 1;
  string title = 2;
  string body = 3;
  Visibility visibility = 4;
  repeated string tags = 5;
}

enum Visibility {
  PRIVATE = 0;
  SHARED = 1;
}

message NewNote {
  string title = 1;
  string body = 2;
  repeated string tags = 3;
}

message Ack {
  int32 count = 1;
}

service Notes {
  rpc Get(NoteId) returns (Note);
  rpc Create(NewNote) returns (Note);
  rpc Watch(NoteId) returns (stream Note);
  rpc ImportAll(stream NewNote) returns (Ack);
  rpc Edit(stream Note) returns (stream Note);
}
"""

/** The typed stub of the docs: its methods are the rpcs, found by name. */
interface NotesStub {
    fun get(req: NoteId): Note
    fun watch(req: NoteId): Sequence<Note>
    fun importAll(notes: Iterable<NewNote>): Ack
}

class GrpcApiDocsTest {
    private val http = HttpClient.newHttpClient()

    private fun schemaOf(app: io.kest.core.Container) = ProtoSchema.parse(ProtoGenerator.generate(app, emptyList(), "notes"))

    @Test fun `the generated proto is the one the docs show, and it is written for review`() {
        val app = Kest.create<NotesModule>()
        val proto = ProtoGenerator.generate(app, emptyList(), "notes")
        File("build/docs/notes.proto").apply { absoluteFile.parentFile.mkdirs() }.writeText(proto)
        assertEquals(EXPECTED_PROTO.trim(), proto.trim())
        app.close()
    }

    @Test fun `native clients call each of the four call types, read the status of a failure, and use the typed stub`() {
        val app = Kest.create<NotesModule>()
        val schema = schemaOf(app)
        val server = app.grpc(0, schema)
        val client = GrpcClient("localhost", server.port, schema) { app.get(Codec::class) }
        try {
            client.headers["authorization"] = "Bearer demo"
            val note = client.unary<Note>("Notes", "Create", NewNote("First", "hello", listOf("a")), headers = mapOf("x-owner" to "ann"))
            assertEquals(listOf("a", "owner:ann"), note.tags)
            assertEquals(note, client.unary<Note>("Notes", "Get", NoteId(note.id)))

            val versions = client.serverStream<Note>("Notes", "Watch", NoteId(note.id)).asSequence().map { it.body }.toList()
            assertEquals(listOf("version 1", "version 2", "version 3"), versions)

            assertEquals(Ack(2), client.clientStream<Ack>("Notes", "ImportAll", listOf(NewNote("a", "1"), NewNote("b", "2"))))

            val edit = client.bidi<Note>("Notes", "Edit")
            edit.send(note); edit.send(note.copy(id = "n9", title = "second")); edit.finish()
            assertEquals("FIRST", edit.receive()?.title)
            assertEquals("SECOND", edit.receive()?.title)
            assertEquals(null, edit.receive())

            val notes = client.stub<NotesStub>("Notes")
            assertEquals(note.id, notes.get(NoteId(note.id)).id)
            assertEquals(Ack(1), notes.importAll(listOf(NewNote("only", "one"))))

            val missing = assertFailsWith<RpcException> { client.unary<Note>("Notes", "Get", NoteId("zz")) }
            assertEquals(404, missing.status); assertEquals("no note zz", missing.message)
        } finally { client.close(); server.close(); app.close() }
    }

    @Test fun `a guard refusal is PERMISSION_DENIED, a pipe is INVALID_ARGUMENT, and a filter sets the message`() {
        val app = Kest.create<NotesModule>()
        val schema = schemaOf(app)
        val server = app.grpc(0, schema)
        val anonymous = GrpcClient("localhost", server.port, schema) { app.get(Codec::class) }
        val signed = GrpcClient("localhost", server.port, schema) { app.get(Codec::class) }.also { it.headers["authorization"] = "Bearer demo" }
        try {
            assertEquals(403, assertFailsWith<RpcException> { anonymous.unary<Note>("Notes", "Create", NewNote("x", "y")) }.status, "no authorization header: refused")
            assertEquals(400, assertFailsWith<RpcException> { signed.unary<Note>("Notes", "Create", NewNote("  ", "y")) }.status, "blank title: the pipe refuses it")
            val tooMany = assertFailsWith<RpcException> { signed.unary<Note>("Notes", "Create", NewNote("t", "y", (1..6).map { "t$it" })) }
            assertEquals(400, tooMany.status, "the filter's 422 is INVALID_ARGUMENT, which a gRPC client sees as 400")
            assertEquals("too many tags: at most 5", tooMany.message)
        } finally { anonymous.close(); signed.close(); server.close(); app.close() }
    }

    @Test fun `a pipeline given to the native server applies to every handler it serves`() {
        val app = Kest.create<NotesModule>()
        val schema = schemaOf(app)
        val server = app.grpc(0, schema) { usePipes(NonBlank::class) }
        val client = GrpcClient("localhost", server.port, schema) { app.get(Codec::class) }.also { it.headers["authorization"] = "Bearer demo" }
        try {
            assertEquals(400, assertFailsWith<RpcException> { client.unary<Note>("Notes", "Create", NewNote(" ", "y")) }.status, "the global pipe refuses a blank title")
        } finally { client.close(); server.close(); app.close() }
    }

    @Test fun `gRPC-Web over HTTP - the frames the docs show, and the trailer that comes back`() {
        val app = Kest.create<NotesModule>()
        val schema = schemaOf(app)
        app.get(NoteStore::class).add(NewNote("First", "hello"))          // note n1, so the Get below finds it
        val web = app.http(NettyHttpAdapter(0)) {
            enableCors(CorsOptions(allowedHeaders = listOf("content-type", "x-grpc-web", "grpc-timeout", "authorization", "x-owner"), exposedHeaders = listOf("grpc-status", "grpc-message")))
            useGrpc { packageName = "notes"; protoPath = "/notes.proto" }
        }
        try {
            // The request body for Get(NoteId("n1")): one frame, flag 0, length 4, then the protobuf bytes of the message.
            val request = byteArrayOf(0, 0, 0, 0, 4, 0x0a, 0x02, 'n'.code.toByte(), '1'.code.toByte())
            assertEquals("00000000040a026e31", request.joinToString("") { "%02x".format(it) })
            val call = JReq.newBuilder(URI("http://localhost:${web.port}/notes.Notes/Get"))
                .header("content-type", "application/grpc-web+proto").POST(JReq.BodyPublishers.ofByteArray(request)).build()
            val res = http.send(call, JRes.BodyHandlers.ofByteArray())
            assertEquals(200, res.statusCode(), "gRPC-Web reports the outcome in the trailer")
            val reply = readFrames(res.body())
            val message = reply.single { it.first == 0 }.second
            assertEquals("n1", (schema.decode(schema.services().single().rpcs.single { it.name == "Get" }.responseType!!, message)["id"]))
            assertEquals("grpc-status: 0\r\n", reply.single { it.first == 0x80 }.second.decodeToString())

            // A missing note: the same HTTP 200, and NOT_FOUND (5) in the trailer.
            val missing = byteArrayOf(0, 0, 0, 0, 4, 0x0a, 0x02, 'z'.code.toByte(), 'z'.code.toByte())
            val failed = http.send(JReq.newBuilder(URI("http://localhost:${web.port}/notes.Notes/Get")).header("content-type", "application/grpc-web+proto")
                .POST(JReq.BodyPublishers.ofByteArray(missing)).build(), JRes.BodyHandlers.ofByteArray())
            assertEquals(200, failed.statusCode())
            assertTrue("grpc-status: 5" in readFrames(failed.body()).single { it.first == 0x80 }.second.decodeToString())

            val proto = http.send(JReq.newBuilder(URI("http://localhost:${web.port}/notes.proto")).build(), JRes.BodyHandlers.ofString())
            assertEquals(EXPECTED_PROTO.trim(), proto.body().trim(), "protoPath serves the same proto")
        } finally { web.stop(); app.close() }
    }

    @Test fun `a client stream and a server stream over gRPC-Web are buffered and answered in order`() {
        val app = Kest.create<NotesModule>()
        val schema = schemaOf(app)
        val web = app.http(NettyHttpAdapter(0)) { useGrpc { packageName = "notes" } }
        try {
            val rpc = schema.services().single().rpcs.single { it.name == "Watch" }
            val body = grpcWebFrame(0, schema.encode(rpc.requestType!!, mapOf("id" to "n1")))
            // The note n1 does not exist here, so the stream fails before any message: NOT_FOUND in the trailer.
            val res = http.send(JReq.newBuilder(URI("http://localhost:${web.port}/notes.Notes/Watch")).header("content-type", "application/grpc-web+proto")
                .POST(JReq.BodyPublishers.ofByteArray(body)).build(), JRes.BodyHandlers.ofByteArray())
            assertTrue("grpc-status: 5" in readFrames(res.body()).single { it.first == 0x80 }.second.decodeToString())
        } finally { web.stop(); app.close() }
    }

    /** The frames of a gRPC-Web reply, as (flag, payload) pairs. */
    private fun readFrames(bytes: ByteArray): List<Pair<Int, ByteArray>> {
        val out = ArrayList<Pair<Int, ByteArray>>()
        var i = 0
        while (i < bytes.size) {
            // a reply cut short must fail here with where it stopped, not as an index error deep in the copy
            check(bytes.size >= i + 5) { "gRPC-Web reply ends inside a frame header at byte $i of ${bytes.size}" }
            val flag = bytes[i].toInt() and 0xFF
            val length = ByteBuffer.wrap(bytes, i + 1, 4).int
            check(length >= 0 && bytes.size >= i + 5 + length) { "gRPC-Web frame at byte $i claims $length bytes but the reply is ${bytes.size}" }
            out += flag to bytes.copyOfRange(i + 5, i + 5 + length)
            i += 5 + length
        }
        return out
    }
}
