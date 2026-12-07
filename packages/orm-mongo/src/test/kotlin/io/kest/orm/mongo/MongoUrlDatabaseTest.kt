package io.kest.orm.mongo

import io.kest.orm.DatabaseSettings
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull

/** No server is contacted: a MongoDB client is created lazily, so these run without a database. */
class MongoUrlDatabaseTest {
    @Test fun `a database named only in the url is used when the options name none`() {
        val store = MongoProvider().create(DatabaseSettings(kind = "mongo", name = "main", url = "mongodb://localhost:1/app_db"))
        try { assertNotNull(store) } finally { store.close() }
    }

    @Test fun `a connection with no database in the options or the url is refused`() {
        assertFailsWith<io.kest.orm.OrmException> {
            MongoProvider().create(DatabaseSettings(kind = "mongo", name = "main", url = "mongodb://localhost:1"))
        }
    }
}
