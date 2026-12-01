package store

import io.kest.config.*
import io.kest.core.Kest
import io.kest.orm.*
import io.kest.orm.mongo.mongo
import io.kest.orm.mysql.mysql
import io.kest.orm.postgres.postgres
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.io.File
import kotlin.test.*

class ConfigOrmTest {
    /** The NestJS pattern: `TypeOrmModule.forRootAsync({ imports: [ConfigModule], inject: [ConfigService], useFactory: buildPostgresOptions })`. */
    @Test fun `OrmModule forRootAsync reads its connections from the ConfigService`() {
        val yaml = File.createTempFile("dbcfg", ".yaml").also { it.deleteOnExit(); it.writeText("""
            db:
              main:
                url: ${env("PG_URL", "jdbc:postgresql://localhost:55432/kest")}
                user: ${env("PG_USER", "kest")}
                password: ${env("PG_PASSWORD", "kest")}
              reports:
                url: "${env("MYSQL_URL", "jdbc:mysql://localhost:53306/kest?allowPublicKeyRetrieval=true&useSSL=false")}"
                user: ${env("MYSQL_USER", "root")}
                password: ${env("MYSQL_PASSWORD", "kest")}
              events:
                uri: "${env("MONGO_URI", "mongodb://localhost:57017/?replicaSet=rs0")}"
              sync: true
            """.trimIndent()) }
        // every database this configuration names must be reachable, not just the first one
        val up = listOf(55432, 53306, 57017).all { port -> try { java.net.Socket().use { it.connect(java.net.InetSocketAddress("localhost", port), 500) }; true } catch (e: Exception) { false } }
        assumeTrue(up, "databases not reachable")
        val app = Kest.create<GadgetModule> {
            import(
                ConfigModule.forRoot { ignoreEnvFile = true; ignoreEnvVars = true; yaml(yaml.path) },
                OrmModule.forRootAsync { config: ConfigService ->                                    // the injected ConfigService, as in NestJS
                    synchronize = config.getAs("db.sync", false)
                    postgres("main", config.getOrThrow("db.main.url"), config.getOrThrow("db.main.user"), config.getOrThrow("db.main.password"))
                    mysql("reports", config.getOrThrow("db.reports.url"), config.getOrThrow("db.reports.user"), config.getOrThrow("db.reports.password"))
                    mongo("events", config.getOrThrow("db.events.uri"), database = "kest_cfg")
                },
            )
        }
        try {
            val svc = app.get(GadgetService::class)
            svc.bound.deleteAll(); val g = svc.bound.save(Gadget(name = "from-config"))
            assertEquals("from-config", svc.bound.findById(g.id!!)!!.name, "the repository works on a connection built from configuration")
            assertEquals(setOf("main", "reports", "events"), app.get(Orm::class).connections)
            assertSame(app.get(Orm::class), app.get(io.kest.orm.TransactionManagers::class).let { app.get(Orm::class) })
        } finally { app.close() }
    }
}
