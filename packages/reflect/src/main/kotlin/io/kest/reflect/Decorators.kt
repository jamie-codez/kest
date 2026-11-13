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
 */
internal fun decoratorsOf(target: AnnotatedElement, visiting: MutableSet<Class<*>> = HashSet()): Decorators {
    val guards = LinkedHashSet<KClass<out Guard>>(); val interceptors = LinkedHashSet<KClass<out Interceptor>>()
    val filters = LinkedHashSet<KClass<out ExceptionFilter>>(); val pipes = LinkedHashSet<KClass<out Pipe>>()
    val versions = ArrayList<String>(); val metadata = ArrayList<Annotation>()
    for (a in target.annotations) {
        when (a) {
            is UseGuards -> { guards += a.value; continue }
            is UseInterceptors -> { interceptors += a.value; continue }
            is UseFilters -> { filters += a.value; continue }
            is UsePipes -> { pipes += a.value; continue }
            is Version -> { versions += a.value; continue }
        }
        val type = a.annotationClass.java
        val name = type.name
        if (name.startsWith("java.") || name.startsWith("kotlin.") || name.startsWith("scala.") || name.startsWith("groovy.") || name.startsWith("org.codehaus.")) continue
        if (visiting.add(type)) {
            val inner = decoratorsOf(type, visiting)
            guards += inner.guards; interceptors += inner.interceptors; filters += inner.filters; pipes += inner.pipes; versions += inner.versions; metadata += inner.metadata
            visiting.remove(type)
        }
        val guarded = type.getAnnotation(Guarded::class.java); val intercepted = type.getAnnotation(Intercepted::class.java)
        val readable = type.isAnnotationPresent(io.kest.http.Metadata::class.java)
        if (guarded == null && intercepted == null && !readable) continue
        guarded?.let { guards += it.guard }; intercepted?.let { interceptors += it.interceptor }
        metadata += a
    }
    return Decorators(guards.toList(), metadata, interceptors.toList(), filters.toList(), pipes.toList(), versions)
}
