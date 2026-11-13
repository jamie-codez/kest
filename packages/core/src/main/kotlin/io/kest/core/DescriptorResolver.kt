package io.kest.core

/**
 * Builds the [ModuleDescriptor] of a module class that has no descriptor generated at build time. The `reflect` package provides one that reads the
 * annotations with reflection, which is how Scala, Groovy and Java built without KSP use Kest. Found with [java.util.ServiceLoader]
 * (`META-INF/services/io.kest.core.DescriptorResolver`). Return `null` for a class you cannot handle.
 */
interface DescriptorResolver {
    fun resolve(module: Class<*>): ModuleDescriptor?
}
