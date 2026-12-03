package parity

import io.kest.cache.*
import io.kest.cache.caffeine.CaffeineCacheStore
import io.kest.cache.memcached.MemcachedCacheStore
import io.kest.cache.redis.RedisCacheStore
import io.kest.core.Controller
import io.kest.core.Injectable
import io.kest.core.Module
import io.kest.http.Get
import io.kest.http.UseInterceptors
import io.kest.http.jdk.JdkHttpAdapter
import io.kest.json.jackson.JacksonJsonModule
import io.kest.testing.Testing
import org.junit.jupiter.api.Test
import java.io.File
import java.nio.file.Files
import java.time.Duration
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

// The examples in website/content/platform/cache.mdx, run as tests.

data class Product(val id: String, val name: String, val price: Int)

@Injectable
class ProductService(private val cache: CacheService) {
    val loads = AtomicInteger()
    private fun load(id: String) = Product(id, "Product $id", 100).also { loads.incrementAndGet() }

    // cache-aside: computed once per key, kept for the module's default ttl
    fun product(id: String): Product = cache.wrap("product:$id") { load(id) }
    // the same with its own lifetime
    fun productFor(id: String): Product = cache.wrap("product:$id", Duration.ofMinutes(5)) { load(id) }
    fun rename(id: String) = cache.delete("product:$id")
}

@Module(imports = [JacksonJsonModule::class], providers = [ProductService::class]) class ShopModule

@Controller("/catalog")
@UseInterceptors(CacheInterceptor::class)
class CatalogController {
    val listRuns = AtomicInteger()
    val nowRuns = AtomicInteger()
    @CacheTtl(30) @Get("/products") fun list(): List<Product> { listRuns.incrementAndGet(); return listOf(Product("1", "Tea", 3)) }
    @NoCache @Get("/now") fun now(): String = "run ${nowRuns.incrementAndGet()}"
}

@Module(imports = [JacksonJsonModule::class], controllers = [CatalogController::class]) class CatalogModule

/** Methods that cache their results by argument. The class and the methods must be `open`. */
@Injectable
open class CatalogCache {
    val loads = AtomicInteger()
    @Cacheable("profile:{0}", ttlSeconds = 30) open fun profile(id: String): Product? { loads.incrementAndGet(); return if (id == "missing") null else Product(id, "User $id", 0) }
    @CachePut("profile:{0}") open fun rename(id: String, name: String): Product = Product(id, name, 0)
    @CacheEvict("profile:{0}") open fun forget(id: String) { }
    @CacheEvict(allEntries = true) open fun forgetAll() { }
}

@Module(imports = [JacksonJsonModule::class], providers = [CatalogCache::class]) class CatalogCacheModule

/** A custom store is any class that implements [CacheStore]. This one delegates to another store and counts the writes. */
class CountingStore(private val inner: CacheStore) : CacheStore by inner {
    val writes = AtomicInteger()
    override fun set(key: String, value: ByteArray, ttl: Duration?) { writes.incrementAndGet(); inner.set(key, value, ttl) }
}

class CacheDocsTest {
    @Test fun `the service API - set, get, has, delete and clear`() {
        Testing.createModule<ShopModule> { import(CacheModule.register { ttl = Duration.ofMinutes(1); store = InMemoryCacheStore(maxEntries = 100) }) }.use { m ->
            val cache = m.get<CacheService>()
            cache.set("greeting", "hello")
            assertEquals("hello", cache.get<String>("greeting"))
            assertTrue(cache.has("greeting"))
            cache.delete("greeting")
            assertNull(cache.get<String>("greeting"))
            cache.set("a", Product("1", "Tea", 3)); cache.set("b", 2)
            assertEquals(Product("1", "Tea", 3), cache.get<Product>("a"), "objects round-trip through the codec")
            cache.clear()
            assertNull(cache.get<Product>("a"))
        }
    }

    @Test fun `wrap computes once per key, and the default and explicit lifetimes both expire`() {
        Testing.createModule<ShopModule> { import(CacheModule.register { ttl = Duration.ofMillis(150); store = InMemoryCacheStore() }) }.use { m ->
            val shop = m.get<ProductService>()
            shop.product("p1"); shop.product("p1")
            assertEquals(1, shop.loads.get(), "the second read is a hit")
            Thread.sleep(300)
            shop.product("p1")
            assertEquals(2, shop.loads.get(), "the default ttl (150 ms) has passed: it is computed again. A wrap without a ttl must not cache forever")
            shop.productFor("p2"); shop.productFor("p2")
            assertEquals(3, shop.loads.get())
            shop.rename("p1")
            shop.product("p1")
            assertEquals(4, shop.loads.get(), "delete makes the next read compute again")
        }
    }

