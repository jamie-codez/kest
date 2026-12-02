package io.kest.firebase

import com.google.cloud.storage.Acl
import com.google.cloud.storage.Blob
import com.google.cloud.storage.Bucket
import com.google.cloud.storage.Storage
import com.google.firebase.cloud.StorageClient
import io.kest.core.Provided
import io.kest.http.NotFoundException
import java.io.InputStream
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/** Options for an upload. [public] makes the object readable by anyone with its URL. */
data class StorageUploadOptions(
    val contentType: String = "application/octet-stream",
    val metadata: Map<String, String> = emptyMap(),
    val public: Boolean = false,
)

/** An object in a bucket. Times are ISO-8601 strings. [publicUrl] is set only for objects uploaded as public. */
data class StorageFile(
    val name: String,
    val bucket: String,
    val contentType: String,
    val size: Long,
    val createdAt: String?,
    val updatedAt: String?,
    val publicUrl: String? = null,
)

/**
 * NestJS `FirebaseStorageService`. Paths are object names inside a bucket; leave [bucketName] out to use the default bucket from the config.
 * Signed URLs need a service account key (or a credential that can sign); application default credentials on Google Cloud can't sign.
 */
@Provided
class FirebaseStorageService(private val storage: StorageClient) {
    private fun bucket(name: String?): Bucket = if (name == null) storage.bucket() else storage.bucket(name)

    suspend fun upload(path: String, data: ByteArray, options: StorageUploadOptions = StorageUploadOptions(), bucketName: String? = null): StorageFile =
        blocking {
            val bucket = bucket(bucketName)
            var blob = bucket.create(path, data, options.contentType)
            if (options.metadata.isNotEmpty()) blob = blob.toBuilder().setMetadata(options.metadata).build().update()
            if (options.public) blob.createAcl(Acl.of(Acl.User.ofAllUsers(), Acl.Role.READER))
            blob.toStorageFile(if (options.public) publicUrl(bucket.name, path) else null)
        }

    suspend fun uploadStream(path: String, stream: InputStream, options: StorageUploadOptions = StorageUploadOptions(), bucketName: String? = null): StorageFile =
        blocking {
            val bucket = bucket(bucketName)
            val blob = stream.use { bucket.create(path, it, options.contentType) }
            if (options.public) blob.createAcl(Acl.of(Acl.User.ofAllUsers(), Acl.Role.READER))
            blob.toStorageFile(if (options.public) publicUrl(bucket.name, path) else null)
        }

    /** The object's bytes. Throws [NotFoundException] when there is no object at [path]. */
    suspend fun download(path: String, bucketName: String? = null): ByteArray = blocking {
        bucket(bucketName).get(path)?.getContent() ?: throw NotFoundException("No file at $path")
    }

    suspend fun getMetadata(path: String, bucketName: String? = null): StorageFile = blocking {
        val blob = bucket(bucketName).get(path) ?: throw NotFoundException("No file at $path")
        blob.toStorageFile(null)
    }

    /** A link that works for [expiresInMinutes] minutes, without the object being public. */
    suspend fun getSignedUrl(path: String, bucketName: String? = null, expiresInMinutes: Long = 15): String = blocking {
        val blob = bucket(bucketName).get(path) ?: throw NotFoundException("No file at $path")
        blob.signUrl(expiresInMinutes, TimeUnit.MINUTES).toString()
    }

    /** Returns true when an object was deleted, false when there was none. */
    suspend fun delete(path: String, bucketName: String? = null): Boolean = blocking { bucket(bucketName).get(path)?.delete() ?: false }

    suspend fun deleteMany(paths: List<String>, bucketName: String? = null) {
        val bucket = bucket(bucketName)
        blocking { paths.forEach { bucket.get(it)?.delete() } }
    }

    suspend fun updateMetadata(path: String, metadata: Map<String, String>, bucketName: String? = null): StorageFile = blocking {
        val blob = bucket(bucketName).get(path) ?: throw NotFoundException("No file at $path")
        blob.toBuilder().setMetadata(metadata).build().update().toStorageFile(null)
    }

    /** Objects whose names start with [prefix], up to [maxResults]. Pages are fetched as needed. */
    suspend fun list(prefix: String? = null, bucketName: String? = null, maxResults: Int = 1000): List<StorageFile> = blocking {
        val options = buildList {
            if (prefix != null) add(Storage.BlobListOption.prefix(prefix))
        }.toTypedArray()
        bucket(bucketName).list(*options).iterateAll().asSequence().take(maxResults).map { it.toStorageFile(null) }.toList()
    }

    suspend fun move(source: String, destination: String, bucketName: String? = null) {
        copy(source, destination, bucketName)
        delete(source, bucketName)
    }

    suspend fun copy(source: String, destination: String, bucketName: String? = null): Unit = blocking {
        val blob = bucket(bucketName).get(source) ?: throw NotFoundException("No file at $source")
        blob.copyTo(blob.bucket, destination).result
    }

    private fun Blob.toStorageFile(publicUrl: String?): StorageFile = StorageFile(
        name = name,
        bucket = bucket,
        contentType = contentType ?: "application/octet-stream",
        size = size ?: 0L,
        createdAt = createTimeOffsetDateTime?.toInstant()?.toString(),
        updatedAt = updateTimeOffsetDateTime?.toInstant()?.toString(),
        publicUrl = publicUrl,
    )
}

/** The URL a public object is served from: `https://storage.googleapis.com/<bucket>/<path>`, with each segment encoded. */
internal fun publicUrl(bucket: String, path: String): String =
    "https://storage.googleapis.com/$bucket/" + path.split('/').joinToString("/") { URLEncoder.encode(it, Charsets.UTF_8).replace("+", "%20") }
