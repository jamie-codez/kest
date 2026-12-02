package io.kest.security

import java.math.BigInteger
import java.security.KeyFactory
import java.security.Signature
import java.security.interfaces.RSAPublicKey
import java.security.spec.RSAPublicKeySpec
import java.util.Base64
import kotlin.test.*

class JwksTest {
    private fun rs256(keys: RsaKeyPem, kid: String = keys.kid): JwtService = JwtService(JwtOptions().apply {
        algorithm = "RS256"
        privateKeyPem = keys.privateKeyPem
        publicKeyPem = keys.publicKeyPem
        keyId = kid
    })

    /** Rebuilds the RSA public key from a published JWK, the way a verifying service does. */
    private fun fromJwk(jwk: Map<String, Any?>): RSAPublicKey {
        val dec = Base64.getUrlDecoder()
        val spec = RSAPublicKeySpec(BigInteger(1, dec.decode(jwk["n"] as String)), BigInteger(1, dec.decode(jwk["e"] as String)))
        return KeyFactory.getInstance("RSA").generatePublic(spec) as RSAPublicKey
    }

    private fun verifyWith(key: RSAPublicKey, token: String): Boolean {
        val parts = token.split('.')
        val sig = Base64.getUrlDecoder().decode(parts[2])
        return Signature.getInstance("SHA256withRSA").run { initVerify(key); update("${parts[0]}.${parts[1]}".toByteArray()); verify(sig) }
    }

    @Test fun `a generated key signs RS256 tokens that carry the key id in their header`() {
        val keys = Jwks.generateRsa("2026-12")
        val jwt = rs256(keys)
        val token = jwt.sign(mapOf("sub" to "ann"))
        val header = Base64.getUrlDecoder().decode(token.split('.')[0]).decodeToString()
        assertTrue("\"kid\":\"2026-12\"" in header, header)
        assertEquals("ann", jwt.verify(token)["sub"])
    }

    @Test fun `the JWKS describes the signing key so a verifier can check its tokens without the private key`() {
        val keys = Jwks.generateRsa("2026-12")
        val jwt = rs256(keys)
        val document = jwt.jwks()
        val jwk = (document["keys"] as List<*>).single() as Map<String, Any?>
        assertEquals("RSA", jwk["kty"])
        assertEquals("sig", jwk["use"])
        assertEquals("RS256", jwk["alg"])
        assertEquals("2026-12", jwk["kid"])
        assertTrue(verifyWith(fromJwk(jwk), jwt.sign(mapOf("sub" to "bob"))))
    }

    @Test fun `after a key rotation, tokens from the old key still verify and the new key signs`() {
        val old = Jwks.generateRsa("old")
        val new = Jwks.generateRsa("new")
        val oldToken = rs256(old).sign(mapOf("sub" to "ann"))

        val rotated = JwtService(JwtOptions().apply {
            algorithm = "RS256"
            privateKeyPem = new.privateKeyPem
            publicKeyPem = new.publicKeyPem
            keyId = "new"
            publicKey("old", old.publicKeyPem)
        })
        assertEquals("ann", rotated.verify(oldToken)["sub"], "the old key is still trusted")
        assertEquals(setOf("new", "old"), (rotated.jwks()["keys"] as List<Map<String, Any?>>).map { it["kid"] }.toSet())
    }

    @Test fun `a token from a key that was never published is refused`() {
        val stranger = Jwks.generateRsa("stranger")
        val token = rs256(stranger).sign(mapOf("sub" to "mallory"))
        val verifier = rs256(Jwks.generateRsa("2026-12"))
        assertFailsWith<JwtException> { verifier.verify(token) }
    }

    @Test fun `a JWKS cannot be published without a key id to name the key`() {
        val keys = Jwks.generateRsa("unused")
        val jwt = JwtService(JwtOptions().apply { algorithm = "RS256"; privateKeyPem = keys.privateKeyPem; publicKeyPem = keys.publicKeyPem })
        assertFails { jwt.jwks() }
    }

    @Test fun `keys below 2048 bits are refused`() {
        assertFails { Jwks.generateRsa("weak", bits = 1024) }
    }
}
