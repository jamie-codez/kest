package io.kest.security

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

enum class PasswordAlgorithm { PBKDF2, BCRYPT, ARGON2ID }

/**
 * Password hashing with a choice of algorithm. Hashes are self-describing strings, so [verify] accepts a hash made by ANY
 * of the three algorithms, whatever this instance would produce today: switch the algorithm for new passwords and old ones still work,
 * then re-hash on login when [needsRehash] says so.
 *
 * ```
 * val hasher = PasswordHasher.argon2id()               // or bcrypt(cost = 12), or pbkdf2()
 * val stored = hasher.hash("secret")
 * if (hasher.verify("secret", stored) && hasher.needsRehash(stored)) users.save(user.copy(hash = hasher.hash("secret")))
 * ```
 *
 * PBKDF2 needs nothing but the JDK. bcrypt and argon2id use Bouncy Castle, which is not bundled: add
 * `org.bouncycastle:bcprov-jdk18on` to your build to use them.
 */
class PasswordHasher private constructor(
    val algorithm: PasswordAlgorithm,
    private val pbkdf2Iterations: Int,
    private val bcryptCost: Int,
    private val argonMemoryKb: Int,
    private val argonIterations: Int,
    private val argonParallelism: Int,
) {
    /** PBKDF2-HMAC-SHA256, the form used before the algorithm was selectable. */
    @JvmOverloads constructor(iterations: Int = 210_000) : this(PasswordAlgorithm.PBKDF2, iterations, 12, 65_536, 3, 1)

    companion object {
        @JvmStatic @JvmOverloads fun pbkdf2(iterations: Int = 210_000) = PasswordHasher(iterations)
        /** [cost] is the log2 of the work factor (10-14 is typical). bcrypt only reads the first 72 bytes of a password. */
        @JvmStatic @JvmOverloads fun bcrypt(cost: Int = 12) = PasswordHasher(PasswordAlgorithm.BCRYPT, 210_000, cost, 65_536, 3, 1)
        /** Defaults follow the OWASP minimum: 64 MiB, 3 passes, 1 lane. */
        @JvmStatic @JvmOverloads fun argon2id(memoryKb: Int = 65_536, iterations: Int = 3, parallelism: Int = 1) =
            PasswordHasher(PasswordAlgorithm.ARGON2ID, 210_000, 12, memoryKb, iterations, parallelism)

        private val random = SecureRandom()
        private val b64 = Base64.getEncoder()
        private val b64d = Base64.getDecoder()
        private val b64NoPad = Base64.getEncoder().withoutPadding()

        private fun bouncy(what: String): Nothing = throw IllegalStateException("$what needs the Bouncy Castle library: add `org.bouncycastle:bcprov-jdk18on` to your dependencies")
        private fun requireBouncy(what: String) { try { Class.forName("org.bouncycastle.crypto.generators.OpenBSDBCrypt") } catch (e: ClassNotFoundException) { bouncy(what) } }
    }

    fun hash(password: String): String = when (algorithm) {
        PasswordAlgorithm.PBKDF2 -> {
            val salt = ByteArray(16).also(random::nextBytes)
            "pbkdf2-sha256\$$pbkdf2Iterations\$${b64.encodeToString(salt)}\$${b64.encodeToString(pbkdf2(password, salt, pbkdf2Iterations))}"
        }
        PasswordAlgorithm.BCRYPT -> { requireBouncy("bcrypt"); BouncyHashes.bcrypt(password, bcryptCost, ByteArray(16).also(random::nextBytes)) }
        PasswordAlgorithm.ARGON2ID -> {
            requireBouncy("argon2id")
            val salt = ByteArray(16).also(random::nextBytes)
            val out = BouncyHashes.argon2id(password, salt, argonMemoryKb, argonIterations, argonParallelism)
            "\$argon2id\$v=19\$m=$argonMemoryKb,t=$argonIterations,p=$argonParallelism\$${b64NoPad.encodeToString(salt)}\$${b64NoPad.encodeToString(out)}"
        }
    }

    /** Checks [password] against a hash made by any supported algorithm. A malformed hash is simply a mismatch. */
    fun verify(password: String, stored: String): Boolean = try {
        when {
            stored.startsWith("pbkdf2-sha256\$") -> {
                val p = stored.split('$')
                p.size == 4 && MessageDigest.isEqual(b64d.decode(p[3]), pbkdf2(password, b64d.decode(p[2]), p[1].toInt()))
            }
            stored.startsWith("\$2") -> { requireBouncy("bcrypt"); BouncyHashes.bcryptCheck(password, stored) }
            stored.startsWith("\$argon2id\$") -> {
                requireBouncy("argon2id")
                val p = stored.split('$')   // "", argon2id, v=19, m=..,t=..,p=.., salt, hash
                val params = p[3].split(',').associate { it.substringBefore('=') to it.substringAfter('=').toInt() }
                val expected = Base64.getDecoder().decode(pad(p[5]))
                MessageDigest.isEqual(expected, BouncyHashes.argon2id(password, Base64.getDecoder().decode(pad(p[4])), params.getValue("m"), params.getValue("t"), params.getValue("p"), expected.size))
            }
            else -> false
        }
    } catch (e: IllegalStateException) { throw e } catch (e: Exception) { false }

    /** True when [stored] was made by a different algorithm than this instance's, or with weaker settings: re-hash after a successful login. */
    fun needsRehash(stored: String): Boolean = when (algorithm) {
        PasswordAlgorithm.PBKDF2 -> !stored.startsWith("pbkdf2-sha256\$") || (stored.split('$').getOrNull(1)?.toIntOrNull() ?: 0) < pbkdf2Iterations
        PasswordAlgorithm.BCRYPT -> !stored.startsWith("\$2") || (stored.split('$').getOrNull(2)?.toIntOrNull() ?: 0) < bcryptCost
        PasswordAlgorithm.ARGON2ID -> {
            if (!stored.startsWith("\$argon2id\$")) true else {
                val params = stored.split('$').getOrNull(3)?.split(',')?.associate { it.substringBefore('=') to (it.substringAfter('=').toIntOrNull() ?: 0) } ?: emptyMap()
                (params["m"] ?: 0) < argonMemoryKb || (params["t"] ?: 0) < argonIterations
            }
        }
    }

    private fun pad(s: String) = s + "=".repeat((4 - s.length % 4) % 4)

    private fun pbkdf2(password: String, salt: ByteArray, iterations: Int): ByteArray =
        javax.crypto.SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(javax.crypto.spec.PBEKeySpec(password.toCharArray(), salt, iterations, 256)).encoded
}

