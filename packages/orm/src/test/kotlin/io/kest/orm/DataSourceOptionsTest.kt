package io.kest.orm

import io.kest.core.Kest
import io.kest.core.Module
import kotlin.test.*

@Module class DataSourceAppModule

class DataSourceOptionsTest {
    @Test fun `postgres options become a JDBC url on the default port, with the credentials`() {
        val s = DataSourceOptions(DatabaseType.POSTGRES, host = "db.local", username = "app", password = "secret", database = "shop").toSettings()
        assertEquals("postgres", s.kind)
        assertEquals("jdbc:postgresql://db.local:5432/shop", s.url)
        assertEquals("app", s.user); assertEquals("secret", s.password)
    }

    @Test fun `mysql uses its own default port, and an explicit port wins`() {
        assertEquals("jdbc:mysql://localhost:3306/test", DataSourceOptions(DatabaseType.MYSQL, database = "test").toSettings().url)
        assertEquals("jdbc:mysql://localhost:53306/test", DataSourceOptions(DatabaseType.MYSQL, port = 53306, database = "test").toSettings().url)
    }

    @Test fun `mongo builds a mongodb url and keeps the database and transaction setting`() {
        val s = DataSourceOptions(DatabaseType.MONGO, database = "events", transactions = false).toSettings()
        assertEquals("mongodb://localhost:27017", s.url)
        assertEquals("events", s.database); assertFalse(s.transactions)
    }

    @Test fun `a full url replaces host and port`() {
        val s = DataSourceOptions(DatabaseType.MYSQL, database = "test", url = "jdbc:mysql://h/test?useSSL=false").toSettings()
        assertEquals("jdbc:mysql://h/test?useSSL=false", s.url)
    }

    @Test fun `a sql datasource needs a database or a url, and mongo needs a database`() {
        assertFailsWith<IllegalArgumentException> { DataSourceOptions(DatabaseType.POSTGRES) }
        assertFailsWith<IllegalArgumentException> { DataSourceOptions(DatabaseType.MONGO) }
    }

    @Test fun `synchronize and the connection name are carried to the settings`() {
        val s = DataSourceOptions(DatabaseType.POSTGRES, name = "reports", database = "r", synchronize = true).toSettings()
        assertEquals("reports", s.name); assertTrue(s.synchronize)
    }

    @Test fun `forRoot with typed options without its driver says which artifact to add`() {
        val e = assertFailsWith<OrmException> {
            Kest.create<DataSourceAppModule> { import(OrmModule.forRoot(DataSourceOptions(DatabaseType.MYSQL, database = "test"))) }
        }
        assertTrue("orm-mysql" in (e.message ?: ""), e.message)
    }
}
