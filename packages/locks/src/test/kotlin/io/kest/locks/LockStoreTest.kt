package io.kest.locks

import java.time.Duration
import kotlin.test.*

class LockStoreTest {
    @Test fun `only one holder at a time, and closing the lock lets the next one in`() {
        val service = LockService(InMemoryLockStore())
        val first = service.tryLock("invoice-7", Duration.ofSeconds(30))
        assertNotNull(first)
        assertNull(service.tryLock("invoice-7", Duration.ofSeconds(30)), "a second holder must wait")
        assertNotNull(service.tryLock("invoice-8", Duration.ofSeconds(30)), "other keys are independent")
        first.close()
        assertNotNull(service.tryLock("invoice-7", Duration.ofSeconds(30)))
    }

    @Test fun `a lock that is not renewed in time expires and can be taken`() {
        val service = LockService(InMemoryLockStore())
        assertNotNull(service.tryLock("job", Duration.ofMillis(30)))
        Thread.sleep(80)
        assertNotNull(service.tryLock("job", Duration.ofSeconds(30)))
    }

    @Test fun `only the holder can renew, and a renewal keeps the lock past its first time`() {
        val store = InMemoryLockStore()
        val held = store.tryAcquire("report", Duration.ofMillis(60))!!
        assertTrue(held.renew(Duration.ofSeconds(30)))
        Thread.sleep(100)
        assertNull(store.tryAcquire("report", Duration.ofSeconds(30)), "the renewed lock is still held")
        held.close()
    }

    @Test fun `withLock runs the block and releases the lock afterwards, even when it throws`() {
        val service = LockService(InMemoryLockStore())
        assertEquals(42, service.withLock("calc") { 42 })
        assertFailsWith<IllegalStateException> { service.withLock("calc") { error("boom") } }
        assertNotNull(service.tryLock("calc"), "the lock was released after the failure")
    }

    @Test fun `ifFree skips the block when someone else holds the lock`() {
        val service = LockService(InMemoryLockStore())
        val held = service.tryLock("nightly")!!
        assertNull(service.ifFree("nightly") { "ran" })
        held.close()
        assertEquals("ran", service.ifFree("nightly") { "ran" })
    }

    @Test fun `lock gives up after the wait and says which key it could not take`() {
        val service = LockService(InMemoryLockStore())
        service.tryLock("busy")
        val error = assertFailsWith<LockNotAcquiredException> {
            service.lock("busy", wait = Duration.ofMillis(60), pollMillis = 10)
        }
        assertEquals("busy", error.key)
    }
}
