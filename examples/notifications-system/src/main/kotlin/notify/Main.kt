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
//   HOST           the interface to listen on (default 127.0.0.1: a container sets 0.0.0.0 and the gateway reaches it on the network)
//   PORT           HTTP port (default 8080)
//   SERVICE_TOKEN  the token the gateway sends in x-service-token; without it every request is refused
//   NATS_URL, NATS_USER, NATS_PASSWORD   the broker and its account (default: the development account of the README's container).
//                  Anyone who can connect can read and inject events, so use a real account in production.
//   PG_URL, PG_USER, PG_PASSWORD   the database of the notifications service

fun main(args: Array<String>) {
    val natsUrl = env("NATS_URL", DEV_NATS_URL)
    val natsUser = env("NATS_USER", DEV_NATS_USER)
    val natsPassword = env("NATS_PASSWORD", DEV_NATS_PASSWORD)
    val host = env("HOST", "127.0.0.1")
    val port = env("PORT", "8080").toInt()
    if (args.firstOrNull() == "orders") {
        val app = Kest.run<OrdersModule> {
            import(ClientsModule.register { client("NOTIFICATIONS", NatsOptions(natsUrl, username = natsUser, password = natsPassword)) })
        }
        app.http(NettyHttpAdapter(port = port, host = host)) { useGuards(ServiceTokenGuard::class) }
    } else {
        val app = Kest.run<NotificationsModule> {
            import(ormModule(env("PG_URL", "jdbc:postgresql://localhost:55440/kest"), env("PG_USER", "kest"), env("PG_PASSWORD", "kest")))
        }
        app.http(NettyHttpAdapter(port = port, host = host)) { useGuards(ServiceTokenGuard::class) }
        app.microservice(NatsServer(natsUrl, username = natsUser, password = natsPassword))   // the events from the other services
    }
    Thread.currentThread().join()                           // keep the process up: the servers run on their own threads
}
