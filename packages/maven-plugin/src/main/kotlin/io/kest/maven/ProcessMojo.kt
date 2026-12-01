package io.kest.maven

import com.google.devtools.ksp.processing.KSPLogger
import com.google.devtools.ksp.symbol.KSNode
import org.apache.maven.plugin.AbstractMojo
import org.apache.maven.plugin.MojoFailureException
import org.apache.maven.project.MavenProject
import java.io.File

/**
 * `mvn kest:process` (bound to `generate-sources`): runs the Kest processor over the project's Kotlin and Java sources and writes the generated Kotlin
 * to `target/generated-sources/kest`, which is added as a source root. The same processor, with the same checks and messages, as the Gradle KSP setup.
 */
class ProcessMojo : AbstractMojo() {
    lateinit var project: MavenProject
    var kotlinSources: File? = null
    var javaSources: File? = null
    var outputDirectory: File? = null
    var jvmTarget: String? = null
    var languageVersion: String? = null
    var skip = false

    override fun execute() {
        if (skip) { log.info("Kest: skipped"); return }
        val base = project.basedir
        val build = File(project.build.directory)
        val out = outputDirectory ?: File(build, "generated-sources/kest")
        val kotlin = listOfNotNull(kotlinSources).filter { it.isDirectory }
        val java = listOfNotNull(javaSources).filter { it.isDirectory }
        if (kotlin.isEmpty() && java.isEmpty()) { log.info("Kest: no sources"); return }
        val libraries = project.compileClasspathElements.map(::File).filter { it.exists() && it != File(project.build.outputDirectory) }

        log.info("Kest: processing ${(kotlin + java).joinToString { it.relativeTo(base).path }}")
        val ok = runKestProcessor(
            moduleName = project.artifactId,
            kotlinRoots = kotlin,
            javaRoots = java,
            libraries = libraries,
            projectBaseDir = base,
            buildDir = build,
            outputDir = out,
            jvmTarget = jvmTarget ?: "21",
            languageVersion = languageVersion ?: "2.3",
            logger = MojoLogger(),
        )
        if (!ok) throw MojoFailureException("Kest processing failed (see the errors above)")
        project.addCompileSourceRoot(out.path)
        log.info("Kest: generated sources in ${out.relativeTo(base).path}")
    }

    /** Sends the processor's messages to Maven's log, prefixed with the source location when there is one. */
    private inner class MojoLogger : KSPLogger {
        private fun at(n: KSNode?) = n?.location?.toString()?.let { "$it: " } ?: ""
        override fun logging(message: String, symbol: KSNode?) { log.debug(at(symbol) + message) }
        override fun info(message: String, symbol: KSNode?) { log.info(at(symbol) + message) }
        override fun warn(message: String, symbol: KSNode?) { log.warn(at(symbol) + message) }
        override fun error(message: String, symbol: KSNode?) { log.error(at(symbol) + message) }
        override fun exception(e: Throwable) { log.error("Kest processor failed", e) }
    }
}
