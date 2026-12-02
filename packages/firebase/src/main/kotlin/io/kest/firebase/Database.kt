package io.kest.firebase

import com.google.firebase.database.ChildEventListener
import com.google.firebase.database.DataSnapshot
import com.google.firebase.database.DatabaseError
import com.google.firebase.database.DatabaseReference
import com.google.firebase.database.FirebaseDatabase
import com.google.firebase.database.MutableData
import com.google.firebase.database.Query
import com.google.firebase.database.ServerValue
import com.google.firebase.database.Transaction
import com.google.firebase.database.ValueEventListener
import io.kest.core.Provided
import java.util.concurrent.CompletableFuture

/** Filters and paging for a Realtime Database read. Set one ordering, then any bounds or limits. */
data class RtdbQuery(
    val orderByKey: Boolean = false,
    val orderByValue: Boolean = false,
    val orderByChild: String? = null,
    val limitToFirst: Int? = null,
    val limitToLast: Int? = null,
    val startAt: Any? = null,
    val endAt: Any? = null,
    val equalTo: Any? = null,
)

data class RtdbTransactionResult(val committed: Boolean, val value: Any?)

/**
 * NestJS `FirebaseDatabaseService`: Realtime Database reads, writes, transactions and listeners. Values are plain Kotlin objects
 * (maps, lists, strings, numbers, booleans). Each listener returns a function that removes it.
 * The database is opened on first use, so an app without a `databaseUrl` only fails when it touches the database.
 */
@Provided
class FirebaseDatabaseService(source: () -> FirebaseDatabase) {
    private val db by lazy(source)

    fun ref(path: String): DatabaseReference = db.getReference(path)

    suspend fun get(path: String): Any? = db.getReference(path).once().value

    suspend fun exists(path: String): Boolean = db.getReference(path).once().exists()

    suspend fun set(path: String, value: Any?): Unit = blocking { db.getReference(path).setValueAsync(value).resolve() }

    /** Writes only the children given, leaving the rest of the node alone. */
    suspend fun update(path: String, value: Map<String, Any?>): Unit = blocking { db.getReference(path).updateChildrenAsync(value).resolve() }

    suspend fun remove(path: String): Unit = blocking { db.getReference(path).removeValueAsync().resolve() }

    /** Adds [value] under a new key and returns that key. */
    suspend fun push(path: String, value: Any?): String = blocking {
        val ref = db.getReference(path).push()
        ref.setValueAsync(value).resolve()
        ref.key ?: error("The database did not return a key for the new child under $path")
    }

    /** Multi-path update: every key in [updates] is a full path, written in one atomic call. */
    suspend fun multiPathUpdate(updates: Map<String, Any?>): Unit = blocking { db.reference.updateChildrenAsync(updates).resolve() }

    /**
     * Reads the current value, passes it to [update], and writes the result. Return null from [update] to delete the value.
     * Runs again if another client changed the value meanwhile, so [update] can be called more than once.
     */
    suspend fun transaction(path: String, update: (Any?) -> Any?): RtdbTransactionResult = blocking {
        val future = CompletableFuture<RtdbTransactionResult>()
        db.getReference(path).runTransaction(object : Transaction.Handler {
            override fun doTransaction(data: MutableData): Transaction.Result {
                data.value = update(data.value)
                return Transaction.success(data)
            }

            override fun onComplete(error: DatabaseError?, committed: Boolean, snapshot: DataSnapshot?) {
                if (error != null) future.completeExceptionally(error.toException())
                else future.complete(RtdbTransactionResult(committed, snapshot?.value))
            }
        })
        future.resolve()
    }

    /** Adds [delta] to the number at [path] (0 when there is none) and returns the new value. */
    suspend fun increment(path: String, delta: Long): Long {
        val result = transaction(path) { current -> ((current as? Number)?.toLong() ?: 0L) + delta }
        return (result.value as Number).toLong()
    }

    suspend fun query(path: String, query: RtdbQuery): List<Any?>? {
        val snapshot = applyQuery(db.getReference(path), query).once()
        return when (val value = snapshot.value) {
            null -> null
            is Map<*, *> -> value.values.toList()
            is Iterable<*> -> value.toList()
            else -> listOf(value)
        }
    }

    /** Calls [callback] with the value now and on every change. */
    fun onValue(path: String, callback: (Any?) -> Unit): () -> Unit {
        val ref = db.getReference(path)
        val listener = object : ValueEventListener {
            override fun onDataChange(snapshot: DataSnapshot) = callback(snapshot.value)
            override fun onCancelled(error: DatabaseError) {}
        }
        ref.addValueEventListener(listener)
        return { ref.removeEventListener(listener) }
    }

