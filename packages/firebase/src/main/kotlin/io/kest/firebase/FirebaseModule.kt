package io.kest.firebase

import com.google.auth.oauth2.GoogleCredentials
import com.google.cloud.firestore.Firestore
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.cloud.FirestoreClient
import com.google.firebase.cloud.StorageClient
import com.google.firebase.database.FirebaseDatabase
import com.google.firebase.messaging.FirebaseMessaging
import io.kest.core.DynamicModule
import io.kest.core.Module
import io.kest.core.ProviderDef
import io.kest.core.Resolver
import java.io.ByteArrayInputStream
import java.io.FileInputStream
import kotlin.reflect.KClass

/**
 * How the Firebase Admin SDK finds its project. Set one of: [options] (a ready-made configuration), [serviceAccountPath],
 * [serviceAccountJson]. With none, Google application default credentials are used (`GOOGLE_APPLICATION_CREDENTIALS`, or the platform's own identity).
 */
class FirebaseConfig {
    /** A complete Admin SDK configuration. When set, the other options are ignored. */
    var options: FirebaseOptions? = null
    /** Credentials built by [cert] or [FirebaseCredentials.cert]. Preferred over the key file options below. */
    var credentials: GoogleCredentials? = null

    /**
     * NestJS `admin.credentials.cert(serviceAccount)`: sets the credentials and, unless already given, the project. No key file is needed.
     * ```
     * FirebaseModule.forRoot { cert(FirebaseServiceAccount(clientEmail = ..., privateKey = ..., projectId = ...)) }
     * ```
     */
    fun cert(account: FirebaseServiceAccount) {
        credentials = FirebaseCredentials.cert(account)
        if (projectId == null) projectId = account.projectId
    }

    /** The same as [cert] for a parsed key file: the snake_case map (`project_id`, `client_email`, `private_key`...). */
    fun cert(serviceAccount: Map<String, Any?>) {
        cert(FirebaseCredentials.account(serviceAccount))
    }

    /** Path to a service account JSON key file. Optional: [cert] or [credentials] do not need one. */
    var serviceAccountPath: String? = null
    /** The service account JSON itself, for example read from a secret store. */
    var serviceAccountJson: String? = null
    /** Overrides the project the service account belongs to. */
    var projectId: String? = null
    /** Needed for the Realtime Database, e.g. `https://my-project-default-rtdb.firebaseio.com`. */
    var databaseUrl: String? = null
    /** Default bucket for Storage, e.g. `my-project.appspot.com`. */
    var storageBucket: String? = null
    /** Name of the Firebase app. Change it only when one process talks to two projects. */
    var appName: String = FirebaseApp.DEFAULT_APP_NAME
}

/**
 * NestJS `FirebaseModule.forRoot(...)`: Firebase Admin for the application. It provides [FirebaseAuthService], [FirebaseFirestoreService],
 * [FirebaseStorageService], [FirebaseMessagingService], [FirebaseDatabaseService], [FirebaseUsersService], [FirebaseAuthGuard] and [FirebaseRolesGuard].
 * ```
 * Kest.run<AppModule> { import(FirebaseModule.forRoot { serviceAccountPath = "secrets/firebase.json"; storageBucket = "my-project.appspot.com" }) }
 * ```
 */
@Module
class FirebaseModule {
    companion object {
        @JvmStatic fun register(configure: FirebaseConfig.() -> Unit): DynamicModule = forRoot(configure)
        @JvmStatic fun register(configure: java.util.function.Consumer<FirebaseConfig>): DynamicModule = forRoot(configure)
        @JvmStatic fun registerAsync(configure: FirebaseConfig.(io.kest.core.Resolver) -> Unit): DynamicModule = forRootAsync(configure)
        /** The types a [forRoot] module registers. [forRootAsync] must list them, so the container knows what it will provide. */
        @JvmStatic val PROVIDES: List<KClass<*>> = listOf(
            FirebaseApp::class, FirebaseAuthService::class, FirebaseFirestoreService::class, FirebaseStorageService::class,
            FirebaseMessagingService::class, FirebaseDatabaseService::class, FirebaseUsersService::class,
            FirebaseAuthGuard::class, FirebaseRolesGuard::class,
        )

        @JvmStatic fun forRoot(configure: FirebaseConfig.() -> Unit): DynamicModule = build(FirebaseConfig().apply(configure))

        /** Reads its settings from the container, e.g. a `ConfigService`: `forRootAsync { serviceAccountPath = r.get(ConfigService::class).getOrThrow("firebase.key") }`. */
        @JvmStatic fun forRootAsync(configure: FirebaseConfig.(Resolver) -> Unit): DynamicModule =
            DynamicModule.async(FirebaseModule::class, PROVIDES) { r -> forRoot { configure(r) } }

        @kotlin.jvm.JvmName("typedForRootAsync")
        inline fun <reified A : Any> forRootAsync(crossinline configure: FirebaseConfig.(A) -> Unit): DynamicModule =
            forRootAsync { r -> configure(r.get(A::class)) }

        @JvmStatic fun forRoot(configure: java.util.function.Consumer<FirebaseConfig>): DynamicModule = forRoot { configure.accept(this) }

        private fun build(config: FirebaseConfig): DynamicModule {
            val app = initializeApp(config)
            val auth = FirebaseAuthService(FirebaseAuth.getInstance(app))
            val firestore = FirebaseFirestoreService(FirestoreClient.getFirestore(app))
            val storage = FirebaseStorageService(StorageClient.getInstance(app))
            val messaging = FirebaseMessagingService(FirebaseMessaging.getInstance(app))
            // The database is looked up on first use: without a databaseUrl it would fail at startup even if nothing uses it.
            val database = FirebaseDatabaseService { FirebaseDatabase.getInstance(app) }
            val users = FirebaseUsersService(auth, firestore)
            val instances: List<Pair<KClass<*>, Any>> = listOf(
                FirebaseApp::class to app,
                FirebaseAuthService::class to auth,
                FirebaseFirestoreService::class to firestore,
                FirebaseStorageService::class to storage,
                FirebaseMessagingService::class to messaging,
                FirebaseDatabaseService::class to database,
                FirebaseUsersService::class to users,
                FirebaseAuthGuard::class to FirebaseAuthGuard(auth),
                FirebaseRolesGuard::class to FirebaseRolesGuard(auth),
            )
            return DynamicModule(FirebaseModule::class, instances.map { (type, instance) -> ProviderDef(type = type, factory = { instance }) })
        }

        /** One Firebase app per name: asking again for the same name returns the app that already exists. */
        internal fun initializeApp(config: FirebaseConfig): FirebaseApp {
            FirebaseApp.getApps().firstOrNull { it.name == config.appName }?.let { return it }
            return FirebaseApp.initializeApp(config.options ?: buildOptions(config), config.appName)
        }

        /** Credentials in this order: [FirebaseConfig.credentials], the key file path, the key JSON, then application default credentials. */
        internal fun buildOptions(config: FirebaseConfig): FirebaseOptions {
            val path = config.serviceAccountPath
            val json = config.serviceAccountJson
            val credentials = config.credentials ?: when {
                path != null -> FileInputStream(path).use { GoogleCredentials.fromStream(it) }
                json != null -> GoogleCredentials.fromStream(ByteArrayInputStream(json.toByteArray()))
                else -> GoogleCredentials.getApplicationDefault()
            }
            return FirebaseOptions.builder().setCredentials(credentials).apply {
                config.projectId?.let { setProjectId(it) }
                config.databaseUrl?.let { setDatabaseUrl(it) }
                config.storageBucket?.let { setStorageBucket(it) }
            }.build()
        }
    }
}
