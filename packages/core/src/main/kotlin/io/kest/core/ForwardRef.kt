package io.kest.core

import kotlin.reflect.KProperty

/**
 * A reference to a provider that is looked up **when it is first used**, not when its owner is built. It breaks a circular constructor dependency,
 * exactly what NestJS `@Inject(forwardRef(() => B))` is for:
 * ```
 * @Injectable class OrderService(private val invoices: ForwardRef<InvoiceService>) { fun total(id: String) = invoices.get().forOrder(id) }
 * @Injectable class InvoiceService(private val orders: OrderService)                 // OrderService -> InvoiceService -> OrderService
 * ```
 * Declare the parameter as `ForwardRef<T>` and the processor does the rest: `T` is still checked for visibility at build time, the cycle is allowed, and
 * the container passes a handle that resolves `T` on first use. Use it as `ref.get()`, or as a property delegate: `private val invoices by invoicesRef`.
 * Do not call `get()` while constructing (in `init` or a property initialiser): the other side may not exist yet. The other, equivalent way is `by inject()`.
 * For a cycle between **modules** see `@Module(forwardImports = ...)`.
 */
class ForwardRef<T : Any>(private val resolve: () -> T) {
    private val value: T by lazy(LazyThreadSafetyMode.PUBLICATION, resolve)
    /** The provider, resolved on first call. */
    fun get(): T = value
    operator fun getValue(thisRef: Any?, property: KProperty<*>): T = value
}

/** NestJS `forwardRef(() => X)` for code you write by hand (the processor builds the handle for a `ForwardRef<T>` constructor parameter itself). */
fun <T : Any> forwardRef(resolve: () -> T): ForwardRef<T> = ForwardRef(resolve)
