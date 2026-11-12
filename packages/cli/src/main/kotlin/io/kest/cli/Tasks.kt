package io.kest.cli

import java.io.File

/**
 * `kest build | start | dev | test | run <task>`: short names for the Gradle tasks of the project, run through its wrapper (`./gradlew`).
 * In a workspace (a Gradle build of several apps and libraries) `--project orders` picks the subproject: `kest build --project orders` runs `:orders:build`.
 * With no `--project`, the command runs for the whole build.
 */
object Tasks {
    val names = mapOf("build" to "build", "start" to "run", "dev" to "run", "test" to "test", "check" to "check", "clean" to "clean")

    /** The command line for [cmd] ("build", "start", ...) or `run <task>`: the Gradle wrapper (or `gradle` when there is none), the task, and extra Gradle arguments after `--`. */
    fun command(root: File, cmd: String, o: Options): List<String> {
        val task = if (cmd == "run") o.positional.firstOrNull() ?: fail("usage: kest run <gradle task>   (for example: kest run migrationRun)") else names[cmd] ?: fail("unknown task command '$cmd'")
        val project = o.flag("project")?.trim(':')?.let { ":$it:" } ?: ""
        val wrapper = File(root, if (System.getProperty("os.name").lowercase().contains("win")) "gradlew.bat" else "gradlew")
        val launcher = if (wrapper.isFile) wrapper.absolutePath else "gradle"
        val extra = o.positional.drop(if (cmd == "run") 1 else 0)
        // dev: `-t` keeps Gradle watching the sources and restarts the application when they change (continuous build)
        return listOf(launcher) + (if (cmd == "dev") listOf("-t") else emptyList()) + listOf("$project$task") + extra + (if (cmd == "start" || cmd == "dev") listOf("--console=plain") else emptyList())
    }

    fun run(root: File, cmd: String, o: Options, out: java.io.PrintStream): Int {
        val line = command(root, cmd, o)
        if (o.has("dry-run")) { out.println(line.joinToString(" ")); return 0 }
        return ProcessBuilder(line).directory(root).inheritIO().start().waitFor()
    }
}
