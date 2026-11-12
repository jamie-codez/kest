package parity

import io.kest.security.*
import java.util.Base64
import kotlin.test.*

class EncryptorTest {
    @Test fun `AES-GCM round-trips, differs every time, detects tampering, and rotates keys`() {
        val key = Encryptor.generateKey(); val enc = Encryptor.aesGcm(key)
        val a = enc.encrypt("4111 1111 1111 1111"); val b = enc.encrypt("4111 1111 1111 1111")
        assertNotEquals(a, b, "a fresh nonce each time"); assertEquals("4111 1111 1111 1111", enc.decrypt(a)); assertEquals("héllo ✓", enc.decrypt(enc.encrypt("héllo ✓")))
        assertEquals(listOf<Byte>(1, 2, 3), enc.decryptBytes(enc.encrypt(byteArrayOf(1, 2, 3))).toList())

        val raw = Base64.getDecoder().decode(a); raw[raw.size - 1] = (raw[raw.size - 1].toInt() xor 1).toByte()
        assertFailsWith<DecryptionException> { enc.decrypt(Base64.getEncoder().encodeToString(raw)) }       // one flipped bit
        assertFailsWith<DecryptionException> { enc.decrypt("not base64 !!") }; assertFailsWith<DecryptionException> { enc.decrypt("AAAA") }
        assertFailsWith<DecryptionException> { Encryptor.aesGcm(Encryptor.generateKey()).decrypt(a) }        // another key

        val rotated = Encryptor.aesGcm(Encryptor.generateKey(), previousKeys = listOf(key))
        assertEquals("4111 1111 1111 1111", rotated.decrypt(a), "values written with the old key still decrypt"); assertEquals("x", rotated.decrypt(rotated.encrypt("x")))
        assertFailsWith<IllegalArgumentException> { Encryptor.aesGcm(ByteArray(10)) }
    }
}
