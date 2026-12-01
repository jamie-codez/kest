package io.kest.maven

import com.google.devtools.ksp.processing.KSPLogger
import com.google.devtools.ksp.symbol.KSNode
import org.junit.jupiter.api.io.TempDir
import java.io.File
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ProcessingTest {
    @TempDir
    lateinit var tmp: File

    /** Records what the processor reports, the way the Mojo's logger would show it. */
    private class Messages : KSPLogger {
        val errors = mutableListOf<String>()
        override fun logging(message: String, symbol: KSNode?) {}
        override fun info(message: String, symbol: KSNode?) {}
        override fun warn(message: String, symbol: KSNode?) {}
        override fun error(message: String, symbol: KSNode?) { errors += message }
        override fun exception(e: Throwable) { errors += e.toString() }
    }

    /** What the sources compile against: Kest's annotations and the Kotlin standard library. */
    private val libraries: List<File> = listOf(io.kest.core.Module::class.java, Unit::class.java)
        .map { File(it.protectionDomain.codeSource.location.toURI()) }

    private fun write(root: File, path: String, text: String): File =
        File(root, path).also { it.parentFile.mkdirs(); it.writeText(text) }

    private fun process(kotlinRoot: File? = null, javaRoot: File? = null, messages: Messages = Messages()): Pair<Boolean, File> {
        val out = File(tmp, "target/generated-sources/kest")
        val ok = runKestProcessor(
            moduleName = "demo",
            kotlinRoots = listOfNotNull(kotlinRoot),
            javaRoots = listOfNotNull(javaRoot),
            libraries = libraries,
            projectBaseDir = tmp,
            buildDir = File(tmp, "target"),
            outputDir = out,
            jvmTarget = "21",
            languageVersion = "2.3",
            logger = messages,
        )
        return ok to out
    }

    @Test
    fun `generates the wiring for a Kotlin module`() {
        val src = File(tmp, "src/main/kotlin")
        write(src, "demo/AppModule.kt", "package demo\n\nimport io.kest.core.Module\n\n@Module\nclass AppModule\n")

        val messages = Messages()
        val (ok, out) = process(kotlinRoot = src, messages = messages)

        assertTrue(ok, "processing failed: ${messages.errors}")
        assertTrue(File(out, "demo/AppModule_Kest.kt").isFile, "no descriptor was generated in $out")
    }

    @Test
    fun `generates the wiring for a Java module`() {
        val src = File(tmp, "src/main/java")
        write(src, "demo/JavaModule.java", "package demo;\n\n@io.kest.core.Module\npublic class JavaModule {}\n")

        val messages = Messages()
        val (ok, out) = process(javaRoot = src, messages = messages)

        assertTrue(ok, "processing failed: ${messages.errors}")
        assertTrue(File(out, "demo/JavaModule_Kest.kt").isFile, "no descriptor was generated in $out")
    }

    @Test
    fun `reports a module that is not top-level and fails the run`() {
        val src = File(tmp, "src/main/kotlin")
        write(src, "demo/Outer.kt", "package demo\n\nimport io.kest.core.Module\n\nclass Outer {\n    @Module class Inner\n}\n")

        val messages = Messages()
        val (ok, _) = process(kotlinRoot = src, messages = messages)

        assertFalse(ok)
        assertContains(messages.errors.joinToString("\n"), "must be a top-level class")
    }

    @Test
    fun `removes output from an earlier run`() {
        val src = File(tmp, "src/main/kotlin")
        write(src, "demo/AppModule.kt", "package demo\n\nimport io.kest.core.Module\n\n@Module\nclass AppModule\n")
        val stale = write(File(tmp, "target/generated-sources/kest"), "demo/Renamed_Kest.kt", "// left behind by a class that no longer exists\n")

        val (ok, _) = process(kotlinRoot = src)

        assertTrue(ok)
        assertFalse(stale.exists(), "stale output from an earlier run was kept")
    }
}
