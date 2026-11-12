package io.kest.graphql

import graphql.language.*
import graphql.schema.Coercing
import graphql.schema.CoercingParseLiteralException
import graphql.schema.CoercingParseValueException
import graphql.schema.CoercingSerializeException
import graphql.schema.GraphQLScalarType
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.util.UUID

/**
 * Custom scalars that are ready to use: declare them in the SDL (`scalar DateTime`) and Kest wires the implementation by name.
 * `DateTime` (ISO-8601 instant), `Date` (ISO date), `Long`, `BigDecimal`, `UUID`, `JSON` (any object, array or value). Others: `scalar(...)` in the options.
 */
object Scalars {
    private fun <T : Any> scalar(name: String, description: String, serialize: (Any) -> Any?, parse: (Any?) -> T): GraphQLScalarType =
        GraphQLScalarType.newScalar().name(name).description(description).coercing(object : Coercing<T, Any?> {
            override fun serialize(result: Any): Any? = try { serialize(result) } catch (e: Exception) { throw CoercingSerializeException("Cannot serialize $name: ${e.message}") }
            override fun parseValue(input: Any): T = try { parse(input) } catch (e: Exception) { throw CoercingParseValueException("Invalid $name: ${e.message}") }
            override fun parseLiteral(input: Any): T = try { parse(literal(input as Value<*>)) } catch (e: Exception) { throw CoercingParseLiteralException("Invalid $name: ${e.message}") }
        }).build()

    /** An AST value as plain Kotlin values. */
    fun literal(v: Value<*>): Any? = when (v) {
        is StringValue -> v.value; is BooleanValue -> v.isValue; is IntValue -> v.value.let { if (it.bitLength() < 63) it.toLong() else it }
        is FloatValue -> v.value; is NullValue -> null; is EnumValue -> v.name
        is ArrayValue -> v.values.map { literal(it) }
        is ObjectValue -> v.objectFields.associate { it.name to literal(it.value) }
        else -> throw IllegalArgumentException("unsupported literal")
    }

    val DateTime = scalar<Instant>("DateTime", "ISO-8601 instant", { v -> when (v) { is Instant -> v.toString(); is OffsetDateTime -> v.toInstant().toString(); is java.time.LocalDateTime -> v.toString(); else -> Instant.parse(v.toString()).toString() } }) { Instant.parse(it.toString()) }
    val Date = scalar<LocalDate>("Date", "ISO-8601 date", { v -> (v as? LocalDate ?: LocalDate.parse(v.toString())).toString() }) { LocalDate.parse(it.toString()) }
    val Long = scalar<kotlin.Long>("Long", "64-bit integer", { v -> (v as Number).toLong() }) { v -> (v as? Number)?.toLong() ?: v.toString().toLong() }
    val BigDecimal = scalar<BigDecimal>("BigDecimal", "Arbitrary-precision decimal", { v -> v.toString() }) { v -> BigDecimal(v.toString()) }
    val Uuid = scalar<UUID>("UUID", "UUID", { v -> v.toString() }) { UUID.fromString(it.toString()) }
    val Json = scalar<Any>("JSON", "Any JSON value", { v -> v }) { v -> v ?: "null" }

    val all: Map<String, GraphQLScalarType> = listOf(DateTime, Date, Long, BigDecimal, Uuid, Json).associateBy { it.name }
}
