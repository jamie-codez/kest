package io.kest.json.jackson

import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import io.kest.core.Injectable
import io.kest.core.Module
import io.kest.http.Codec
import kotlin.reflect.KType
import kotlin.reflect.javaType

/**
 * JSON via Jackson: works with plain Kotlin data classes and with Java POJOs/records.
 * Pass your own [ObjectMapper] to customise (e.g. `Kest.create<AppModule> { override(myMapper) }`).
 */
@Injectable(binds = [Codec::class])
class JacksonCodec(mapper: ObjectMapper? = null) : Codec {

    private val mapper: ObjectMapper = mapper
        ?: jacksonObjectMapper()
            .registerModule(com.fasterxml.jackson.datatype.jsr310.JavaTimeModule())
            .findAndRegisterModules()          // picks up jackson-module-scala, jackson-module-parameter-names... when they are on the classpath
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)
            .configure(com.fasterxml.jackson.databind.SerializationFeature.WRITE_DATES_AS_TIMESTAMPS, false)
            .withKestAnnotations()

    @OptIn(ExperimentalStdlibApi::class)
    override fun decode(bytes: ByteArray, type: KType): Any? =
        mapper.readValue(bytes, mapper.typeFactory.constructType(type.javaType))

    override fun decode(bytes: ByteArray, type: java.lang.reflect.Type): Any? = mapper.readValue(bytes, mapper.typeFactory.constructType(type))

    override fun encode(value: Any, type: KType?): ByteArray = mapper.writeValueAsBytes(value)

    /** Serialises with a view: properties restricted to groups show only when one of [groups] (or a subtype) is active. Used by `ClassSerializerInterceptor`. */
    fun writeWithView(value: Any, view: Class<*>, groups: List<Class<*>>): ByteArray {
        // a response may ask for several groups: a property is shown if ANY of them matches, so serialise with the mapper's view matching per property
        val m = mapper.copy().setConfig(mapper.serializationConfig.withView(view))
        if (groups.size <= 1) return m.writeValueAsBytes(value)
        return mapper.copy().setAnnotationIntrospector(MultiGroupIntrospector(groups.toSet(), mapper.serializationConfig.annotationIntrospector)).writeValueAsBytes(value)
    }
}

/** `imports = [JacksonJsonModule::class]` registers the Jackson codec for the HTTP layer. */
@Module(providers = [JacksonCodec::class, ClassSerializerInterceptor::class], exports = [Codec::class, ClassSerializerInterceptor::class])
class JacksonJsonModule

/** Shows a group-restricted property when ANY requested group is among its groups (Jackson views allow just one active view). */
internal class MultiGroupIntrospector(private val active: Set<Class<*>>, delegate: com.fasterxml.jackson.databind.AnnotationIntrospector) : com.fasterxml.jackson.databind.introspect.AnnotationIntrospectorPair(delegate, delegate) {
    override fun hasIgnoreMarker(m: com.fasterxml.jackson.databind.introspect.AnnotatedMember): Boolean {
        val groups = m.getAnnotation(Expose::class.java)?.groups?.map { it.java } ?: KestIntrospectorLookup.groups(m) ?: return super.hasIgnoreMarker(m)
        return groups.isNotEmpty() && groups.none { g -> active.any { a -> g.isAssignableFrom(a) } } || super.hasIgnoreMarker(m)
    }
}
