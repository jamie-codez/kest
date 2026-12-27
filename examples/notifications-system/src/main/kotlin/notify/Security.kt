package notify

import io.kest.core.Injectable
import io.kest.http.ExecutionContext
import io.kest.http.Guard
import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * The broker in this example has no credentials, so any process that can reach it could publish a forged event. Each event therefore
 * carries an HMAC of its fields, keyed with the service token: the consumer accepts only events the orders service signed. The fields
 * are length-prefixed, so two different events never share a signed string.
 */
object EventSignature {
    private const val ALGORITHM = "HmacSHA256"
    private val key: ByteArray by lazy { env("SERVICE_TOKEN", "").toByteArray() }

    fun sign(eventId: String, topic: String, userId: String?, payload: String): String {
        if (key.isEmpty()) return ""
        val mac = Mac.getInstance(ALGORITHM).apply { init(SecretKeySpec(key, ALGORITHM)) }
        val signed = listOf(eventId, topic, userId ?: "", payload).joinToString("") { "${it.length}:$it" }
        return mac.doFinal(signed.toByteArray()).joinToString("") { "%02x".format(it) }
    }

    fun verify(event: DomainEvent): Boolean {
        val expected = sign(event.eventId, event.topic, event.userId, event.payload)
        if (expected.isEmpty()) return false                          // no token configured: nothing can be verified
        return MessageDigest.isEqual(expected.toByteArray(), event.signature.toByteArray())
    }
}

/**
 * The gateway and the internal publishers share `SERVICE_TOKEN`, and every request to either service must carry it in `x-service-token`.
 * This is what stops a caller that can reach a service directly from impersonating a user (`X-User-Id`) or publishing events.
 * When the token is not set, every request is refused. The gateway adds the header; browsers never see it.
 */
@Injectable
class ServiceTokenGuard : Guard {
    private val expected: ByteArray = env("SERVICE_TOKEN", "").toByteArray()

    override suspend fun canActivate(ctx: ExecutionContext): Boolean {
        if (expected.isEmpty()) return false
        val given = ctx.request.header("x-service-token")?.toByteArray() ?: return false
        return MessageDigest.isEqual(expected, given)                 // compares in constant time
    }
}
