package io.kest.security

import java.security.SecureRandom
import java.util.Base64
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

class DecryptionException(message: String) : RuntimeException(message)

/**
 * Encrypts text you must read back (tokens, addresses) with AES-GCM: authenticated, a fresh random nonce per message, so any change to the stored value makes decryption fail.
 * The result is base64 text, safe for a column. Keys are 16, 24 or 32 bytes (use 32). Rotate by passing the old keys as [previousKeys]: new values use the current key, old ones still decrypt.
 * ```
 * val enc = Encryptor.aesGcm(Base64.getDecoder().decode(env("DATA_KEY")))
 * val stored = enc.encrypt("secret"); enc.decrypt(stored)
 * ```
 */
class Encryptor private constructor(private val keys: List<SecretKeySpec>) {
    private val random = SecureRandom()

    fun encrypt(plain: String): String = encrypt(plain.toByteArray(Charsets.UTF_8))
    fun encrypt(plain: ByteArray): String {
        val nonce = ByteArray(12).also(random::nextBytes)
        val c = Cipher.getInstance("AES/GCM/NoPadding"); c.init(Cipher.ENCRYPT_MODE, keys.first(), GCMParameterSpec(128, nonce))
        return Base64.getEncoder().encodeToString(byteArrayOf(1) + nonce + c.doFinal(plain))          // version byte, nonce, ciphertext + tag
    }

    fun decrypt(text: String): String = String(decryptBytes(text), Charsets.UTF_8)
    fun decryptBytes(text: String): ByteArray {
        val raw = try { Base64.getDecoder().decode(text) } catch (e: IllegalArgumentException) { throw DecryptionException("Not a value produced by Encryptor") }
        if (raw.size < 1 + 12 + 16 || raw[0] != 1.toByte()) throw DecryptionException("Not a value produced by Encryptor")
        val nonce = raw.copyOfRange(1, 13); val body = raw.copyOfRange(13, raw.size)
        for (k in keys) try {
            val c = Cipher.getInstance("AES/GCM/NoPadding"); c.init(Cipher.DECRYPT_MODE, k, GCMParameterSpec(128, nonce)); return c.doFinal(body)
        } catch (_: AEADBadTagException) { /* try the next key */ }
        throw DecryptionException("The value was changed, or was encrypted with a different key")
    }

    companion object {
        @JvmStatic @JvmOverloads fun aesGcm(key: ByteArray, previousKeys: List<ByteArray> = emptyList()): Encryptor {
            (listOf(key) + previousKeys).forEach { require(it.size in setOf(16, 24, 32)) { "An AES key must be 16, 24 or 32 bytes, not ${it.size}" } }
            return Encryptor((listOf(key) + previousKeys).map { SecretKeySpec(it, "AES") })
        }
        /** A new random 32-byte key: store it (base64) in your secrets manager. */
        @JvmStatic fun generateKey(): ByteArray = ByteArray(32).also { SecureRandom().nextBytes(it) }
    }
}
