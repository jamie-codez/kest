package plat

import io.kest.storage.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.file.Files
import java.time.Duration
import java.time.Instant
import kotlin.test.*

class StorageTest {
    @Test fun `SigV4 reproduces the signature in the AWS documentation`() {
        // "GET Object" example from the AWS Signature Version 4 documentation
        val sig = SigV4.signature("GET", "/test.txt", emptyMap(),
            sortedMapOf("host" to "examplebucket.s3.amazonaws.com", "range" to "bytes=0-9", "x-amz-content-sha256" to "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", "x-amz-date" to "20130524T000000Z"),
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", "20130524T000000Z", "us-east-1", "s3", "wJalrXUtnFEMI/K7MDENG/bPxRfiCYEXAMPLEKEY")
        assertEquals("f0e8bdb87c964420e857bd35b5d6ed310bd44f0170aba48dd91039c6036bdb41", sig)
        // the pre-signed URL example from the same documentation
        val s3 = S3Storage("https://s3.amazonaws.com", "us-east-1", "examplebucket", "AKIAIOSFODNN7EXAMPLE", "wJalrXUtnFEMI/K7MDENG/bPxRfiCYEXAMPLEKEY", pathStyle = false, clock = { Instant.parse("2013-05-24T00:00:00Z") })
        val url = s3.signedUrl("test.txt", Duration.ofSeconds(86400))
        assertTrue(url.startsWith("https://examplebucket.s3.amazonaws.com/test.txt?") && "X-Amz-Signature=aeeed9bbccd4d02ee5c0109b86d86835f995330da4c265957d157751f604d404" in url, url)
    }

    @Test fun `local storage keeps files, content types and listings, and refuses keys that leave the directory`() {
        val dir = Files.createTempDirectory("kest-storage"); val st = StorageService(LocalStorage(dir))
        st.put("avatars/42.png", byteArrayOf(1, 2, 3), "image/png"); st.put("avatars/7.txt", "hello".toByteArray()); st.put("docs/a/b.txt", "deep".toByteArray(), "text/plain")
        st.get("avatars/42.png")!!.use { assertEquals(listOf<Byte>(1, 2, 3), it.readBytes().toList()); assertEquals("image/png", it.info.contentType); assertEquals(3L, it.info.size) }
        assertEquals("hello", String(st.get("avatars/7.txt")!!.readBytes())); assertTrue(st.exists("docs/a/b.txt")); assertNull(st.get("nope")); assertFalse(st.exists("nope"))
        assertEquals(listOf("avatars/42.png", "avatars/7.txt"), st.list("avatars/").map { it.key }, "listing by prefix, without the bookkeeping files"); assertEquals(3, st.list().size)
        st.put("avatars/42.png", byteArrayOf(9), null); assertEquals(1L, st.head("avatars/42.png")!!.size, "overwritten")
        assertTrue(st.delete("avatars/42.png")); assertFalse(st.delete("avatars/42.png")); assertNull(st.get("avatars/42.png"))
        for (bad in listOf("../etc/passwd", "a/../../x", "/abs", "a/./b", "", "a\u0000b", "x".repeat(2000))) assertFailsWith<StorageException>("[$bad]") { st.put(bad, byteArrayOf(1)) }
        assertTrue(Files.list(dir).use { s -> s.noneMatch { it.fileName.toString().endsWith(".part") } }, "no half-written files left behind")
        val mem = StorageService(InMemoryStorage()); mem.put("a/b", "x".toByteArray(), "text/plain"); assertEquals("x", String(mem.get("a/b")!!.readBytes())); assertEquals(1, mem.list("a/").size); assertNull(mem.signedUrl("a/b"))
    }

    @Test fun `S3-compatible storage against a real RustFS server`() {
        assumeTrue(runCatching { Socket().use { it.connect(InetSocketAddress("localhost", 59000), 400) }; true }.getOrDefault(false), "RustFS is not running (tools/test-infra.sh up storage)")
        val s3 = S3Storage("http://localhost:59000", "us-east-1", "kest-test", "kestkest", "kestkest123", pathStyle = true)
        s3.createBucket(); val st = StorageService(s3)
        val key = "t/${System.nanoTime()}/a b+c.txt"                        // spaces and plus signs in a key are encoded correctly
        st.put(key, "hello s3".toByteArray(), "text/plain")
        st.get(key)!!.use { assertEquals("hello s3", String(it.readBytes())); assertEquals("text/plain", it.info.contentType) }
        assertTrue(st.exists(key)); assertTrue(st.list("t/").any { it.key == key })
        val link = st.signedUrl(key, Duration.ofMinutes(5))!!
        val viaLink = java.net.http.HttpClient.newHttpClient().send(java.net.http.HttpRequest.newBuilder(java.net.URI(link)).build(), java.net.http.HttpResponse.BodyHandlers.ofString())
        assertEquals(200, viaLink.statusCode()); assertEquals("hello s3", viaLink.body(), "a pre-signed link works without credentials")
        assertTrue(st.delete(key)); assertNull(st.get(key)); assertFalse(st.delete(key))
        assertFailsWith<StorageException> { StorageService(S3Storage("http://localhost:59000", "us-east-1", "kest-test", "kestkest", "wrong-secret")).put("x", byteArrayOf(1)) }
    }
}
