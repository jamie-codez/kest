package io.kest.maven

import com.google.devtools.ksp.impl.KotlinSymbolProcessing
import com.google.devtools.ksp.processing.KSPJvmConfig
import com.google.devtools.ksp.processing.KSPLogger
import com.google.devtools.ksp.symbol.KSNode
import io.kest.ksp.KestProcessorProvider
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
        // generated code is rebuilt from scratch each time, so a renamed or deleted class leaves nothing stale behind
        File(build, "kest-ksp").deleteRecursively(); out.deleteRecursively()
        val work = File(build, "kest-ksp").also { it.mkdirs() }
        out.mkdirs()

        val config = KSPJvmConfig.Builder().apply {
            moduleName = project.artifactId
            sourceRoots = kotlin
            javaSourceRoots = java
            libraries = project.compileClasspathElements.map(::File).filter { it.exists() && it != File(project.build.outputDirectory) }
            projectBaseDir = base
            outputBaseDir = work
            cachesDir = File(work, "caches")
            classOutputDir = File(work, "classes")
            kotlinOutputDir = out
            javaOutputDir = File(work, "java")
            resourceOutputDir = File(work, "resources")
            jdkHome = File(System.getProperty("java.home"))
            jvmTarget = this@ProcessMojo.jvmTarget ?: "21"
            languageVersion = this@ProcessMojo.languageVersion ?: "2.3"
            apiVersion = this@ProcessMojo.languageVersion ?: "2.3"
            incremental = false
        }.build()

        var failed = false
        val logger = object : KSPLogger {
            private fun at(n: KSNode?) = n?.location?.toString()?.let { "$it: " } ?: ""
            override fun logging(message: String, symbol: KSNode?) { log.debug(at(symbol) + message) }
            override fun info(message: String, symbol: KSNode?) { log.info(at(symbol) + message) }
            override fun warn(message: String, symbol: KSNode?) { log.warn(at(symbol) + message) }
            override fun error(message: String, symbol: KSNode?) { failed = true; log.error(at(symbol) + message) }
            override fun exception(e: Throwable) { failed = true; log.error("Kest processor failed", e) }
        }

        log.info("Kest: processing ${(kotlin + java).joinToString { it.relativeTo(base).path }}")
        val result = KotlinSymbolProcessing(config, listOf(KestProcessorProvider()), logger).execute()
        if (failed || result != KotlinSymbolProcessing.ExitCode.OK) throw MojoFailureException("Kest processing failed (see the errors above)")
        project.addCompileSourceRoot(out.path)
        log.info("Kest: generated sources in ${out.relativeTo(base).path}")
    }
}
