package store

import io.kest.core.Kest
import io.kest.core.Module
import io.kest.apidocs.useDocs
import io.kest.http.http
import io.kest.http.netty.NettyHttpAdapter
import io.kest.json.jackson.JacksonJsonModule
import io.kest.orm.OrmModule
import io.kest.orm.mongo.mongo
import io.kest.orm.mysql.mysql
import io.kest.orm.postgres.postgres
import io.kest.validation.ValidationModule
import io.kest.validation.ValidationPipe
import store.auth.AuthGuard
import store.auth.AuthModule
import store.catalog.CatalogModule
import store.data.DataModule
import store.orders.OrdersModule
import store.users.UsersModule

@Module(imports = [OrmModule::class, DataModule::class, AuthModule::class, UsersModule::class, CatalogModule::class, OrdersModule::class, JacksonJsonModule::class, ValidationModule::class])
class AppModule

fun env(name: String, default: String) = System.getenv(name) ?: default

/** Three databases of three kinds in one application. Defaults match the containers used by the tests. */
fun ormModule() = OrmModule.forRoot {
    synchronize = true
    postgres("main", env("PG_URL", "jdbc:postgresql://localhost:55432/kest"), env("PG_USER", "kest"), env("PG_PASSWORD", "kest"))
    mysql("reports", env("MYSQL_URL", "jdbc:mysql://localhost:53306/kest?allowPublicKeyRetrieval=true&useSSL=false"), env("MYSQL_USER", "root"), env("MYSQL_PASSWORD", "kest"))
    mongo("events", env("MONGO_URI", "mongodb://localhost:57017/?replicaSet=rs0"), database = "kest")
}

fun main() {
    val app = Kest.run<AppModule> { import(ormModule()) }
    app.http(NettyHttpAdapter(port = env("PORT", "8080").toInt())) {
        usePipes(ValidationPipe::class)
        useGuards(AuthGuard::class)
        useDocs {
            title = "Kest Store API"
            version = "1.0.0"
            description = "A small shop built with Kest: users and orders in PostgreSQL, an audit log in MySQL, events in MongoDB."
            page("Getting started", """
                # Getting started

                This API uses **bearer tokens**. Get one from `POST /auth/login`, then press **Authorize** at the top right
                and paste it. The *Try it* panel on every endpoint will send it for you.

                ## Try the demo account

                1. Open **Auth → Log in** and send `{"email": "admin@kest.dev"}`.
                2. Copy the `token` from the response.
                3. Authorize with it, then call any admin endpoint such as **Users → List users**.

                ## Errors

                Every error has the same shape (see the `ErrorResponse` model): `statusCode`, `message` and `error`.
                Validation failures list one message per broken rule.

                ## Where data lives

                | Data | Database |
                |---|---|
                | Users, products, orders | PostgreSQL |
                | Audit log | MySQL |
                | Events | MongoDB |
            """)
        }
    }
    Thread.currentThread().join()
}
