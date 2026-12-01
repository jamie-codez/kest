package io.kest.security

import java.util.Base64
import kotlin.test.*

class JwtServiceTest {
    private val signingKey = "a-test-secret-that-is-long-enough-for-hs256"
    private val jwt = JwtService(JwtOptions().apply { secret = signingKey })

    @Test fun `a signed token verifies and gives back its claims and roles`() {
        val claims = jwt.verify(jwt.sign(mapOf("sub" to "ann", "roles" to listOf("ADMIN"))))
        assertEquals("ann", claims["sub"])
        val principal = jwt.principal(claims)
        assertEquals("ann", principal.id)
        assertTrue("ADMIN" in principal.roles)
    }

    @Test fun `a token whose payload was changed is refused`() {
        val parts = jwt.sign(mapOf("sub" to "ann")).split('.')
        val forgedPayload = Base64.getUrlEncoder().withoutPadding().encodeToString("""{"sub":"admin"}""".toByteArray())
        assertFailsWith<JwtException> { jwt.verify("${parts[0]}.$forgedPayload.${parts[2]}") }
    }

    @Test fun `a token signed with another secret is refused`() {
        val token = jwt.sign(mapOf("sub" to "ann"))
        val otherKey = "a-different-secret-that-is-also-long-enough"
        val other = JwtService(JwtOptions().apply { secret = otherKey })
        assertFailsWith<JwtException> { other.verify(token) }
    }
}
