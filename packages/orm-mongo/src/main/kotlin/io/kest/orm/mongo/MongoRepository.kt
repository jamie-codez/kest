package io.kest.orm.mongo

import com.mongodb.client.MongoCollection
import io.kest.orm.*
import org.bson.Document

/**
 * The repository of an entity on a MongoDB data source. Inject it with `@InjectRepository(Event::class, "events")`.
 * Besides the `CrudRepository` and `EntityRepository` methods it gives you the collection and aggregation.
 */
interface MongoRepository<T : Any> : EntityRepository<T> {
    /** The driver's collection, for anything the repository does not cover. */
    val collection: MongoCollection<Document>
    /** Runs an aggregation pipeline (`[{"$match": {...}}, {"$group": {...}}]`) and returns the result documents as maps. */
    fun aggregate(pipeline: List<Map<String, Any?>>): List<Map<String, Any?>>
    /** Finds with a raw MongoDB filter document, mapped to entities: `events.findRaw(mapOf("level" to mapOf("\$gte" to 3)))`. Field names are the stored ones (`_id` for the key). */
    fun findRaw(filter: Map<String, Any?>): List<T>
    val datastore: MongoDatastore
}

internal class MongoRepositoryImpl<T : Any>(override val datastore: MongoDatastore, meta: EntityMeta<T>, orm: Orm) : GenericRepository<T>(datastore, meta, orm), MongoRepository<T> {
    override val collection: MongoCollection<Document> get() = datastore.db.getCollection(meta.name)
    override fun aggregate(pipeline: List<Map<String, Any?>>): List<Map<String, Any?>> =
        collection.aggregate(pipeline.map { Document(it) }).map { it.toMap() as Map<String, Any?> }.toList()
    override fun findRaw(filter: Map<String, Any?>): List<T> = datastore.findRaw(meta, Document(filter))
}

/** Used by generated code for `@InjectRepository(Entity::class, "conn") MongoRepository<Entity>`. */
object MongoRepositories {
    @JvmStatic fun <T : Any> of(orm: Orm, meta: EntityMeta<T>, connection: String): MongoRepository<T> =
        RepositoryCache.get(orm, meta, connection, "mongo") { store ->
            val mongo = store as? MongoDatastore ?: throw OrmException("Connection '${orm.resolveConnection(connection)}' is not a MongoDB database, so ${meta.type.simpleName} cannot be a MongoRepository<T> there. For SQL inject a Repository<T>.")
            MongoRepositoryImpl(mongo, meta, orm)
        }
}
