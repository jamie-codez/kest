package notify

import io.kest.core.Injectable
import io.kest.http.ExecutionContext
import io.kest.http.Guard
import java.security.MessageDigest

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
