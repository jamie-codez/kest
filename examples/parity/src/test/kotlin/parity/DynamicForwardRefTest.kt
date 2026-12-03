package parity

import io.kest.core.*
import kotlin.test.*

// ---- two configurable modules that import each other, NestJS style: imports(forwardRef { Other.forRoot() }) ----
class DynFromA { fun hello() = "A" }
class DynNeedsA(private val a: DynFromA) { fun use() = "B used " + a.hello() }

@Module class DynAModule { companion object {
    fun forRoot(): DynamicModule = DynamicModule.create(DynAModule::class) {
        provide(DynFromA::class) { DynFromA() }
        imports(forwardRef { DynBModule.forRoot() })
    }
} }

@Module class DynBModule { companion object {
    fun forRoot(): DynamicModule = DynamicModule.create(DynBModule::class) {
        provide(DynNeedsA::class) { r -> DynNeedsA(r.get(DynFromA::class)) }
        imports(forwardRef { DynAModule.forRoot() })
    }
} }

@Module class DynRootModule

class DynamicForwardRefTest {
    @Test fun `two dynamic modules that import each other through forwardRef both load, once each`() {
        Kest.create<DynRootModule> { import(DynAModule.forRoot()) }.use { c ->
            // each module is registered once: a second registration would throw DuplicateProviderException while the container loads
            assertEquals("B used A", c.get(DynNeedsA::class).use(), "B sees A's provider although A imports B")
        }
    }

    @Test fun `a forwardRef import is loaded when only the other side is imported`() {
        Kest.create<DynRootModule> { import(DynBModule.forRoot()) }.use { c ->
            assertEquals("B used A", c.get(DynNeedsA::class).use(), "A is pulled in by B's forward import")
        }
    }

    @Test fun `the forward import is not built until the module is needed`() {
        var built = 0
        val lazy = DynamicModule.create(DynRootModule::class) { imports(forwardRef { built++; DynAModule.forRoot() }) }
        assertEquals(0, built, "nothing is built while the module is declared")
        Kest.create<DynRootModule> { import(lazy) }.use { c -> assertEquals("A", c.get(DynFromA::class).hello()) }
        assertEquals(1, built, "built once, when the container loaded it")
    }
}
