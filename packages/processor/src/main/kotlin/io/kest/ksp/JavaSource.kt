package io.kest.ksp

import com.google.devtools.ksp.symbol.KSClassDeclaration
import java.io.File

/**
 * Annotations on the components of a Java record, read from the source text. The symbol API (KSP 2.0.x) lists a record's
 * canonical constructor but not the annotations written on its components, so this fills the gap. It only understands what
 * annotations use in practice: string / number / boolean / enum / class literals and `{...}` arrays.
 */
object JavaSource {
    /** component name -> annotations, for a record declared in a source file. Empty when the file cannot be read. */
    fun recordAnnotations(decl: KSClassDeclaration): Map<String, List<Ann>> {
        val path = decl.containingFile?.filePath ?: return emptyMap()
        val text = runCatching { File(path).readText() }.getOrNull() ?: return emptyMap()
        val header = recordHeader(text, decl.simpleName.asString()) ?: return emptyMap()
        val imports = Imports.of(text)
        val out = LinkedHashMap<String, List<Ann>>()
        for (component in splitTop(header, ',')) {
            val c = component.trim()
            if (c.isEmpty()) continue
            val anns = ArrayList<Ann>()
            val rest = parseAnnotations(c, imports, anns)
            val name = Regex("([A-Za-z_$][A-Za-z0-9_$]*)\\s*$").find(rest.trim())?.groupValues?.get(1) ?: continue
            out[name] = anns
        }
        return out
    }

    /**
     * Whether the Java field [field] of [decl] is declared as `kotlin.Lazy<...>`, read from the source text. KSP's resolved type for a Java field is what normally
     * answers this, but resolution of a Kotlin type named in Java source has been seen to come back wrong on a busy build machine, and a wrong answer here
     * generates code that does not compile: the written type is the one thing that cannot change from run to run.
     */
    fun declaresLazy(decl: KSClassDeclaration, field: String): Boolean {
        val path = decl.containingFile?.filePath ?: return false
        val text = runCatching { File(path).readText() }.getOrNull() ?: return false
        val importsLazy = Regex("(?m)^\\s*import\\s+kotlin\\.Lazy\\s*;").containsMatchIn(text)
        val type = if (importsLazy) "(?:kotlin\\.)?Lazy" else "kotlin\\.Lazy"
        return Regex("\\b$type\\s*<[^;={}]*>\\s+${Regex.escape(field)}\\s*[;=,]").containsMatchIn(text)
    }

    /** Whether a record's header uses any annotation from [packagePrefix]. */
    fun usesPackage(decl: KSClassDeclaration, packagePrefix: String) =
        recordAnnotations(decl).values.any { list -> list.any { it.fqn?.startsWith(packagePrefix) == true } }

    private fun recordHeader(text: String, name: String): String? {
        val m = Regex("\\brecord\\s+$name\\s*(<[^>]*>)?\\s*\\(").find(text) ?: return null
        var depth = 1; var i = m.range.last + 1; val start = i
        while (i < text.length && depth > 0) {
            when (text[i]) { '(' -> depth++; ')' -> depth--; '"' -> i = skipString(text, i) }
            i++
        }
        return if (depth == 0) text.substring(start, i - 1) else null
    }

    private fun skipString(s: String, from: Int): Int { var i = from + 1; while (i < s.length && s[i] != '"') { if (s[i] == '\\') i++; i++ }; return i }

    /** Splits on [sep] outside (), {}, <> and string literals. */
    private fun splitTop(s: String, sep: Char): List<String> {
        val out = ArrayList<String>(); var depth = 0; var last = 0; var i = 0
        while (i < s.length) {
            when (val ch = s[i]) {
                '(', '{', '<' -> depth++
                ')', '}', '>' -> depth--
                '"' -> i = skipString(s, i)
                else -> if (ch == sep && depth == 0) { out += s.substring(last, i); last = i + 1 }
            }
            i++
        }
        out += s.substring(last)
        return out
    }

