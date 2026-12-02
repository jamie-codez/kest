package io.kest.firebase

import com.google.api.core.ApiFuture
import com.google.cloud.firestore.CollectionReference
import com.google.cloud.firestore.DocumentReference
import com.google.cloud.firestore.DocumentSnapshot
import com.google.cloud.firestore.FieldValue
import com.google.cloud.firestore.Firestore
import com.google.cloud.firestore.ListenerRegistration
import com.google.cloud.firestore.Query
import com.google.cloud.firestore.SetOptions
import com.google.cloud.firestore.Transaction
import com.google.cloud.firestore.WriteBatch
import com.google.cloud.firestore.WriteResult
import io.kest.core.Provided

/** The comparison of one [FirestoreWhere] clause. */
enum class FirestoreOp { EQUAL, NOT_EQUAL, LESS_THAN, LESS_THAN_OR_EQUAL, GREATER_THAN, GREATER_THAN_OR_EQUAL, ARRAY_CONTAINS, IN, NOT_IN, ARRAY_CONTAINS_ANY }

/** `field op value`. For [FirestoreOp.IN], [FirestoreOp.NOT_IN] and [FirestoreOp.ARRAY_CONTAINS_ANY] the value is a list. */
data class FirestoreWhere(val field: String, val op: FirestoreOp, val value: Any?)

data class FirestoreOrder(val field: String, val descending: Boolean = false)

/** A Firestore query. Every part is optional: `FirestoreQuery(where = listOf(FirestoreWhere("active", FirestoreOp.EQUAL, true)), limit = 20)`. */
data class FirestoreQuery(
    val where: List<FirestoreWhere> = emptyList(),
    val orderBy: List<FirestoreOrder> = emptyList(),
    val limit: Int? = null,
    val offset: Int? = null,
    val startAfter: List<Any?>? = null,
    val endBefore: List<Any?>? = null,
)

/** NestJS `FirebaseFirestoreService`. Documents come back as maps with their id under `"id"`. Timestamps are added on [create] and [update]. */
@Provided
class FirebaseFirestoreService(private val db: Firestore) {
    fun collection(path: String): CollectionReference = db.collection(path)
    fun document(path: String): DocumentReference = db.document(path)
    fun batch(): WriteBatch = db.batch()

    suspend fun <T> runTransaction(block: (Transaction) -> T): T = blocking { db.runTransaction { block(it) }.resolve() }

    suspend fun set(collection: String, id: String, data: Map<String, Any?>): WriteResult = db.collection(collection).document(id).set(data).await()

    /** Writes only the fields given, leaving the rest of the document alone. Creates the document when it is missing. */
    suspend fun merge(collection: String, id: String, data: Map<String, Any?>): WriteResult =
        db.collection(collection).document(id).set(data, SetOptions.merge()).await()

    /** Creates a document with [id], or with a generated id when none is given. Adds `createdAt` and `updatedAt`. */
    suspend fun create(collection: String, data: Map<String, Any?>, id: String? = null): DocumentReference {
        val ref = if (id != null) db.collection(collection).document(id) else db.collection(collection).document()
        ref.set(data + mapOf("createdAt" to FieldValue.serverTimestamp(), "updatedAt" to FieldValue.serverTimestamp())).await()
        return ref
    }

    /** Fails when the document does not exist. Sets `updatedAt`. */
    suspend fun update(collection: String, id: String, data: Map<String, Any?>): WriteResult =
        db.collection(collection).document(id).update(data + ("updatedAt" to FieldValue.serverTimestamp())).await()

    suspend fun delete(collection: String, id: String): WriteResult = db.collection(collection).document(id).delete().await()

    suspend fun get(collection: String, id: String): DocumentSnapshot = db.collection(collection).document(id).get().await()

    suspend fun exists(collection: String, id: String): Boolean = get(collection, id).exists()

    suspend fun findById(collection: String, id: String): Map<String, Any?>? {
        val doc = get(collection, id)
        return if (doc.exists()) mapOf("id" to doc.id) + doc.data.orEmpty() else null
    }

    suspend fun findOne(collection: String, query: FirestoreQuery = FirestoreQuery()): Map<String, Any?>? =
        find(collection, query.copy(limit = 1)).firstOrNull()

    suspend fun find(collection: String, query: FirestoreQuery = FirestoreQuery()): List<Map<String, Any?>> =
        db.collection(collection).applyQuery(query).get().await().documents.map { mapOf("id" to it.id) + it.data }

    /** Calls [callback] with the matching documents now and on every change. Returns a function that stops listening. */
    fun onSnapshot(collection: String, query: FirestoreQuery = FirestoreQuery(), callback: (List<Map<String, Any?>>) -> Unit): () -> Unit {
        val registration: ListenerRegistration = db.collection(collection).applyQuery(query).addSnapshotListener { snapshot, error ->
            if (error == null && snapshot != null) callback(snapshot.documents.map { mapOf("id" to it.id) + it.data })
        }
        return { registration.remove() }
    }

    /** Calls [callback] with the document now and on every change (null once it is deleted). Returns a function that stops listening. */
    fun onDocumentSnapshot(collection: String, id: String, callback: (Map<String, Any?>?) -> Unit): () -> Unit {
        val registration = db.collection(collection).document(id).addSnapshotListener { snapshot, error ->
            if (error == null && snapshot != null) callback(if (snapshot.exists()) mapOf("id" to snapshot.id) + snapshot.data.orEmpty() else null)
        }
        return { registration.remove() }
    }
}

/** Applies every part of [query] in the order Firestore needs them: filters, then ordering, then the cursor and paging. */
internal fun CollectionReference.applyQuery(query: FirestoreQuery): Query {
    var q: Query = this
    for (w in query.where) {
        // The SDK does not accept a null comparison value, so a clause without one is rejected here with the field named.
        val v = requireNotNull(w.value) { "The where clause on ${w.field} needs a value" }
        q = when (w.op) {
            FirestoreOp.EQUAL -> q.whereEqualTo(w.field, v)
            FirestoreOp.NOT_EQUAL -> q.whereNotEqualTo(w.field, v)
            FirestoreOp.LESS_THAN -> q.whereLessThan(w.field, v)
            FirestoreOp.LESS_THAN_OR_EQUAL -> q.whereLessThanOrEqualTo(w.field, v)
            FirestoreOp.GREATER_THAN -> q.whereGreaterThan(w.field, v)
            FirestoreOp.GREATER_THAN_OR_EQUAL -> q.whereGreaterThanOrEqualTo(w.field, v)
            FirestoreOp.ARRAY_CONTAINS -> q.whereArrayContains(w.field, v)
            FirestoreOp.IN -> q.whereIn(w.field, v as List<*>)
            FirestoreOp.NOT_IN -> q.whereNotIn(w.field, v as List<*>)
            FirestoreOp.ARRAY_CONTAINS_ANY -> q.whereArrayContainsAny(w.field, v as List<*>)
        }
    }
    for (o in query.orderBy) q = q.orderBy(o.field, if (o.descending) Query.Direction.DESCENDING else Query.Direction.ASCENDING)
    query.startAfter?.let { q = q.startAfter(*it.toTypedArray()) }
    query.endBefore?.let { q = q.endBefore(*it.toTypedArray()) }
    query.offset?.let { q = q.offset(it) }
    query.limit?.let { q = q.limit(it) }
    return q
}
