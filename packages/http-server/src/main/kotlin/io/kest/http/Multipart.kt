package io.kest.http

/** A file from a `multipart/form-data` request. */
class UploadedFile(val field: String, val filename: String, val contentType: String, val bytes: ByteArray) {
    val size: Int get() = bytes.size
}

/** An uploaded file is bigger than the `maxSize` of its `@FormFile`. Catch it in an `ExceptionFilter` or an `@ExceptionHandler` to shape the answer; otherwise it is a 400. */
class FileSizeExceededException(val field: String, val filename: String, val size: Long, val maxSize: Long) :
    BadRequestException("File '$filename' exceeds the maximum size of ${describeBytes(maxSize)} (it is ${describeBytes(size)})")

internal fun describeBytes(n: Long): String = when { n >= 1024 * 1024 && n % (1024 * 1024) == 0L -> "${n / (1024 * 1024)} MB"; n >= 1024 * 1024 -> "%.1f MB".format(n / 1048576.0); n >= 1024 -> "${n / 1024} KB"; else -> "$n bytes" }

class MultipartData(val fields: Map<String, List<String>>, val files: Map<String, List<UploadedFile>>)

/** Parses multipart bodies in memory. The size limit is the engine's body limit (Netty: `maxBodyBytes`). */
internal object MultipartParser {
    fun boundary(contentType: String?): String? {
        if (contentType == null || !contentType.lowercase().startsWith("multipart/form-data")) return null
        return contentType.split(';').drop(1).map { it.trim() }.firstOrNull { it.startsWith("boundary=") }
            ?.removePrefix("boundary=")?.trim('"')
    }

    fun parse(body: ByteArray, boundary: String): MultipartData {
        val fields = LinkedHashMap<String, MutableList<String>>()
        val files = LinkedHashMap<String, MutableList<UploadedFile>>()
        val delim = ("--$boundary").toByteArray(Charsets.ISO_8859_1)
        var pos = indexOf(body, delim, 0)
        while (pos >= 0) {
            var start = pos + delim.size
            if (start + 1 < body.size && body[start] == '-'.code.toByte() && body[start + 1] == '-'.code.toByte()) break   // closing delimiter
            if (start + 1 < body.size && body[start] == '\r'.code.toByte()) start += 2 else if (start < body.size && body[start] == '\n'.code.toByte()) start += 1
            val next = indexOf(body, delim, start)
            if (next < 0) throw BadRequestException("Malformed multipart body")
            var end = next
            if (end >= 2 && body[end - 2] == '\r'.code.toByte() && body[end - 1] == '\n'.code.toByte()) end -= 2 else if (end >= 1 && body[end - 1] == '\n'.code.toByte()) end -= 1
            part(body, start, end, fields, files)
            pos = next
        }
        return MultipartData(fields, files)
    }

    private fun part(body: ByteArray, start: Int, end: Int, fields: MutableMap<String, MutableList<String>>, files: MutableMap<String, MutableList<UploadedFile>>) {
        var headerEnd = indexOf(body, "\r\n\r\n".toByteArray(), start).takeIf { it in 0..end } ?: throw BadRequestException("Malformed multipart part")
        val headers = String(body, start, headerEnd - start, Charsets.UTF_8).split("\r\n")
        val data = body.copyOfRange(headerEnd + 4, end)
        val disposition = headers.firstOrNull { it.lowercase().startsWith("content-disposition") } ?: throw BadRequestException("Multipart part without content-disposition")
        val name = attr(disposition, "name") ?: throw BadRequestException("Multipart part without a name")
        val filename = attr(disposition, "filename")
        if (filename != null) {
            val type = headers.firstOrNull { it.lowercase().startsWith("content-type:") }?.substringAfter(':')?.trim() ?: "application/octet-stream"
            files.getOrPut(name) { ArrayList() } += UploadedFile(name, filename, type, data)
        } else fields.getOrPut(name) { ArrayList() } += String(data, Charsets.UTF_8)
    }

    private fun attr(header: String, key: String): String? =
        Regex("""(?:^|[;\s])$key="([^"]*)"""").find(header)?.groupValues?.get(1)

    private fun indexOf(hay: ByteArray, needle: ByteArray, from: Int): Int {
        outer@ for (i in from..hay.size - needle.size) {
            for (j in needle.indices) if (hay[i + j] != needle[j]) continue@outer
            return i
        }
        return -1
    }
}

/** Form bodies (`application/x-www-form-urlencoded`) as a map. */
internal fun parseUrlEncoded(body: ByteArray): Map<String, List<String>> {
    val out = LinkedHashMap<String, MutableList<String>>()
    String(body, Charsets.UTF_8).split('&').filter { it.isNotEmpty() }.forEach { pair ->
        val k = java.net.URLDecoder.decode(pair.substringBefore('='), Charsets.UTF_8)
        val v = java.net.URLDecoder.decode(pair.substringAfter('=', ""), Charsets.UTF_8)
        out.getOrPut(k) { ArrayList() } += v
    }
    return out
}

/** Rejects uploads that are too big or of the wrong type, like Nest's `ParseFilePipe` with `MaxFileSizeValidator` / `FileTypeValidator`. */
class FileValidationPipe(private val maxBytes: Int = Int.MAX_VALUE, private val allowedTypes: Set<String> = emptySet()) : Pipe {
    override fun transform(value: Any?, meta: ArgumentMetadata): Any? {
        if (meta.kind != ParamKind.FILE) return value
        val files = when (value) { is UploadedFile -> listOf(value); is List<*> -> value.filterIsInstance<UploadedFile>(); else -> emptyList() }
        for (f in files) {
            if (f.size > maxBytes) throw PayloadTooLargeException("${f.filename} is larger than $maxBytes bytes")
            if (allowedTypes.isNotEmpty() && f.contentType.substringBefore(';').lowercase() !in allowedTypes)
                throw UnsupportedMediaTypeException("${f.filename} has type ${f.contentType}; allowed: ${allowedTypes.joinToString()}")
        }
        return value
    }
}
