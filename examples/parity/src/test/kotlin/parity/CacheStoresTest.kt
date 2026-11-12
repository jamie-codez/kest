package parity

import io.kest.cache.*
import io.kest.cache.caffeine.CaffeineCacheStore
import io.kest.cache.memcached.MemcachedCacheStore
import io.kest.cache.redis.RedisCacheStore
import io.kest.core.*
import io.kest.json.jackson.JacksonJsonModule
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket
import java.time.Duration
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.*

data class CachedProfile(val id: String, val name: String)

@Injectable
open class Directory {
    val loads = AtomicInteger()
    @Cacheable("profile:{0}", ttlSeconds = 30) open fun find(id: String): CachedProfile? { loads.incrementAndGet(); return if (id == "missing") null else CachedProfile(id, "User $id") }
    @CachePut("profile:{0}") open fun rename(id: String, name: String): CachedProfile = CachedProfile(id, name)
    @CacheEvict("profile:{0}") open fun forget(id: String) { }
    @CacheEvict(allEntries = true) open fun forgetAll() { }
    @Cacheable open fun squares(n: Int): List<Int> { loads.incrementAndGet(); return (1..n).map { it * it } }
}
@Module(imports = [JacksonJsonModule::class], providers = [Directory::class]) class DirModule

class CacheStoresTest {
    private fun up(port: Int) = try { Socket().use { it.connect(InetSocketAddress("localhost", port), 400); true } } catch (e: Exception) { false }

    /** What every store promises, however it keeps the bytes. */
    private fun contract(name: String, store: CacheStore, lists: Boolean = true) {
        store.clear()
        assertNull(store.get("nope"), "$name: a miss")
        store.set("a", "1".toByteArray(), null); store.set("b", "2".toByteArray(), Duration.ofSeconds(30))
        assertEquals("1", String(store.get("a")!!), name); assertEquals("2", String(store.get("b")!!))
        store.set("a", "one".toByteArray(), null); assertEquals("one", String(store.get("a")!!), "$name: overwrite")
        store.set("short", "x".toByteArray(), Duration.ofMillis(300)); assertNotNull(store.get("short")); Thread.sleep(1_600); assertNull(store.get("short"), "$name: expiry")
        store.set("odd key/with:chars and spaces", "v".toByteArray(), null); assertEquals("v", String(store.get("odd key/with:chars and spaces")!!), "$name: awkward keys")
        store.set("bin", byteArrayOf(0, 1, -1, 127, -128), null); assertContentEquals(byteArrayOf(0, 1, -1, 127, -128), store.get("bin"), "$name: binary values")
        if (lists) assertTrue(store.keys().containsAll(listOf("a", "b")), "$name: keys ${store.keys()}")
        store.delete("a"); assertNull(store.get("a"), "$name: delete"); assertNotNull(store.get("b"))
        store.clear(); assertNull(store.get("b"), "$name: clear"); store.set("after", "ok".toByteArray(), null); assertEquals("ok", String(store.get("after")!!), "$name: usable after clear")
        // many threads at once
        val pool = Executors.newFixedThreadPool(16)
        try { (0 until 16).map { t -> pool.submit { repeat(100) { n -> store.set("t$t-$n", "v$t-$n".toByteArray(), null); check(String(store.get("t$t-$n")!!) == "v$t-$n") } } }.forEach { it.get() } } finally { pool.shutdown() }
        assertEquals("v7-42", String(store.get("t7-42")!!), "$name: concurrent writers")
        store.clear()
    }

