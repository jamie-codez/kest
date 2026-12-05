package tutorials.pm

import io.kest.core.Container
import io.kest.core.Controller
import io.kest.core.Injectable
import io.kest.core.Kest
import io.kest.core.Module
import io.kest.http.*
import io.kest.json.jackson.JacksonJsonModule
import io.kest.validation.*
import java.util.concurrent.BlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

// NestJS "Project management API with live updates": projects and tasks, and a board that streams every change
// over server-sent events. A reconnecting browser sends Last-Event-ID and gets the events it missed.

data class ProjectDto(@NotBlank @MaxLength(120) val name: String)
data class TaskDto(@NotBlank @MaxLength(200) val title: String)
data class TaskPatch(@Pattern("todo|doing|done") val status: String)
data class Project(val id: String, val name: String)
data class Task(val id: String, val projectId: String, val title: String, val status: String)
data class ChangeEvent(val seq: Long, val type: String, val task: Task)

@Injectable
class BoardStore {
    private val seq = AtomicLong(0)
    private val projects = ConcurrentHashMap<String, Project>()
    private val tasks = ConcurrentHashMap<String, Task>()
    private val log = ConcurrentHashMap<String, MutableList<ChangeEvent>>()
    private val listeners = ConcurrentHashMap<String, CopyOnWriteArrayList<BlockingQueue<ChangeEvent>>>()

    fun createProject(name: String): Project = Project("p${projects.size + 1}", name).also { projects[it.id] = it }
    fun project(id: String): Project = projects[id] ?: throw NotFoundException("No project $id")

    fun createTask(projectId: String, title: String): Task {
        project(projectId)
        return Task("t-${seq.incrementAndGet()}", projectId, title, "todo").also { tasks[it.id] = it; publish("task.created", it) }
    }

    fun moveTask(taskId: String, status: String): Task {
        val current = tasks[taskId] ?: throw NotFoundException("No task $taskId")
        return current.copy(status = status).also { tasks[taskId] = it; publish("task.updated", it) }
    }

    /** Events after [afterSeq] for a project, then every new one, until the subscriber stops reading. */
    fun subscribe(projectId: String, afterSeq: Long): Pair<List<ChangeEvent>, BlockingQueue<ChangeEvent>> {
        project(projectId)
        val queue = LinkedBlockingQueue<ChangeEvent>()
        synchronized(this) {
            listeners.getOrPut(projectId) { CopyOnWriteArrayList() } += queue
            val missed = log[projectId].orEmpty().filter { it.seq > afterSeq }
            return missed to queue
        }
    }

    fun unsubscribe(projectId: String, queue: BlockingQueue<ChangeEvent>) { listeners[projectId]?.remove(queue) }

    private fun publish(type: String, task: Task) {
        synchronized(this) {
            val event = ChangeEvent(seq.incrementAndGet(), type, task)
            log.getOrPut(task.projectId) { CopyOnWriteArrayList() } += event
            listeners[task.projectId].orEmpty().forEach { it.add(event) }
        }
    }
}

@Controller("/projects")
class ProjectController(private val board: BoardStore) {
    @Post @HttpCode(201)
    fun create(@Body dto: ProjectDto): Project = board.createProject(dto.name)

    @Post("/{id}/tasks") @HttpCode(201)
    fun addTask(@PathParam("id") id: String, @Body dto: TaskDto): Task = board.createTask(id, dto.title)

    @Patch("/tasks/{taskId}")
    fun move(@PathParam("taskId") taskId: String, @Body patch: TaskPatch): Task = board.moveTask(taskId, patch.status)

    /** The board's live feed. `Last-Event-ID` (sent by the browser on reconnect) replays what was missed. */
    @Get("/{id}/events")
    fun events(@PathParam("id") id: String, @Header("last-event-id", defaultValue = "0") lastId: Long): ResponseStream {
        board.project(id)   // refuse an unknown project here, before the stream has started
        return SseStream { out ->
            val (missed, queue) = board.subscribe(id, lastId)
            try {
                missed.forEach { out.send(ServerSentEvent(encode(it), it.type, it.seq.toString())) }
                while (true) {
                    val next = queue.poll(15, TimeUnit.SECONDS)
                    if (next == null) out.comment("keep-alive") else out.send(ServerSentEvent(encode(next), next.type, next.seq.toString()))
                }
            } finally {
                board.unsubscribe(id, queue)
            }
        }
    }

    private fun encode(e: ChangeEvent) = """{"seq":${e.seq},"task":{"id":"${e.task.id}","title":"${e.task.title}","status":"${e.task.status}"}}"""
}

@Module(imports = [JacksonJsonModule::class, ValidationModule::class], controllers = [ProjectController::class], providers = [BoardStore::class])
class ProjectBoardModule

fun projectBoardApp(): Container = Kest.create<ProjectBoardModule> {}

fun Container.serveBoard(adapter: io.kest.http.HttpAdapter): RunningServer = http(adapter) {
    usePipes(ValidationPipe::class)
}
