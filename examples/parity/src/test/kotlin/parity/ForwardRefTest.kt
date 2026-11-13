package parity

import io.kest.core.*
import io.kest.testing.*
import kotlin.test.*

// ---- providers that need each other: OrderSvc -> InvoiceSvc -> OrderSvc ----
@Injectable class OrderSvc(private val invoices: ForwardRef<InvoiceSvc>) {
    fun id() = "order"
    fun invoiceFor() = invoices.get().describe()
}
@Injectable class InvoiceSvc(private val orders: OrderSvc) {
    fun describe() = "invoice for ${orders.id()}"
}
@Module(providers = [OrderSvc::class, InvoiceSvc::class]) class CycleProviderModule

// ---- a ForwardRef used as a property delegate ----
@Injectable class Left(private val betaRef: ForwardRef<Right>) {
    private val beta by betaRef
    fun viaBeta() = beta.name()
    fun name() = "left"
}
@Injectable class Right(private val alpha: Left) { fun name() = "right(" + alpha.name() + ")" }
@Module(providers = [Left::class, Right::class]) class DelegateModule

// ---- two modules that import each other ----
@Injectable class FromA(private val b: FromB) { fun hello() = "A->" + b.name() }
@Injectable class FromB { fun name() = "B" }
@Injectable class NeedsA(private val a: FromA) { fun use() = "B2 used " + a.hello() }
@Module(imports = [ModB::class], providers = [FromA::class], exports = [FromA::class]) class ModA
@Module(providers = [FromB::class, NeedsA::class], exports = [FromB::class], forwardImports = [ModA::class]) class ModB
@Module(imports = [ModA::class]) class ModulesCycleApp

class ForwardRefTest {
    @Test fun `a circular constructor dependency is broken with ForwardRef`() {
        val m = Testing.createModule<CycleProviderModule>()
        try {
            val orders = m.get<OrderSvc>()
            assertEquals("invoice for order", orders.invoiceFor(), "the handle resolves the other side when it is first used")
            assertSame(m.get<InvoiceSvc>(), m.get<InvoiceSvc>(), "providers are still singletons")
        } finally { m.close() }
    }

    @Test fun `a ForwardRef works as a property delegate`() {
        val m = Testing.createModule<DelegateModule>()
        try { assertEquals("right(left)", m.get<Left>().viaBeta()) } finally { m.close() }
    }

    @Test fun `modules that import each other through forwardImports both load and see each other's exports`() {
        val m = Testing.createModule<ModulesCycleApp>()
        try {
            assertEquals("B2 used A->B", m.get<NeedsA>().use(), "ModB uses FromA, exported by ModA, although ModA also imports ModB")
            assertEquals(2, m.container.modules.count { it.type == ModA::class || it.type == ModB::class })
        } finally { m.close() }
    }

    @Test fun `the forwardRef helper builds a handle by hand`() {
        var calls = 0
        val ref = forwardRef { calls++; "value" }
        assertEquals(0, calls); assertEquals("value", ref.get()); assertEquals("value", ref.get()); assertEquals(1, calls, "resolved once")
    }
}
