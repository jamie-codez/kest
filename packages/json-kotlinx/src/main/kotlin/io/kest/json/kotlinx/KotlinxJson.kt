package io.kest.json.kotlinx

import io.kest.core.Injectable
import io.kest.core.Module
import io.kest.http.Codec
import kotlinx.serialization.json.Json
import kotlinx.serialization.serializer
import kotlin.reflect.KType

/**
 * JSON via kotlinx.serialization: compile-time serializers, no reflection, native-image friendly.
 * DTOs must be @Serializable (apply the `kotlin("plugin.serialization")` Gradle plugin).
 */
@Injectable(binds = [Codec::class])
class KotlinxCodec(private val json: Json = Json { ignoreUnknownKeys = true }) : Codec {

    override fun decode(bytes: ByteArray, type: KType): Any? =
        json.decodeFromString(serializer(type), String(bytes, Charsets.UTF_8))

    override fun encode(value: Any, type: KType?): ByteArray {
        val text = if (type != null) json.encodeToString(serializer(type), value)
        else json.encodeToString(serializer(value.javaClass), value)
        return text.toByteArray(Charsets.UTF_8)
    }
}

/** `imports = [KotlinxJsonModule::class]` registers the kotlinx codec for the HTTP layer. */
@Module(providers = [KotlinxCodec::class], exports = [Codec::class])
class KotlinxJsonModule
