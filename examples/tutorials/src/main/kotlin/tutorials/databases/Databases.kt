package tutorials.databases

import io.kest.core.ConfigurableModule
import io.kest.core.Module
import io.kest.orm.DataSourceOptions
import io.kest.orm.DatabaseType
import io.kest.orm.OrmModule

// NestJS "Databases": connections are configured the way `TypeOrmModule.forRoot({ ... })` configures them, and one configurable
// module can hold every connection. An annotation cannot call a function, so each configuration sits in a ConfigurableModule object,
// and a `@Module` imports that object by name.

/** One datasource as typed options: `TypeOrmModule.forRoot({ type: 'mysql', host, port, username, password, database, synchronize })`. */
@Module object PrimaryDatabase : ConfigurableModule {
    override fun definition() = OrmModule.forRoot(
        DataSourceOptions(DatabaseType.MYSQL, host = "localhost", port = 53306, username = "root", password = "kest",
            database = "kest", synchronize = true,
            url = "jdbc:mysql://localhost:53306/kest?allowPublicKeyRetrieval=true&useSSL=false"),
    )
}

/** Every connection in one module: the block form and the typed form, mixed. */
@Module object AllDatabases : ConfigurableModule {
    override fun definition() = OrmModule.forRoot {
        synchronize = true                         // create missing tables and indexes at start (development)
        postgres("main", "jdbc:postgresql://localhost:55432/kest", "kest", "kest")
        mongo("events", "mongodb://localhost:57017", database = "events")
        dataSource(DataSourceOptions(DatabaseType.MYSQL, name = "reports", port = 53306, username = "root", password = "kest",
            database = "kest", url = "jdbc:mysql://localhost:53306/kest?allowPublicKeyRetrieval=true&useSSL=false"))
    }
}

@Module(imports = [PrimaryDatabase::class])
class PrimaryDatabaseApp

@Module(imports = [AllDatabases::class])
class AllDatabasesApp
