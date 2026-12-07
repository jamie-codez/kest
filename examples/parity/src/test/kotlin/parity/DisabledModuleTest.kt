package parity

import io.kest.config.ConditionalModule
import io.kest.core.*
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.*

// NestJS ConditionalModule.registerWhen: a module whose condition is off contributes nothing, not even the providers of its @Module.
@Injectable class NmDisabledService { init { started.incrementAndGet() } companion object { val started = AtomicInteger() } }

@Module(providers = [NmDisabledService::class]) class NmDisabledModule

@Module class NmDisabledRoot

class DisabledModuleTest {
    @Test fun `a module whose condition is off registers none of its static providers`() {
        NmDisabledService.started.set(0)
        val off = ConditionalModule.registerWhen(DynamicModule.create(NmDisabledModule::class) {}) { _ -> false }
        Kest.create<NmDisabledRoot> { import(off) }.use { c ->
            assertNull(c.getOrNull(NmDisabledService::class), "the static provider of a disabled module is not registered")
            assertEquals(0, NmDisabledService.started.get(), "and it is never built")
        }
    }

    @Test fun `the same module with its condition on registers its static providers`() {
        NmDisabledService.started.set(0)
        val on = ConditionalModule.registerWhen(DynamicModule.create(NmDisabledModule::class) {}) { _ -> true }
        Kest.create<NmDisabledRoot> { import(on) }.use { c ->
            assertNotNull(c.getOrNull(NmDisabledService::class))
            assertEquals(1, NmDisabledService.started.get())
        }
    }
}
