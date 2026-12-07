package io.kest.orm.mysql

import io.kest.orm.DatabaseSettings
import io.kest.orm.DatastoreProvider
import io.kest.orm.sql.SqlDatastore

/** Serves `mysql(...)` connections from `Orm { }`. Registered in `META-INF/services/io.kest.orm.DatastoreProvider`. */
class MySqlProvider : DatastoreProvider {
    override val kind = "mysql"
    override fun create(settings: DatabaseSettings) =
        SqlDatastore.create(settings.name, MySqlDialect, settings.url, settings.user, settings.password, settings.poolSize)
}
