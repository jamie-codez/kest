@file:JvmName("ClusterWorker")

package plat

import io.kest.core.Controller
import io.kest.http.*
import io.kest.core.Kest
import io.kest.core.Module
import io.kest.http.http
import io.kest.http.netty.NettyHttpAdapter

/** Answers with the process ID, so a test can see which worker served a request. Started by [ClusterTest] as a child process. */
@Controller("/pid")
class PidController {
    @Get fun pid(): String = ProcessHandle.current().pid().toString()
}

@Module(controllers = [PidController::class])
class ClusterAppModule

fun main(args: Array<String>) {
    val app = Kest.run<ClusterAppModule>(args)
    app.http(NettyHttpAdapter(port = System.getenv("PORT")?.toInt() ?: 8080))
    Thread.currentThread().join()
}
