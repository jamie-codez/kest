package notify

import io.kest.core.Kest
import io.kest.http.*
import io.kest.http.netty.NettyHttpAdapter
import io.kest.microservices.ClientsModule
import io.kest.microservices.microservice
import io.kest.microservices.nats.NatsOptions
import io.kest.microservices.nats.NatsServer

// Two services, one image: `notify.MainKt` runs the notifications service (HTTP and SSE, and it consumes the events),
// `notify.MainKt orders` runs the orders service (HTTP, and it publishes the events). Run several notifications instances behind a gateway.
//   PORT          HTTP port (default 8080)
//   NATS_URL      the broker (default nats://localhost:54240)
//   PG_URL, PG_USER, PG_PASSWORD   the database of the notifications service

fun main(args: Array<String>) {
    val natsUrl = env("NATS_URL", "nats://localhost:54240")
    val port = env("PORT", "8080").toInt()
    if (args.firstOrNull() == "orders") {
        val app = Kest.run<OrdersModule> { import(ClientsModule.register { client("NOTIFICATIONS", NatsOptions(natsUrl)) }) }
        app.http(NettyHttpAdapter(port))
    } else {
        val app = Kest.run<NotificationsModule> {
            import(ormModule(env("PG_URL", "jdbc:postgresql://localhost:55440/kest"), env("PG_USER", "kest"), env("PG_PASSWORD", "kest")))
        }
        app.http(NettyHttpAdapter(port))
        app.microservice(NatsServer(natsUrl))              // the events from the other services
    }
    Thread.currentThread().join()                           // keep the process up: the servers run on their own threads
}
