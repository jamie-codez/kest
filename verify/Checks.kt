import io.kest.core.*

class A(val b: B) ; class B(val a: A)
interface Repo ; class RealRepo : Repo ; class FakeRepo : Repo
class Svc(val repo: Repo) : OnShutdown { override fun onShutdown() { log += "svc.shutdown" } }
class Counter
class NeedsInject { val c: Counter by inject() }
val log = ArrayList<String>()

object M1 : ModuleDescriptor(
    type = String::class,
    providers = listOf(
        ProviderDef(RealRepo::class, binds = listOf(Repo::class)) { RealRepo() },
        ProviderDef(Svc::class) { r -> Svc(r.get(Repo::class)) },
        ProviderDef(Counter::class, scope = Scope.TRANSIENT) { Counter() },
    ),
)
object Cyclic : ModuleDescriptor(type = Int::class, providers = listOf(
    ProviderDef(A::class) { r -> A(r.get(B::class)) }, ProviderDef(B::class) { r -> B(r.get(A::class)) }))
object Dup : ModuleDescriptor(type = Long::class, imports = listOf(M1), providers = listOf(ProviderDef(RealRepo::class) { RealRepo() }))

fun check(name: String, ok: Boolean) { println((if (ok) "PASS " else "FAIL ") + name); if (!ok) System.exit(1) }
inline fun <reified E : Throwable> throws(block: () -> Unit): Boolean = try { block(); false } catch (e: Throwable) { e is E }

fun main() {
    val c = Kest.create(M1)
    check("interface resolves to bound impl", c.get(Repo::class) is RealRepo)
    check("singleton is shared across keys", c.get(Repo::class) === c.get(RealRepo::class))
    check("transient creates new instance each time", c.get(Counter::class) !== c.get(Counter::class))
    check("missing provider throws", throws<ProviderNotFoundException> { c.get(String::class) })
    val t = Kest.create(M1) { override<Repo>(FakeRepo()) }
    check("override replaces bound interface", t.get(Repo::class) is FakeRepo && t.get(Svc::class).repo is FakeRepo)
    c.close(); check("shutdown hook runs on close", "svc.shutdown" in log)
    check("constructor cycle is detected", throws<CircularDependencyException> { Kest.create(Cyclic) })
    check("duplicate provider key is rejected", throws<DuplicateProviderException> { Kest.create(Dup) })
    check("by inject() outside container fails clearly", throws<KestException> { NeedsInject().c })
    check("descriptor lookup error is helpful", runCatching { Kest.descriptorOf(String::class) }.exceptionOrNull()?.message?.contains("kest-processor") == true)
}