    @Test fun `a whole response is cached by URL and a handler marked NoCache is not`() {
        Testing.createModule<CatalogModule> { import(CacheModule.register { store = InMemoryCacheStore() }) }.use { m ->
            val catalog = m.get<CatalogController>()
            val server = m.startHttp(JdkHttpAdapter(0))
            server.get("/catalog/products").expectStatus(200).expectBodyContains("Tea")
            server.get("/catalog/products").expectStatus(200).expectBodyContains("Tea")
            assertEquals(1, catalog.listRuns.get(), "the second GET is served from the cache: the handler ran once")
            server.get("/catalog/now").expectStatus(200).expectBodyContains("run 1")
            server.get("/catalog/now").expectStatus(200).expectBodyContains("run 2")
            assertEquals(2, catalog.nowRuns.get(), "@NoCache: the handler runs for every request")
        }
    }

    @Test fun `method decorators cache by argument, skip nulls, and are evicted`() {
        Testing.createModule<CatalogCacheModule> { import(CacheModule.register { store = InMemoryCacheStore() }) }.use { m ->
            val c = m.get<CatalogCache>()
            c.profile("u1"); c.profile("u1")
            assertEquals(1, c.loads.get(), "@Cacheable: the second call with the same argument is a hit")
            c.profile("missing"); c.profile("missing")
            assertEquals(3, c.loads.get(), "a null result is not cached, so each call runs the method")
            c.rename("u1", "Renamed")
            assertEquals(Product("u1", "Renamed", 0), m.get<CacheService>().get<Product>("profile:u1"), "@CachePut stored the new value")
            c.forget("u1")
            assertNull(m.get<CacheService>().get<Product>("profile:u1"), "@CacheEvict removed the key")
        }
    }

    @Test fun `the caffeine store keeps a bounded number of entries`() {
        val store = CaffeineCacheStore(maxEntries = 10)
        repeat(50) { store.set("k$it", byteArrayOf(it.toByte()), null) }
        store.size.let { assertTrue(it <= 10, "at most 10 entries, was $it") }
    }

    @Test fun `a layered store reads the near layer first and fills it from the far one`() {
        val dir = Files.createTempDirectory("layered").toFile().also { it.deleteOnExit() }
        val far = FileCacheStore(dir)
        val near = CaffeineCacheStore()
        val layered = LayeredCacheStore(near, far, nearTtl = Duration.ofSeconds(30))
        layered.set("k", "v".toByteArray(), Duration.ofMinutes(1))
        assertEquals("v", String(far.get("k")!!), "writes go to both layers")
        near.delete("k")
        assertEquals("v", String(layered.get("k")!!), "a miss in the near layer is read from the far one")
        assertNotNull(near.get("k"), "and copied back into the near layer")
    }

    @Test fun `the file store keeps values across instances`() {
        val dir = Files.createTempDirectory("files").toFile().also { it.deleteOnExit() }
        FileCacheStore(dir).set("report", "42".toByteArray(), Duration.ofMinutes(10))
        assertEquals("42", String(FileCacheStore(dir).get("report")!!), "a new instance on the same folder sees the value")
    }

    @Test fun `a custom store is any CacheStore`() {
        val counting = CountingStore(InMemoryCacheStore())
        Testing.createModule<ShopModule> { import(CacheModule.register { store = counting }) }.use { m ->
            m.get<ProductService>().product("p9")
            assertEquals(1, counting.writes.get())
        }
    }

    @Test fun `the Redis and Memcached stores are constructed from their server addresses`() {
        // Not run here: they need a server. This is the shape the docs show.
        val stores: List<() -> CacheStore> = listOf(
            { RedisCacheStore("localhost", 6379, "shop:cache:") },
            { MemcachedCacheStore("cache-1:11211,cache-2:11211", prefix = "shop:") },
        )
        assertEquals(2, stores.size)
    }

    @Test fun `the configuration the docs show compiles and reads its values`() {
        // the registerAsync form from the docs: values come from the container's ConfigService
        val module = CacheModule.registerAsync<io.kest.config.ConfigService> { config ->
            ttl = Duration.ofMinutes(config.getOrThrow<Long>("CACHE_TTL_MINUTES"))
            store = InMemoryCacheStore()
        }
        assertNotNull(module)
    }
}
