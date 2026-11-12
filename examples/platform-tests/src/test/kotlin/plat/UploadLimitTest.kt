package plat

import io.kest.core.*
import io.kest.http.*
import io.kest.http.netty.NettyHttpAdapter
import io.kest.json.jackson.JacksonJsonModule
import io.kest.testing.*
import org.junit.jupiter.api.Test
import kotlin.test.*

@Controller("/up") class UploadController {
    @Post("/default") fun default(@FormFile("f") f: UploadedFile) = "ok ${f.size}"
    @Post("/tiny") fun tiny(@FormFile("f", maxSize = 10) f: UploadedFile) = "ok ${f.size}"
    @Post("/free") fun free(@FormFile("f", maxSize = -1) f: UploadedFile) = "ok ${f.size}"
    @Post("/many") fun many(@FormFiles("f", maxSize = 10) f: List<UploadedFile>) = "ok ${f.size}"
}
@Module(imports = [JacksonJsonModule::class], controllers = [UploadController::class]) class UploadApp

@ControllerAdvice class UploadErrors { @ExceptionHandler @ResponseStatus(413) fun big(e: FileSizeExceededException) = mapOf("error" to "file_too_large", "field" to e.field, "max" to e.maxSize) }
@Module(imports = [JacksonJsonModule::class], providers = [UploadErrors::class], controllers = [UploadController::class]) class UploadAdviceApp

class UploadLimitTest {
    private fun multipart(s: TestServer, path: String, vararg sizes: Int): TestResponse {
        val b = "XBOUNDARYX"; val body = StringBuilder()
        for (n in sizes) body.append("--$b\r\nContent-Disposition: form-data; name=\"f\"; filename=\"a.bin\"\r\nContent-Type: application/octet-stream\r\n\r\n").append("a".repeat(n)).append("\r\n")
        body.append("--$b--\r\n")
        return s.post(path, body.toString(), mapOf("content-type" to "multipart/form-data; boundary=$b"))
    }

    @Test fun `the size limit defaults to 2 MB, can be set or removed, and is a 400 unless a filter or advice handles it`() {
        val m = Testing.createModule<UploadApp>(); val s = m.startHttp(NettyHttpAdapter(0))
        try {
            assertEquals(201, multipart(s, "/up/default", 2 * 1024 * 1024).status, "exactly the limit is fine")
            val big = multipart(s, "/up/default", 2 * 1024 * 1024 + 1); assertEquals(400, big.status); assertContains(big.text, "exceeds the maximum size of 2 MB")
            assertEquals(201, multipart(s, "/up/tiny", 10).status); assertEquals(400, multipart(s, "/up/tiny", 11).status, "a limit set on the annotation")
            assertEquals(201, multipart(s, "/up/free", 3 * 1024 * 1024).status, "-1 removes the limit")
            assertEquals(201, multipart(s, "/up/many", 10, 10).status); assertEquals(400, multipart(s, "/up/many", 10, 11).status, "FormFiles checks every file")
        } finally { m.close() }
    }

    @Test fun `a controller advice can shape the answer`() {
        val m = Testing.createModule<UploadAdviceApp>(); val s = m.startHttp(NettyHttpAdapter(0))
        try { val r = multipart(s, "/up/tiny", 50); assertEquals(413, r.status, r.text); assertContains(r.text, "file_too_large"); assertContains(r.text, "\"max\":10") } finally { m.close() }
    }
}
