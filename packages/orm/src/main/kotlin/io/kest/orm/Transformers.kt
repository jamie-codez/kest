package io.kest.orm

import com.fasterxml.jackson.core.type.TypeReference
import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.module.kotlin.KotlinModule

/**
 * TypeORM's `transformer`: converts a property to what is stored and back. Write a class with a no-argument constructor and name it in `@Column(transformer = ...)`:
 * ```
 * class Lowercase : ColumnTransformer<String, String> { override fun to(value: String) = value.lowercase(); override fun from(value: String) = value }
 * @Column(transformer = Lowercase::class) val email: String
 * ```
 * [E] is the property type, [D] the stored type (String, Int, Long, Double, Boolean, BigDecimal, UUID, Instant, LocalDate, LocalDateTime or ByteArray). Null values skip the transformer.
 */
interface ColumnTransformer<E, D> {
    /** Property to stored value, when writing. */
    fun to(value: E): D
    /** Stored value to property, when reading. */
    fun from(value: D): E
}

/** Used by generated mappers for `simple-json`, `json` and `jsonb` columns. */
object JsonColumns {
    @PublishedApi internal val mapper: ObjectMapper = ObjectMapper().registerModule(KotlinModule.Builder().build()).findAndRegisterModules()
        .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)
        .configure(com.fasterxml.jackson.databind.SerializationFeature.WRITE_DATES_AS_TIMESTAMPS, false)
    fun write(value: Any): String = mapper.writeValueAsString(value)
    inline fun <reified T> read(text: String): T = mapper.readValue(text, object : TypeReference<T>() {})
}

/** Used by generated mappers for `simple-array` columns: comma-separated text, like TypeORM. A comma inside a value is not supported (use `simple-json` for free text). */
object SimpleArrays {
    fun write(values: Collection<*>): String = values.joinToString(",") { it.toString() }
    fun read(text: String): List<String> = if (text.isEmpty()) emptyList() else text.split(',')
}

/** A point on a plane or the globe: `x` is longitude, `y` is latitude. Stored in a spatial column (`MySQL POINT`, PostGIS `geometry`) and converted with WKT. */
data class Point(val x: Double, val y: Double) {
    val wkt: String get() = "POINT(${num(x)} ${num(y)})"
    companion object {
        private fun num(d: Double) = if (d == d.toLong().toDouble()) d.toLong().toString() else d.toString()
        fun fromWkt(text: String): Point {
            val m = Regex("""^\s*POINT\s*\(\s*(-?[0-9.eE+-]+)\s+(-?[0-9.eE+-]+)\s*\)\s*$""", RegexOption.IGNORE_CASE).matchEntire(text) ?: throw OrmException("Not a WKT point: $text")
            return Point(m.groupValues[1].toDouble(), m.groupValues[2].toDouble())
        }
    }
}

/** Any spatial value as WKT text (`LINESTRING(0 0, 1 1)`, `POLYGON((...))`), for shapes other than a [Point]. */
data class Geometry(val wkt: String)

/** Used by generated mappers. */
object Spatial {
    fun write(p: Point) = p.wkt
    fun write(g: Geometry) = g.wkt
    fun point(text: String) = Point.fromWkt(text)
    fun geometry(text: String) = Geometry(text)
}