/** Only touched when bcrypt or argon2id is used, so the JDK-only path never loads Bouncy Castle classes. */
private object BouncyHashes {
    fun bcrypt(password: String, cost: Int, salt: ByteArray): String =
        org.bouncycastle.crypto.generators.OpenBSDBCrypt.generate("2y", password.toCharArray(), salt, cost)

    fun bcryptCheck(password: String, stored: String): Boolean = org.bouncycastle.crypto.generators.OpenBSDBCrypt.checkPassword(stored, password.toCharArray())

    fun argon2id(password: String, salt: ByteArray, memoryKb: Int, iterations: Int, parallelism: Int, length: Int = 32): ByteArray {
        val params = org.bouncycastle.crypto.params.Argon2Parameters.Builder(org.bouncycastle.crypto.params.Argon2Parameters.ARGON2_id)
            .withVersion(org.bouncycastle.crypto.params.Argon2Parameters.ARGON2_VERSION_13)
            .withSalt(salt).withMemoryAsKB(memoryKb).withIterations(iterations).withParallelism(parallelism).build()
        val gen = org.bouncycastle.crypto.generators.Argon2BytesGenerator().also { it.init(params) }
        return ByteArray(length).also { gen.generateBytes(password.toByteArray(Charsets.UTF_8), it) }
    }
}
