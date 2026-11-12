package io.kest.core

/**
 * A small JSON reader/writer for framework internals (JWT claims, message envelopes, health reports) so those packages do not
 * depend on a JSON library. Application bodies still go through the `Codec` you chose (Jackson, kotlinx).
 * Parsed values: Map, List, String, Long or Double, Boolean, null.
 */
object Json {
    @JvmStatic fun parse(text: String): Any? = Reader(text).run { val v = value(); ws(); if (i != s.length) fail("unexpected trailing text"); v }

    @Suppress("UNCHECKED_CAST")
    @JvmStatic fun parseObject(text: String): Map<String, Any?> = parse(text) as? Map<String, Any?> ?: throw IllegalArgumentException("expected a JSON object")

    @JvmStatic fun stringify(v: Any?): String = StringBuilder().also { write(it, v) }.toString()

    private fun write(sb: StringBuilder, v: Any?) {
        when (v) {
            null -> sb.append("null")
            is String -> quote(sb, v)
            is Boolean, is Int, is Long, is Short, is Byte -> sb.append(v.toString())
            is Double -> sb.append(if (v.isNaN() || v.isInfinite()) "null" else v.toString().removeSuffix(".0"))
            is Float -> sb.append(v.toString().removeSuffix(".0"))
            is Number -> sb.append(v.toString())
            is Map<*, *> -> { sb.append('{'); var f = true; for ((k, x) in v) { if (!f) sb.append(','); f = false; quote(sb, k.toString()); sb.append(':'); write(sb, x) }; sb.append('}') }
            is Iterable<*> -> { sb.append('['); var f = true; for (x in v) { if (!f) sb.append(','); f = false; write(sb, x) }; sb.append(']') }
            is Array<*> -> write(sb, v.toList())
            is ByteArray -> quote(sb, java.util.Base64.getEncoder().encodeToString(v))
            else -> quote(sb, v.toString())
        }
    }

    private fun quote(sb: StringBuilder, s: String) {
        sb.append('"')
        for (c in s) when {
            c == '"' -> sb.append("\\\""); c == '\\' -> sb.append("\\\\"); c == '\n' -> sb.append("\\n")
            c == '\r' -> sb.append("\\r"); c == '\t' -> sb.append("\\t"); c < ' ' -> sb.append("\\u%04x".format(c.code))
            else -> sb.append(c)
        }
        sb.append('"')
    }

    private class Reader(val s: String) {
        var i = 0
        fun fail(m: String): Nothing = throw IllegalArgumentException("invalid JSON at $i: $m")
        fun ws() { while (i < s.length && s[i].isWhitespace()) i++ }
        fun value(): Any? {
            ws()
            if (i >= s.length) fail("unexpected end")
            return when (val c = s[i]) {
                '{' -> obj(); '[' -> arr(); '"' -> str()
                't' -> lit("true", true); 'f' -> lit("false", false); 'n' -> lit("null", null)
                else -> if (c == '-' || c.isDigit()) num() else fail("unexpected '$c'")
            }
        }
        fun lit(w: String, v: Any?): Any? { if (!s.startsWith(w, i)) fail("expected $w"); i += w.length; return v }
        fun num(): Any {
            val st = i; if (s[i] == '-') i++
            while (i < s.length && (s[i].isDigit() || s[i] in ".eE+-")) i++
            val t = s.substring(st, i)
            return if (t.any { it in ".eE" }) t.toDouble() else t.toLongOrNull() ?: t.toDouble()
        }
        fun str(): String {
            i++; val sb = StringBuilder()
            while (i < s.length && s[i] != '"') {
                val c = s[i++]
                if (c == '\\') {
                    when (val n = s[i++]) { 'n' -> sb.append('\n'); 't' -> sb.append('\t'); 'r' -> sb.append('\r'); 'b' -> sb.append('\b'); 'f' -> sb.append('\u000c')
                        'u' -> { sb.append(s.substring(i, i + 4).toInt(16).toChar()); i += 4 }; else -> sb.append(n) }
                } else sb.append(c)
            }
            if (i >= s.length) fail("unterminated string"); i++
            return sb.toString()
        }
        fun arr(): List<Any?> { i++; val out = ArrayList<Any?>(); ws(); if (s[i] == ']') { i++; return out }
            while (true) { out += value(); ws(); if (s[i] == ',') { i++; continue }; if (s[i] == ']') { i++; return out }; fail("expected , or ]") } }
        fun obj(): Map<String, Any?> { i++; val out = LinkedHashMap<String, Any?>(); ws(); if (s[i] == '}') { i++; return out }
            while (true) { ws(); if (s[i] != '"') fail("expected key"); val k = str(); ws(); if (s[i] != ':') fail("expected :"); i++; out[k] = value(); ws()
                if (s[i] == ',') { i++; continue }; if (s[i] == '}') { i++; return out }; fail("expected , or }") } }
    }
}
