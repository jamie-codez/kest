package io.kest.apidocs

import java.io.File
import kotlin.properties.ReadWriteProperty
import kotlin.reflect.KProperty

/** Whether the site opens in light or dark, or follows the reader's operating system. The reader can change it either way. */
enum class ThemeMode { SYSTEM, LIGHT, DARK }

/**
 * The colours of one colour scheme. Each is a CSS colour (`#1d4ed8`, `oklch(0.5 0.2 275)`, `hsl(…)`, `rgb(…)`) or unset to keep the default.
 * A value is checked when it is assigned, so a typo fails at startup with the name of the setting, not on the page.
 */
class ColorScheme {
    private val values = LinkedHashMap<String, String>()

    private fun color(cssName: String): ReadWriteProperty<ColorScheme, String?> = ColorVar(cssName, values)

    var background: String? by color("--background")
    var foreground: String? by color("--foreground")
    var card: String? by color("--card")
    var primary: String? by color("--primary")
    var primaryForeground: String? by color("--primary-foreground")
    var accent: String? by color("--accent")
    var accentForeground: String? by color("--accent-foreground")
    var muted: String? by color("--muted")
    var mutedForeground: String? by color("--muted-foreground")
    var border: String? by color("--border")
    var sidebar: String? by color("--sidebar")
    var codeBackground: String? by color("--code-bg")

    /** Colours of the HTTP method badges: GET, POST and so on. */
    var methodGet: String? by color("--get")
    var methodPost: String? by color("--post")
    var methodPut: String? by color("--put")
    var methodPatch: String? by color("--patch")
    var methodDelete: String? by color("--delete")

    internal fun variables(): Map<String, String> = values
}

private class ColorVar(private val cssName: String, private val into: MutableMap<String, String>) : ReadWriteProperty<ColorScheme, String?> {
    private var current: String? = null

    override fun getValue(thisRef: ColorScheme, property: KProperty<*>): String? = current

    override fun setValue(thisRef: ColorScheme, property: KProperty<*>, value: String?) {
        val checked = value?.let { checkCss(property.name, it) }
        current = checked
        if (checked == null) into.remove(cssName) else into[cssName] = checked
    }
}

/**
 * A font file the site serves itself. The page then makes no request to a font provider, and the file is checked at startup:
 * its name, its size and the signature bytes that say it really is a WOFF2, WOFF, TrueType or OpenType font.
 */
internal class BundledFont(
    val family: String,
    val weight: String?,
    val extension: String,
    val format: String,
    val fileName: String,
    val bytes: ByteArray,
)

/**
 * How the site looks. Set it inside `useDocs { theme { ... } }`:
 *
 * ```
 * theme {
 *     mode = ThemeMode.DARK
 *     radius = "0.5rem"
 *     sansFont("Brand Sans", "classpath:fonts/brand-sans.woff2", weight = "100 900")
 *     logo = "/static/logo.svg"
 *     colors { primary = "oklch(0.6 0.2 300)" }
 *     dark { background = "#0b0d12" }
 * }
 * ```
 *
 * The values are written into the page as CSS variables before the first paint, so there is no flash of the default theme.
 */
class ThemeConfig {
    /** Where the site starts. The reader's own choice, kept in their browser, takes over after that. */
    var mode: ThemeMode = ThemeMode.SYSTEM

    /** Corner radius for cards, buttons and inputs, e.g. `"0.5rem"`, or `"0px"` for square corners. */
    var radius: String? = null
        set(value) {
            field = value?.let { checkCss("radius", it) }
        }

    /**
     * The body font as a CSS font stack, e.g. `"\"Source Sans 3\", system-ui, sans-serif"`. Use it for a font the reader's
     * browser already has, or to override the stack [sansFont] builds. The bundled Inter is used when neither is set.
     */
    var fontSans: String? = null
        set(value) {
            field = value?.let { checkCss("fontSans", it) }
        }

    /** The code font as a CSS font stack. The bundled JetBrains Mono is used when unset. See [monoFont] for shipping your own. */
    var fontMono: String? = null
        set(value) {
            field = value?.let { checkCss("fontMono", it) }
        }

    /** An image for the header, as a path on this server (`/logo.svg`) or an `https://` URL. The site name is shown when unset. */
    var logo: String? = null
        set(value) {
            field = value?.also {
                require(Regex("""(https?://|/)[^\s"'<>]+""").matches(it)) { "theme.logo: \"$it\" must be a path starting with / or an http(s) URL" }
            }
        }

    /**
     * Extra CSS, added last. Written as it is, so only put in what you wrote yourself.
     * It is the escape hatch for anything the settings above do not reach.
     */
    var css: String? = null

    private val shared = ColorScheme()
    private val lightOnly = ColorScheme()
    private val darkOnly = ColorScheme()
    private var sans: BundledFont? = null
    private var mono: BundledFont? = null

    /**
     * Ships a body font with the site. [file] is a path on the server's disk, or `classpath:` and a resource path inside the
     * application's jar. WOFF2, WOFF, TTF and OTF are read. [weight] is a CSS weight or range, e.g. `"400"` or `"100 900"` for a variable font.
     * Calling it again replaces the earlier font.
     */
    fun sansFont(family: String, file: String, weight: String? = null) {
        sans = bundledFont("sans", family, file, weight)
    }

    /** Ships a code font with the site, the same way as [sansFont]. */
    fun monoFont(family: String, file: String, weight: String? = null) {
        mono = bundledFont("mono", family, file, weight)
    }

    /** Colours for both schemes. */
    fun colors(configure: ColorScheme.() -> Unit) = shared.configure()

    /** Colours used only in light mode. They win over [colors]. */
    fun light(configure: ColorScheme.() -> Unit) = lightOnly.configure()

