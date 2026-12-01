package io.kest.maven

import com.google.devtools.ksp.impl.KotlinSymbolProcessing
import com.google.devtools.ksp.processing.KSPJvmConfig
import com.google.devtools.ksp.processing.KSPLogger
import com.google.devtools.ksp.symbol.KSNode
import io.kest.ksp.KestProcessorProvider
import java.io.File

/**
 * Runs the Kest processor over one set of sources and writes the generated Kotlin to [outputDir].
 *
 * The output is rebuilt from scratch on every run, so a renamed or deleted class leaves nothing stale behind.
 * Returns false when processing reported an error or threw; the messages themselves go to [logger].
 * Kept apart from the Mojo so it can be tested without a Maven project.
 */
internal fun runKestProcessor(
    moduleName: String,
    kotlinRoots: List<File>,
    javaRoots: List<File>,
    libraries: List<File>,
    projectBaseDir: File,
    buildDir: File,
    outputDir: File,
    jvmTarget: String,
    languageVersion: String,
    logger: KSPLogger,
): Boolean {
    val work = File(buildDir, "kest-ksp")
    work.deleteRecursively(); outputDir.deleteRecursively()
    work.mkdirs(); outputDir.mkdirs()

    val config = KSPJvmConfig.Builder().apply {
        this.moduleName = moduleName
        sourceRoots = kotlinRoots
        javaSourceRoots = javaRoots
        this.libraries = libraries
        this.projectBaseDir = projectBaseDir
        outputBaseDir = work
        cachesDir = File(work, "caches")
        classOutputDir = File(work, "classes")
        kotlinOutputDir = outputDir
        javaOutputDir = File(work, "java")
        resourceOutputDir = File(work, "resources")
        jdkHome = File(System.getProperty("java.home"))
        this.jvmTarget = jvmTarget
        this.languageVersion = languageVersion
        apiVersion = languageVersion
        incremental = false
    }.build()

    var failed = false
    val tracking = object : KSPLogger {
        override fun logging(message: String, symbol: KSNode?) = logger.logging(message, symbol)
        override fun info(message: String, symbol: KSNode?) = logger.info(message, symbol)
        override fun warn(message: String, symbol: KSNode?) = logger.warn(message, symbol)
        override fun error(message: String, symbol: KSNode?) { failed = true; logger.error(message, symbol) }
        override fun exception(e: Throwable) { failed = true; logger.exception(e) }
    }
    val result = KotlinSymbolProcessing(config, listOf(KestProcessorProvider()), tracking).execute()
    return !failed && result == KotlinSymbolProcessing.ExitCode.OK
}
