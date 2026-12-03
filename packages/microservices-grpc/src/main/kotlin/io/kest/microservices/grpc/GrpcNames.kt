package io.kest.microservices.grpc

import io.grpc.EquivalentAddressGroup
import io.grpc.NameResolver
import io.grpc.NameResolverProvider
import io.grpc.NameResolverRegistry
import io.grpc.Status
import io.grpc.StatusOr
import java.net.InetSocketAddress
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Names for gRPC services that run on several hosts. A name is registered with its hosts (`host:port`), and a client connected to
 * `kest:///name` spreads its calls over them with round-robin. [update] replaces the hosts of a name at any time: channels that are
 * already open pick the change up, so a host can be added or removed without restarting the clients. Targets grpc resolves itself
 * (`dns:///api.internal:9090`, `host:port`) work as before.
 */
object GrpcNames {
    private val hosts = ConcurrentHashMap<String, List<InetSocketAddress>>()
    private val resolvers = ConcurrentHashMap<String, MutableSet<KestNameResolver>>()
    private val installed = AtomicBoolean(false)

    /** Sets the hosts of [name] to [endpoints], each `host:port`. With no endpoints the name stops resolving. */
    fun update(name: String, vararg endpoints: String) {
        install()
        hosts[name] = endpoints.map { endpoint ->
            val at = endpoint.lastIndexOf(':')
            require(at > 0 && endpoint.substring(at + 1).toIntOrNull() != null) { "'$endpoint' is not host:port" }
            InetSocketAddress(endpoint.substring(0, at), endpoint.substring(at + 1).toInt())
        }
        resolvers[name]?.forEach { it.publish() }
    }

    /** Registers the `kest` scheme with grpc, once. Clients that use a `kest:///` target call this first. */
    internal fun install() {
        if (installed.compareAndSet(false, true)) NameResolverRegistry.getDefaultRegistry().register(KestNameProvider)
    }

    internal fun addresses(name: String): List<InetSocketAddress> = hosts[name].orEmpty()

    internal fun watch(name: String, resolver: KestNameResolver) { resolvers.computeIfAbsent(name) { ConcurrentHashMap.newKeySet() } += resolver }
    internal fun unwatch(name: String, resolver: KestNameResolver) { resolvers[name]?.remove(resolver) }
}

private object KestNameProvider : NameResolverProvider() {
    override fun isAvailable(): Boolean = true
    override fun priority(): Int = 5
    override fun getDefaultScheme(): String = "kest"
    override fun newNameResolver(targetUri: URI, args: NameResolver.Args): NameResolver? =
        if (targetUri.scheme == "kest") KestNameResolver(targetUri.path.trim('/')) else null
}

internal class KestNameResolver(private val name: String) : NameResolver() {
    private var listener: Listener2? = null

    override fun getServiceAuthority(): String = name

    override fun start(listener: Listener2) {
        this.listener = listener
        GrpcNames.watch(name, this)
        publish()
    }

    /** Hands the current hosts of the name to grpc; grpc then rebalances its open connections. */
    fun publish() {
        val l = listener ?: return
        val addresses = GrpcNames.addresses(name)
        if (addresses.isEmpty()) {
            l.onError(Status.UNAVAILABLE.withDescription("No hosts are registered for kest:///$name"))
            return
        }
        l.onResult(NameResolver.ResolutionResult.newBuilder()
            .setAddressesOrError(StatusOr.fromValue(addresses.map { EquivalentAddressGroup(it) })).build())
    }

    override fun refresh() = publish()

    override fun shutdown() {
        GrpcNames.unwatch(name, this)
        listener = null
    }
}