    /** Consumes leading `@Name(args)` annotations, returns the remaining text (modifiers, type, name). */
    private fun parseAnnotations(s: String, imports: Imports, out: MutableList<Ann>): String {
        var i = 0
        while (true) {
            while (i < s.length && s[i].isWhitespace()) i++
            if (i >= s.length || s[i] != '@') return s.substring(i)
            i++
            val nameStart = i
            while (i < s.length && (s[i].isLetterOrDigit() || s[i] == '_' || s[i] == '.' || s[i] == '$')) i++
            val written = s.substring(nameStart, i)
            var argText = ""
            var j = i
            while (j < s.length && s[j].isWhitespace()) j++
            if (j < s.length && s[j] == '(') {
                var depth = 1; var k = j + 1
                while (k < s.length && depth > 0) { when (s[k]) { '(' -> depth++; ')' -> depth--; '"' -> k = skipString(s, k) }; k++ }
                argText = s.substring(j + 1, k - 1); i = k
            }
            out += SrcAnn(imports.resolve(written), written.substringAfterLast('.'), parseArgs(argText))
        }
    }

    private fun parseArgs(text: String): List<Pair<String, Any?>> {
        if (text.isBlank()) return emptyList()
        val parts = splitTop(text, ',')
        // `@A("x")` is shorthand for `@A(value = "x")`; `@A({"a","b"})` likewise
        val named = parts.all { Regex("^\\s*[A-Za-z_]\\w*\\s*=(?!=)").containsMatchIn(it) }
        return if (named) parts.map { p -> val eq = p.indexOf('='); p.substring(0, eq).trim() to literal(p.substring(eq + 1).trim()) }
        else listOf("value" to literal(text.trim()))
    }

    private fun literal(t: String): Any? = when {
        t.startsWith("\"") -> unquote(t)
        t.startsWith("{") -> splitTop(t.substring(1, t.lastIndexOf('}')), ',').map { it.trim() }.filter { it.isNotEmpty() }.map(::literal)
        t == "true" -> true
        t == "false" -> false
        t.endsWith(".class") -> SrcRef(t.removeSuffix(".class"), true)
        Regex("^-?\\d+[lL]?$").matches(t) -> t.trimEnd('l', 'L').toLong().let { if (t.endsWith("l") || t.endsWith("L")) it else it.toInt() }
        Regex("^-?\\d*\\.\\d+[fFdD]?$").matches(t) -> t.trimEnd('f', 'F', 'd', 'D').toDouble()
        else -> SrcRef(t, false)
    }

    private fun unquote(t: String): String {
        val body = t.substring(1, t.lastIndexOf('"'))
        return buildString {
            var i = 0
            while (i < body.length) {
                val c = body[i]
                if (c == '\\' && i + 1 < body.length) {
                    when (val n = body[i + 1]) { 'n' -> append('\n'); 't' -> append('\t'); 'r' -> append('\r'); '"' -> append('"'); '\\' -> append('\\')
                        'u' -> { append(body.substring(i + 2, i + 6).toInt(16).toChar()); i += 4 }; else -> append(n) }
                    i += 2
                } else { append(c); i++ }
            }
        }
    }

    /** Maps the simple names used in a Java file to fully-qualified ones. */
    private class Imports(private val explicit: Map<String, String>, private val wildcards: List<String>) {
        fun resolve(written: String): String? {
            if ('.' in written && written.first().isLowerCase()) return written          // already qualified
            val simple = written.substringBefore('.')
            explicit[simple]?.let { return it }
            // Wildcard imports: only Kest's own annotation names are known without the symbol resolver.
            for (pkg in wildcards) KNOWN[pkg]?.let { names -> if (simple in names) return "$pkg.$simple" }
            return null
        }
        companion object {
            private val KNOWN = mapOf(
                "io.kest.orm" to setOf("Id", "Generated", "Column", "Unique", "Version"),
                "io.kest.validation" to setOf("NotBlank", "NotEmpty", "Email", "Url", "Uuid", "Size", "Min", "Max", "Positive", "PositiveOrZero", "Negative", "NegativeOrZero", "Pattern", "OneOf", "Valid"),
                "io.kest.apidocs" to setOf("ApiProperty"),
            )
            fun of(text: String): Imports {
                val explicit = HashMap<String, String>(); val wild = ArrayList<String>()
                Regex("(?m)^\\s*import\\s+(static\\s+)?([\\w.]+?)(\\.\\*)?\\s*;").findAll(text).forEach { m ->
                    if (m.groupValues[3].isNotEmpty()) wild += m.groupValues[2] else explicit[m.groupValues[2].substringAfterLast('.')] = m.groupValues[2]
                }
                return Imports(explicit, wild)
            }
        }
    }
}
