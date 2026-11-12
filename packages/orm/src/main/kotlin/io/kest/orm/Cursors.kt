package io.kest.orm

import io.kest.core.InvalidPagingException
import io.kest.core.Json
import java.util.Base64

/** The opaque text a client hands back to get the next page: the sort value and the id of the last row, as JSON in base64. Values are rebuilt by the column's type and bound as parameters. */
internal object Cursors {
    fun encode(sortValue: Any, id: Any): String = Base64.getUrlEncoder().withoutPadding().encodeToString(Json.stringify(mapOf("v" to sortValue.toString(), "i" to id.toString())).toByteArray())

    fun decode(cursor: String, sortType: ColumnType, idType: ColumnType): Pair<Any, Any> {
        try {
            val m = Json.parseObject(String(Base64.getUrlDecoder().decode(cursor)))
            return convert(m["v"] as String, sortType) to convert(m["i"] as String, idType)
        } catch (e: InvalidPagingException) { throw e } catch (e: Exception) { throw InvalidPagingException("Invalid cursor") }
    }

    private fun convert(text: String, t: ColumnType): Any = when (t) {
        ColumnType.STRING -> text; ColumnType.INT -> text.toInt(); ColumnType.LONG -> text.toLong(); ColumnType.SHORT -> text.toShort(); ColumnType.DOUBLE -> text.toDouble(); ColumnType.FLOAT -> text.toFloat()
        ColumnType.BOOLEAN -> text.toBoolean(); ColumnType.DECIMAL -> java.math.BigDecimal(text); ColumnType.UUID -> java.util.UUID.fromString(text); ColumnType.INSTANT -> java.time.Instant.parse(text)
        ColumnType.LOCAL_DATE -> java.time.LocalDate.parse(text); ColumnType.LOCAL_DATE_TIME -> java.time.LocalDateTime.parse(text)
        else -> throw InvalidPagingException("Cursor paging does not support ${t.name.lowercase()} columns")
    }
}
