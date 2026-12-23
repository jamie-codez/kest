@file:JvmName("ShutdownWorker")

package plat

import io.kest.core.Controller
import io.kest.core.Injectable
import io.kest.core.Kest
import io.kest.core.Module
import io.kest.core.OnApplicationShutdown
import io.kest.http.Get
import io.kest.http.http
import io.kest.http.netty.NettyHttpAdapter

/** Says how the application was stopped, so a test can read it from the output. Its close can be made to hang with env `HANG=1`. */
@Injectable
class ShutdownProbe : OnApplicationShutdown {
    override fun onApplicationShutdown(signal: String?) {
        println("PROBE closing (signal: ${signal ?: "none"})")
        if (System.getenv("HANG") == "1") Thread.sleep(60_000)
    }
}

@Controller("/ping")
class PingController {
    @Get fun ping(): String = "pong"
}

@Module(controllers = [PingController::class], providers = [ShutdownProbe::class])
class ShutdownAppModule

/** Started by [GracefulShutdownTest] as a child process. Argument `fail` makes the main thread throw before the server starts. */
fun main(args: Array<String>) {
    val app = Kest.run<ShutdownAppModule>(args)
    if ("fail" in args) error("boom")
    app.http(NettyHttpAdapter(port = System.getenv("PORT")?.toInt() ?: 8080))
    Thread.currentThread().join()
}