    /** Colours used only in dark mode. They win over [colors]. */
    fun dark(configure: ColorScheme.() -> Unit) = darkOnly.configure()

    /** The font files the site serves, one per role that has a font. */
    internal fun fontFiles(): List<BundledFont> = listOfNotNull(sans, mono)

    /**
     * The `<style>` contents for the page: the `@font-face` rules for the shipped fonts, `:root` for the shared
     * settings, `:root:not(.dark)` for light and `.dark` for dark. [assets] is where the site's files are mounted.
     */
    internal fun styleBlock(assets: String): String {
        val lightVars = LinkedHashMap<String, String>()
        lightVars.putAll(shared.variables())
        lightVars.putAll(lightOnly.variables())
        val darkVars = LinkedHashMap<String, String>()
        darkVars.putAll(shared.variables())
        darkVars.putAll(darkOnly.variables())

        val root = LinkedHashMap<String, String>()
        radius?.let { root["--radius"] = it }
        (fontSans ?: sans?.let { "\"${it.family}\", ui-sans-serif, system-ui, sans-serif" })?.let { root["--kest-font-sans"] = it }
        (fontMono ?: mono?.let { "\"${it.family}\", ui-monospace, SFMono-Regular, Menlo, monospace" })?.let { root["--kest-font-mono"] = it }

        return buildString {
            for (font in fontFiles()) {
                append("@font-face{font-family:\"").append(font.family)
                    .append("\";src:url(\"").append(assets).append("/fonts/").append(font.fileName)
                    .append("\") format(\"").append(font.format).append("\");font-weight:").append(font.weight ?: "400")
                    .append(";font-style:normal;font-display:swap}")
            }
            if (root.isNotEmpty()) append(":root{").append(declarations(root)).append('}')
            // ":root:not(.dark)" so the light overrides never leak into dark mode.
            if (lightVars.isNotEmpty()) append(":root:not(.dark){").append(declarations(lightVars)).append('}')
            if (darkVars.isNotEmpty()) append(".dark{").append(declarations(darkVars)).append('}')
            css?.let { append('\n').append(it.replace("</", "<\\/")) }
        }
    }

    private fun declarations(vars: Map<String, String>): String = vars.entries.joinToString("") { (k, v) -> "$k:$v;" }

    private fun bundledFont(role: String, family: String, file: String, weight: String?): BundledFont {
        require(SAFE_FONT_FAMILY.matches(family)) {
            "theme.${role}Font: family \"$family\" must start with a letter and use only letters, digits, spaces, _ and -"
        }
        weight?.let { require(SAFE_FONT_WEIGHT.matches(it)) { "theme.${role}Font: weight \"$it\" must be a number such as 400, or a range such as 100 900" } }
        val extension = file.substringAfterLast('.', "").lowercase()
        val format = FONT_FORMATS[extension] ?: throw IllegalArgumentException(
            "theme.${role}Font: \"$file\" must be a .woff2, .woff, .ttf or .otf file",
        )
        val bytes = readFont(role, file)
        require(bytes.size <= MAX_FONT_BYTES) { "theme.${role}Font: \"$file\" is ${bytes.size / 1024} KB; the limit is ${MAX_FONT_BYTES / 1024 / 1024} MB" }
        require(hasFontSignature(extension, bytes)) { "theme.${role}Font: \"$file\" does not contain a $format font" }
        val slug = family.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-')
        return BundledFont(family, weight, extension, format, "$role-$slug.$extension", bytes)
    }

    private fun readFont(role: String, file: String): ByteArray {
        if (file.startsWith("classpath:")) {
            val name = file.removePrefix("classpath:").trimStart('/')
            val stream = ThemeConfig::class.java.classLoader.getResourceAsStream(name)
                ?: throw IllegalArgumentException("theme.${role}Font: classpath resource \"$name\" was not found")
            return stream.use { it.readBytes() }
        }
        val f = File(file)
        require(f.isFile) { "theme.${role}Font: font file \"$file\" was not found (relative paths start at the working directory)" }
        return f.readBytes()
    }
}

private val FONT_FORMATS = mapOf("woff2" to "woff2", "woff" to "woff", "ttf" to "truetype", "otf" to "opentype")
private val SAFE_FONT_FAMILY = Regex("""[A-Za-z][A-Za-z0-9 _\-]{0,59}""")
private val SAFE_FONT_WEIGHT = Regex("""\d{1,4}( \d{1,4})?""")
private const val MAX_FONT_BYTES = 5 * 1024 * 1024

/** The first bytes of each font format: WOFF2 "wOF2", WOFF "wOFF", OpenType "OTTO", TrueType 0x00010000 or "true". */
private fun hasFontSignature(extension: String, bytes: ByteArray): Boolean {
    fun starts(vararg sig: Int) = bytes.size >= sig.size && sig.indices.all { (bytes[it].toInt() and 0xff) == sig[it] }
    return when (extension) {
        "woff2" -> starts(0x77, 0x4F, 0x46, 0x32)
        "woff" -> starts(0x77, 0x4F, 0x46, 0x46)
        "otf" -> starts(0x4F, 0x54, 0x54, 0x4F)
        "ttf" -> starts(0x00, 0x01, 0x00, 0x00) || starts(0x74, 0x72, 0x75, 0x65)
        else -> false
    }
}

private val SAFE_CSS_VALUE = Regex("""[A-Za-z0-9 #.,%()+\-/_'"]{1,200}""")

/** A CSS value without anything that could end the declaration or the style block. */
internal fun checkCss(setting: String, value: String): String {
    require(SAFE_CSS_VALUE.matches(value)) {
        "theme.$setting: \"$value\" is not a plain CSS value. Letters, digits, spaces and # . , % ( ) + - / _ ' \" are allowed"
    }
    return value
}
