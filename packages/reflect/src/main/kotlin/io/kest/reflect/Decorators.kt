package io.kest.reflect

import io.kest.http.Guard
import io.kest.http.Guarded
import io.kest.http.Intercepted
import io.kest.http.Interceptor
import io.kest.http.ExceptionFilter
import io.kest.http.Pipe
import io.kest.http.UseFilters
import io.kest.http.UseGuards
import io.kest.http.UseInterceptors
import io.kest.http.UsePipes
import io.kest.http.Version
import java.lang.reflect.AnnotatedElement
import kotlin.reflect.KClass

/** What a controller or handler declares through decorators; the run-time counterpart of the processor's `decoratorsOf`. */
internal class Decorators(
    val guards: List<KClass<out Guard>>, val metadata: List<Annotation>, val interceptors: List<KClass<out Interceptor>>,
    val filters: List<KClass<out ExceptionFilter>>, val pipes: List<KClass<out Pipe>>, val versions: List<String>,
)

/**
 * `@UseGuards`, `@UseInterceptors`, `@UseFilters`, `@UsePipes`, `@Version`, plus any annotation whose own declaration carries `@Guarded(G)` (adds G and stays readable),
 * `@Intercepted(I)` or `@Metadata` (readable only). An annotation that itself carries decorators applies them all: that is how composite decorators work.
 *
 * The four `Use*` annotations, `@Guarded` and `@Intercepted` are repeatable: `@UseGuards(A) @UseGuards(B)` applies both, in order.
 * `getAnnotationsByType` returns the repeated form too, so every entry is read.
 */
internal fun decoratorsOf(target: AnnotatedElement, visiting: MutableSet<Class<*>> = HashSet()): Decorators {
    val guards = LinkedHashSet<KClass<out Guard>>(); val interceptors = LinkedHashSet<KClass<out Interceptor>>()
    val filters = LinkedHashSet<KClass<out ExceptionFilter>>(); val pipes = LinkedHashSet<KClass<out Pipe>>()
    val versions = ArrayList<String>(); val metadata = ArrayList<Annotation>()
    for (g in target.getAnnotationsByType(UseGuards::class.java)) guards += g.value
    for (i in target.getAnnotationsByType(UseInterceptors::class.java)) interceptors += i.value
    for (f in target.getAnnotationsByType(UseFilters::class.java)) filters += f.value
    for (p in target.getAnnotationsByType(UsePipes::class.java)) pipes += p.value
    for (v in target.getAnnotationsByType(Version::class.java)) versions += v.value
    for (a in target.annotations) {
        if (a is UseGuards || a is UseInterceptors || a is UseFilters || a is UsePipes || a is Version) continue
        // The container of a repeated `Use*` annotation was read above; it is not a decorator of its own.
        if (a.annotationClass.java.enclosingClass in REPEATED_CONTAINERS_OF) continue
        val type = a.annotationClass.java
        val name = type.name
        if (name.startsWith("java.") || name.startsWith("kotlin.") || name.startsWith("scala.") || name.startsWith("groovy.") || name.startsWith("org.codehaus.")) continue
        if (visiting.add(type)) {
            val inner = decoratorsOf(type, visiting)
            guards += inner.guards; interceptors += inner.interceptors; filters += inner.filters; pipes += inner.pipes; versions += inner.versions; metadata += inner.metadata
            visiting.remove(type)
        }
        val guardedAll = type.getAnnotationsByType(Guarded::class.java); val interceptedAll = type.getAnnotationsByType(Intercepted::class.java)
        val readable = type.isAnnotationPresent(io.kest.http.Metadata::class.java)
        if (guardedAll.isEmpty() && interceptedAll.isEmpty() && !readable) continue
        guardedAll.forEach { guards += it.guard }; interceptedAll.forEach { interceptors += it.interceptor }
        metadata += a
    }
    return Decorators(guards.toList(), metadata, interceptors.toList(), filters.toList(), pipes.toList(), versions)
}

/** The containers the compiler generates for the repeatable decorators: `UseGuards.Container` and so on. */
private val REPEATED_CONTAINERS_OF = setOf(UseGuards::class.java, UseInterceptors::class.java, UseFilters::class.java, UsePipes::class.java, Guarded::class.java, Intercepted::class.java)
