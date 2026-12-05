package tutorials.jobs

import io.kest.core.Container
import io.kest.core.Controller
import io.kest.core.Injectable
import io.kest.core.Kest
import io.kest.core.Module
import io.kest.http.*
import io.kest.json.jackson.JacksonJsonModule
import io.kest.queue.JobOptions
import io.kest.queue.Process
import io.kest.queue.Processor
import io.kest.queue.QueueModule
import io.kest.queue.QueueService
import io.kest.schedule.Interval
import io.kest.schedule.ScheduleModule
import io.kest.validation.NotBlank
import io.kest.validation.ValidationModule
import io.kest.validation.ValidationPipe
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

// NestJS "Background jobs with queues and scheduling": a request returns at once and a worker builds the report later.
// Retries and back-off are set per job. A scheduled task runs on its own clock and only enqueues work.

data class ReportRequest(@NotBlank val owner: String, val attempts: Int = 3)
data class ReportJob(val reportId: String, val owner: String)
data class ReportQueued(val reportId: String, val jobId: String)

/** Where reports end up. In a real app this is a table; the tutorial keeps it in memory. */
@Injectable
class ReportStore {
    val status = ConcurrentHashMap<String, String>()
    val built = CopyOnWriteArrayList<String>()
    val failuresSeen = AtomicInteger()
    val tries = ConcurrentHashMap<String, Int>()
}

@Injectable
@Processor("reports", concurrency = 2)
class ReportWorker(private val store: ReportStore) {
    /** Fails the first time for owners named "flaky", so the queue's retry is visible. */
    @Process("build")
    fun build(job: ReportJob) {
        val attempt = store.tries.merge(job.reportId, 1, Int::plus)!!
        if (job.owner == "flaky" && attempt == 1) {
            store.failuresSeen.incrementAndGet()
            error("the database was busy")
        }
        store.status[job.reportId] = "ready"
        store.built += job.reportId
    }
}

@Injectable
class ReportService(private val queues: QueueService, private val store: ReportStore) {
    fun request(owner: String, attempts: Int): ReportQueued {
        val reportId = "r-${System.nanoTime()}"
        store.status[reportId] = "queued"
        val jobId = queues.queue("reports").add(
            "build",
            ReportJob(reportId, owner),
            JobOptions(attempts = attempts, backoff = Duration.ofMillis(20)),
        )
        return ReportQueued(reportId, jobId)
    }

    fun status(id: String): String? = store.status[id]
}

/** Runs every 50 ms and only counts. Scheduled work should hand the heavy part to a queue, as the worker above does. */
@Injectable
class Housekeeping(private val store: ReportStore) {
    val ticks = AtomicInteger()
    @Interval(50, name = "housekeeping")
    fun sweep() { ticks.incrementAndGet() }
}

@Controller("/reports")
class ReportController(private val reports: ReportService) {
    @Post @HttpCode(202)
    fun request(@Body dto: ReportRequest): ReportQueued = reports.request(dto.owner, dto.attempts)

    @Get("/{id}")
    fun status(@PathParam("id") id: String): Map<String, String> =
        mapOf("id" to id, "status" to (reports.status(id) ?: throw NotFoundException("No report $id")))
}

@Module(
    imports = [JacksonJsonModule::class, ValidationModule::class],
    controllers = [ReportController::class],
    providers = [ReportStore::class, ReportWorker::class, ReportService::class, Housekeeping::class],
)
class JobsModule

fun jobsApp(): Container = Kest.create<JobsModule> {
    import(QueueModule.register { }, ScheduleModule.register())
}

fun Container.serveJobs(adapter: io.kest.http.HttpAdapter): RunningServer = http(adapter) {
    usePipes(ValidationPipe::class)
}