    fun onChildAdded(path: String, callback: (value: Any?, key: String?) -> Unit): () -> Unit = onChildEvents(path) { kind, snapshot, _ ->
        if (kind == "added") callback(snapshot.value, snapshot.key)
    }

    fun onChildChanged(path: String, callback: (value: Any?, key: String?) -> Unit): () -> Unit = onChildEvents(path) { kind, snapshot, _ ->
        if (kind == "changed") callback(snapshot.value, snapshot.key)
    }

    fun onChildRemoved(path: String, callback: (value: Any?, key: String?) -> Unit): () -> Unit = onChildEvents(path) { kind, snapshot, _ ->
        if (kind == "removed") callback(snapshot.value, snapshot.key)
    }

    /** Writes [value], removes the node, or cancels the pending write when this client disconnects. */
    suspend fun setOnDisconnect(path: String, value: Any?): Unit = blocking { db.getReference(path).onDisconnect().setValueAsync(value).resolve() }
    suspend fun removeOnDisconnect(path: String): Unit = blocking { db.getReference(path).onDisconnect().removeValueAsync().resolve() }
    suspend fun cancelOnDisconnect(path: String): Unit = blocking { db.getReference(path).onDisconnect().cancelAsync().resolve() }

    /** The placeholder the database replaces with the server's time when a write arrives. */
    fun serverTimestamp(): Map<String, String> = ServerValue.TIMESTAMP

    fun generateKey(): String = db.reference.push().key ?: error("The database did not return a key")

    private fun onChildEvents(path: String, on: (kind: String, snapshot: DataSnapshot, previousChildName: String?) -> Unit): () -> Unit {
        val query = db.getReference(path)
        val listener = object : ChildEventListener {
            override fun onChildAdded(snapshot: DataSnapshot, previousChildName: String?) = on("added", snapshot, previousChildName)
            override fun onChildChanged(snapshot: DataSnapshot, previousChildName: String?) = on("changed", snapshot, previousChildName)
            override fun onChildRemoved(snapshot: DataSnapshot) = on("removed", snapshot, null)
            override fun onChildMoved(snapshot: DataSnapshot, previousChildName: String?) = on("moved", snapshot, previousChildName)
            override fun onCancelled(error: DatabaseError) {}
        }
        query.addChildEventListener(listener)
        return { query.removeEventListener(listener) }
    }

    /** Reads the value at the query's location once. */
    private suspend fun Query.once(): DataSnapshot = blocking {
        val future = CompletableFuture<DataSnapshot>()
        addListenerForSingleValueEvent(object : ValueEventListener {
            override fun onDataChange(snapshot: DataSnapshot) { future.complete(snapshot) }
            override fun onCancelled(error: DatabaseError) { future.completeExceptionally(error.toException()) }
        })
        future.resolve()
    }

    private fun applyQuery(ref: DatabaseReference, query: RtdbQuery): Query {
        var q: Query = ref
        if (query.orderByKey) q = q.orderByKey()
        if (query.orderByValue) q = q.orderByValue()
        query.orderByChild?.let { q = q.orderByChild(it) }
        query.limitToFirst?.let { q = q.limitToFirst(it) }
        query.limitToLast?.let { q = q.limitToLast(it) }
        query.startAt?.let { q = q.startAtValue(it) }
        query.endAt?.let { q = q.endAtValue(it) }
        query.equalTo?.let { q = q.equalToValue(it) }
        return q
    }
}

// The SDK has a typed overload for each kind of bound. Numbers are passed as doubles, the only number type the database stores.
private fun Query.startAtValue(v: Any): Query = when (v) {
    is String -> startAt(v)
    is Boolean -> startAt(v)
    is Number -> startAt(v.toDouble())
    else -> throw IllegalArgumentException("A query bound must be a string, number or boolean, not ${v::class.simpleName}")
}

private fun Query.endAtValue(v: Any): Query = when (v) {
    is String -> endAt(v)
    is Boolean -> endAt(v)
    is Number -> endAt(v.toDouble())
    else -> throw IllegalArgumentException("A query bound must be a string, number or boolean, not ${v::class.simpleName}")
}

private fun Query.equalToValue(v: Any): Query = when (v) {
    is String -> equalTo(v)
    is Boolean -> equalTo(v)
    is Number -> equalTo(v.toDouble())
    else -> throw IllegalArgumentException("A query bound must be a string, number or boolean, not ${v::class.simpleName}")
}
