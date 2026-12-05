package io.kest.http

import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZonedDateTime
import java.util.UUID
import kotlin.reflect.KClass
import kotlin.reflect.KType

// NestJS's built-in transformation pipes. Bind one to a parameter, the way NestJS binds them to `@Param('id', ParseIntPipe)`:
//   @Get("/{id}") fun find(@PathParam("id", ParseIntPipe::class) id: Int) = ...
// The pipe receives the raw text of the parameter and returns the value of the declared type. A text that does not fit answers 400, with
// NestJS's message. Options such as `errorHttpStatusCode` have no equivalent: the status is always 400 (a missing value is answered by the binder).

private fun classOf(t: KType): KClass<*>? = t.classifier as? KClass<*>

private fun fail(expected: String): Nothing = throw BadRequestException("Validation failed ($expected)")

/** NestJS `ParseIntPipe`: an integer text, as the declared Int, Long, Short or Byte. */
class ParseIntPipe : Pipe {
    override fun transform(value: Any?, meta: ArgumentMetadata): Any? {
        if (value !is String) return value
        return when (classOf(meta.type)) {
            Long::class -> value.toLongOrNull()
            Short::class -> value.toShortOrNull()
            Byte::class -> value.toByteOrNull()
            else -> value.toIntOrNull()
        } ?: fail("numeric string is expected")
    }
}

/** NestJS `ParseFloatPipe`: a decimal text, as the declared Double or Float. */
class ParseFloatPipe : Pipe {
    override fun transform(value: Any?, meta: ArgumentMetadata): Any? {
        if (value !is String) return value
        val d = value.toDoubleOrNull()?.takeIf { it.isFinite() } ?: fail("numeric string is expected")
        return if (classOf(meta.type) == Float::class) d.toFloat() else d
    }
}

/** NestJS `ParseBoolPipe`: exactly `true` or `false`. */
class ParseBoolPipe : Pipe {
    override fun transform(value: Any?, meta: ArgumentMetadata): Any? {
        if (value !is String) return value
        return when (value) { "true" -> true; "false" -> false; else -> fail("boolean string is expected") }
    }
}

/** NestJS `ParseUUIDPipe`: a UUID text (any version), as a `java.util.UUID`, or as the text when the parameter is a String. */
class ParseUUIDPipe : Pipe {
    override fun transform(value: Any?, meta: ArgumentMetadata): Any? {
        if (value !is String) return value
        if (!UUID_TEXT.matches(value)) fail("uuid is expected")
        return if (classOf(meta.type) == String::class) value else UUID.fromString(value)
    }
    private companion object { val UUID_TEXT = Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}") }
}

/** NestJS `ParseEnumPipe`: the name of one constant of the declared enum type. */
class ParseEnumPipe : Pipe {
    override fun transform(value: Any?, meta: ArgumentMetadata): Any? {
        if (value !is String) return value
        val type = classOf(meta.type)?.java
        val constants = type?.takeIf { it.isEnum }?.enumConstants ?: fail("enum type is expected")
        return constants.firstOrNull { (it as Enum<*>).name == value }
            ?: fail("one of ${constants.joinToString(", ", "[", "]") { (it as Enum<*>).name }} is expected")
    }
}

/**
 * NestJS `ParseArrayPipe`: comma-separated values, each converted to the element type of the declared list (`List<Int>`, `List<UUID>`, an enum...).
 * An empty text is an empty list.
 */
class ParseArrayPipe : Pipe {
    override fun transform(value: Any?, meta: ArgumentMetadata): Any? {
        if (value !is String) return value
        val element = meta.type.arguments.firstOrNull()?.type?.let(::classOf)
        if (value.isEmpty()) return emptyList<Any>()
        return value.split(',').map { item -> convertItem(item.trim(), element) }
    }

    private fun convertItem(text: String, element: KClass<*>?): Any = when (element) {
        null, String::class -> text
        Int::class -> text.toIntOrNull() ?: fail("each value must be a numeric string")
        Long::class -> text.toLongOrNull() ?: fail("each value must be a numeric string")
        Double::class -> text.toDoubleOrNull() ?: fail("each value must be a numeric string")
        Boolean::class -> when (text) { "true" -> true; "false" -> false; else -> fail("each value must be a boolean string") }
        UUID::class -> if (UUID_TEXT.matches(text)) UUID.fromString(text) else fail("each value must be a uuid")
        else -> if (element.java.isEnum) {
            element.java.enumConstants.firstOrNull { (it as Enum<*>).name == text } ?: fail("each value must be one of the enum constants")
        } else text
    }
    private companion object { val UUID_TEXT = Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}") }
}

/** NestJS `ParseDatePipe`: an ISO 8601 text, as the declared java.time type (Instant when none fits). */
class ParseDatePipe : Pipe {
    override fun transform(value: Any?, meta: ArgumentMetadata): Any? {
        if (value !is String) return value
        return try {
            when (classOf(meta.type)) {
                LocalDate::class -> LocalDate.parse(value)
                LocalDateTime::class -> LocalDateTime.parse(value)
                OffsetDateTime::class -> OffsetDateTime.parse(value)
                ZonedDateTime::class -> ZonedDateTime.parse(value)
                else -> Instant.parse(value)
            }
        } catch (e: java.time.format.DateTimeParseException) {
            fail("ISO 8601 date string is expected")
        }
    }
}
