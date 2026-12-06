package io.kest.orm.postgres

import io.kest.orm.DatabaseSettings
import io.kest.orm.DatastoreProvider
import io.kest.orm.sql.SqlDatastore

/** Serves `postgres(...)` connections from `Orm { }`. Registered in `META-INF/services/io.kest.orm.DatastoreProvider`. */
class PostgresProvider : DatastoreProvider {
    override val kind = "postgres"
    override fun create(settings: DatabaseSettings) =
        SqlDatastore.create(settings.name, PostgresDialect, settings.url, settings.user, settings.password, settings.poolSize)
}