    @Test fun `the in-memory, Caffeine, file and layered stores keep the same promises`() {
        contract("memory", InMemoryCacheStore(10_000))
        contract("caffeine", CaffeineCacheStore(10_000))
        val dir = kotlin.io.path.createTempDirectory("kest-cache").toFile(); dir.deleteOnExit()
        contract("file", FileCacheStore(dir))
        contract("layered memory+file", LayeredCacheStore(CaffeineCacheStore(), FileCacheStore(File(dir, "far")), Duration.ofMillis(500)))
        // the file store survives a restart
        val f1 = FileCacheStore(File(dir, "persist")); f1.set("keep", "me".toByteArray(), null); assertEquals("me", String(FileCacheStore(File(dir, "persist")).get("keep")!!), "a new instance on the same directory sees the entry")
        // Caffeine bounds its size
        val small = CaffeineCacheStore(50); repeat(500) { small.set("k$it", ByteArray(1), null) }; Thread.sleep(100); assertTrue(small.size <= 60, "bounded: ${small.size}")
        // the near layer answers without the far one, and a delete reaches both
        val far = InMemoryCacheStore(); val layered = LayeredCacheStore(CaffeineCacheStore(), far, null)
        layered.set("x", "1".toByteArray(), null); far.delete("x"); assertEquals("1", String(layered.get("x")!!), "served from the near layer"); layered.delete("x"); assertNull(layered.get("x"))
        far.set("y", "2".toByteArray(), null); assertEquals("2", String(layered.get("y")!!), "falls back to the far layer"); far.delete("y"); assertEquals("2", String(layered.get("y")!!), "and fills the near layer")
    }

    @Test fun `Redis and Memcached stores keep the same promises, and a near layer works in front of them`() {
        assumeTrue(up(56379), "redis is not running (tools/test-infra.sh up brokers)")
        contract("redis", RedisCacheStore("localhost", 56379, "kest:test:contract:"))
        contract("layered caffeine+redis", LayeredCacheStore(CaffeineCacheStore(), RedisCacheStore("localhost", 56379, "kest:test:layered:"), Duration.ofMillis(500)))
        assumeTrue(up(51211), "memcached is not running (tools/test-infra.sh up brokers)")
        MemcachedCacheStore("localhost:51211", "kest:test:${System.nanoTime()}:").use { mc ->
            contract("memcached", mc, lists = false)
            assertFailsWith<UnsupportedOperationException> { mc.keys() }
            // two stores with different prefixes on one server do not see (or clear) each other
            MemcachedCacheStore("localhost:51211", "kest:other:${System.nanoTime()}:").use { other -> mc.set("shared", "mine".toByteArray(), null); other.set("shared", "theirs".toByteArray(), null); mc.clear(); assertNull(mc.get("shared")); assertEquals("theirs", String(other.get("shared")!!), "clear() is scoped to this cache") }
            // a second client with the same prefix shares the data
            val prefix = "kest:test:${System.nanoTime()}:"
            MemcachedCacheStore("localhost:51211", prefix).use { a -> MemcachedCacheStore("localhost:51211", prefix).use { b -> a.set("k", "v".toByteArray(), null); assertEquals("v", String(b.get("k")!!), "shared between instances"); b.clear(); assertNull(a.get("k"), "and cleared for both") } }
        }
    }

    @Test fun `Cacheable, CachePut and CacheEvict wrap methods`() {
        val app = Kest.create<DirModule> { import(CacheModule.register { store = CaffeineCacheStore() }) }
        try {
            val dir = app.get(Directory::class)
            assertEquals(CachedProfile("1", "User 1"), dir.find("1")); assertEquals(CachedProfile("1", "User 1"), dir.find("1")); assertEquals(1, dir.loads.get(), "the second call hit the cache")
            assertEquals("User 2", dir.find("2")!!.name); assertEquals(2, dir.loads.get(), "another argument is another entry")
            assertNull(dir.find("missing")); assertNull(dir.find("missing")); assertEquals(4, dir.loads.get(), "null results are not cached")
            dir.rename("1", "Renamed"); assertEquals("Renamed", dir.find("1")!!.name, "CachePut replaced the entry"); assertEquals(4, dir.loads.get())
            dir.forget("1"); assertEquals("User 1", dir.find("1")!!.name, "CacheEvict removed it, so the method ran again"); assertEquals(5, dir.loads.get())
            assertEquals(listOf(1, 4, 9), dir.squares(3)); assertEquals(listOf(1, 4, 9), dir.squares(3)); assertEquals(6, dir.loads.get(), "a collection result is cached and decoded back as a list")
            dir.forgetAll(); dir.find("1"); dir.squares(3); assertEquals(8, dir.loads.get(), "allEntries cleared everything")
            // many threads asking for the same key: all get the right value
            val pool = Executors.newFixedThreadPool(16)
            try { assertTrue((1..400).map { n -> pool.submit<CachedProfile?> { dir.find("p${n % 10}") } }.all { it.get()!!.id.startsWith("p") }) } finally { pool.shutdown() }
        } finally { app.close() }
    }
}
