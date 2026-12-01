package io.kest.security

import kotlin.test.*

class EncryptorTest {
    @Test fun `text is encrypted, hides the plain value and decrypts back`() {
        val encryptor = Encryptor.aesGcm(Encryptor.generateKey())
        val sealed = encryptor.encrypt("card 4242")
        assertFalse("4242" in sealed)
        assertEquals("card 4242", encryptor.decrypt(sealed))
    }

    @Test fun `a changed ciphertext is refused`() {
        val encryptor = Encryptor.aesGcm(Encryptor.generateKey())
        val sealed = encryptor.encrypt("secret")
        val tampered = (if (sealed[0] == 'A') 'B' else 'A') + sealed.substring(1)
        assertFails { encryptor.decrypt(tampered) }
    }

    @Test fun `after a key rotation, old data still reads and new data needs the new key`() {
        val old = Encryptor.generateKey()
        val new = Encryptor.generateKey()
        val sealed = Encryptor.aesGcm(old).encrypt("v1")
        val rotated = Encryptor.aesGcm(new, previousKeys = listOf(old))
        assertEquals("v1", rotated.decrypt(sealed))
        assertFails { Encryptor.aesGcm(new).decrypt(sealed) }
    }
}
