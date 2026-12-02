package io.kest.firebase

import io.kest.core.Injectable
import io.kest.core.Controller
import io.kest.http.Get
import io.kest.security.Public
import io.kest.http.Authenticated
import kotlin.test.*

// The code samples from the Firebase docs page, compiled here so the docs cannot drift from the API.
// The classes are never run; the test only checks that they compile and that the sample routes are present.

@Injectable
class Accounts(private val users: FirebaseUsersService) {
    suspend fun join(email: String, password: String) =
        users.createUser(CreateUserDto(email = email, password = password, roles = listOf("customer")))
    suspend fun promote(uid: String) = users.assignRole(uid, "moderator")
    suspend fun block(uid: String) = users.disableUser(uid)
    suspend fun stats() = users.getUserStats()
    suspend fun resetLink(email: String) = users.resetPassword(email)
}

@Injectable
class Orders(private val db: FirebaseFirestoreService) {
    suspend fun recent(customerId: String) = db.find("orders", FirestoreQuery(
        where = listOf(FirestoreWhere("customer", FirestoreOp.EQUAL, customerId)),
        orderBy = listOf(FirestoreOrder("createdAt", descending = true)),
        limit = 20,
    ))
    suspend fun add(order: Map<String, Any?>) = db.create("orders", order)
    suspend fun update(id: String, changes: Map<String, Any?>) = db.update("orders", id, changes)
    fun watch(customerId: String, onChange: (List<Map<String, Any?>>) -> Unit) =
        db.onSnapshot("orders", FirestoreQuery(where = listOf(FirestoreWhere("customer", FirestoreOp.EQUAL, customerId)))) { onChange(it) }
}

@Injectable
class Files(private val storage: FirebaseStorageService) {
    suspend fun saveAvatar(uid: String, png: ByteArray) =
        storage.upload("avatars/$uid.png", png, StorageUploadOptions(contentType = "image/png", public = true))
    suspend fun invoiceLink(path: String) = storage.getSignedUrl(path, expiresInMinutes = 10)
    suspend fun download(path: String) = storage.download(path)
}

@Injectable
class Notify(private val messaging: FirebaseMessagingService) {
    suspend fun shipped(token: String, orderId: String) = messaging.sendToDevice(token, FcmMessage(
        notification = FcmNotification(title = "Order shipped", body = "It is on its way"),
        data = mapOf("orderId" to orderId),
        android = FcmAndroid(priority = FcmPriority.HIGH, channelId = "orders"),
        apns = FcmApns(sound = "default", badge = 1),
    ))
    suspend fun news(tokens: List<String>) = messaging.sendToDevices(tokens, FcmMessage(notification = FcmNotification(title = "New today")))
}

@Injectable
class Presence(private val rtdb: FirebaseDatabaseService) {
    suspend fun online(uid: String) = rtdb.set("status/$uid", mapOf("online" to true, "at" to rtdb.serverTimestamp()))
    suspend fun say(room: String, text: String) = rtdb.push("messages/$room", mapOf("text" to text))
    suspend fun visit(page: String) = rtdb.increment("counters/$page", 1)
    suspend fun latest(room: String) = rtdb.query("messages/$room", RtdbQuery(orderByChild = "at", limitToLast = 50))
}

@Controller("orders") @Authenticated
class DocOrdersController {
    @Get("mine") fun mine(user: FirebasePrincipal): String = "orders of ${user.id}"
    @Public @Get("health") fun health(): String = "ok"
}

class DocExamplesTest {
    @Test fun `the controller sample declares its routes`() {
        assertEquals(2, DocOrdersController::class.java.methods.count { it.name == "mine" || it.name == "health" })
    }
}

// The set-up samples on the docs page, compiled so they cannot drift.
fun docsSetupFromEnv() = FirebaseModule.forRoot {
    cert(FirebaseServiceAccount(
        projectId = System.getenv("FIREBASE_PROJECT_ID"),
        clientEmail = requireNotNull(System.getenv("FIREBASE_CLIENT_EMAIL")),
        privateKey = requireNotNull(System.getenv("FIREBASE_PRIVATE_KEY")).replace("\\n", "\n"),
    ))
    storageBucket = "my-project.appspot.com"
    databaseUrl = "https://my-project-default-rtdb.firebaseio.com"
}

fun docsSetupFromFile() = FirebaseModule.forRoot {
    serviceAccountPath = System.getenv("FIREBASE_SERVICE_ACCOUNT_PATH")
    storageBucket = "my-project.appspot.com"
}
