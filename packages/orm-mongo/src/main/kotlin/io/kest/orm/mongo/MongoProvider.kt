package io.kest.orm.mongo

import com.mongodb.ConnectionString
import com.mongodb.MongoClientSettings
import com.mongodb.MongoCredential
import com.mongodb.client.MongoClients
import org.bson.UuidRepresentation
import io.kest.orm.DatabaseSettings
import io.kest.orm.DatastoreProvider
import io.kest.orm.OrmException

/**
 * Serves `mongo(...)` connections from `Orm { }`. UUIDs are stored in the standard binary format so other drivers can read them.
 * Registered in `META-INF/services/io.kest.orm.DatastoreProvider`.
 */
class MongoProvider : DatastoreProvider {
    override val kind = "mongo"
    override fun create(settings: DatabaseSettings): MongoDatastore {
        val database = settings.database ?: throw OrmException("mongo(\"${settings.name}\") needs database = \"...\"")
        val builder = MongoClientSettings.builder()
            .applyConnectionString(ConnectionString(settings.url))
            .uuidRepresentation(UuidRepresentation.STANDARD)
        // a username and password from DataSourceOptions are checked against the admin database, MongoDB's default
        settings.user?.let { user -> builder.credential(MongoCredential.createCredential(user, "admin", (settings.password ?: "").toCharArray())) }
        val clientSettings = builder.build()
        val client = MongoClients.create(clientSettings)
        return MongoDatastore(settings.name, client, client.getDatabase(database), settings.transactions)
    }
}
