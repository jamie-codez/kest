package io.kest.cli

import java.io.File
import kotlin.system.exitProcess

private val HELP = """
kest: the Kest command line tool

  kest new <name> [--package com.acme] [--template api|worker|microservice] [--orm postgres|mysql|mongo] [--build gradle|maven] [--repo jitpack|github|local] [--kest-version 2.1.0] [--local <kest checkout>]
      Creates a project: Gradle build, an AppModule, a first controller, config and tests' place.
  kest generate <schematic> <name> [--path <dir>] [--no-update-module]    (alias: g)
      Writes a file from a template, and adds it to the nearest @Module like `nest g` does.
  kest build | start | dev | test | check | clean | run <task>  [--project <subproject>] [--dry-run]
      Short names for the project's Gradle tasks (`dev` restarts the app when sources change). --project picks one subproject of a workspace.
  kest list
      Lists the schematics.
  kest version

Run inside a Gradle project as  ./gradlew kest --args="g controller users"  (the generated build file has the task).
""".trimIndent()

fun main(args: Array<String>) {
    val out = System.out
    try {
        when (val cmd = args.firstOrNull()) {
            null, "help", "-h", "--help" -> out.println(HELP)
            "version", "-v", "--version" -> out.println("kest " + (Main::class.java.`package`.implementationVersion ?: "dev"))
            "list" -> Schematics.all.forEach { out.println("  %-12s %-4s %s".format(it.name, it.alias, it.description)) }
            "new", "n" -> {
                val o = Options.parse(args.drop(1)); val name = o.positional.firstOrNull() ?: fail("usage: kest new <name>")
                val dir = File(o.flag("dir") ?: name)
                Project.create(dir, name, o).forEach { out.println("CREATE ${dir.name}/$it") }
                out.println(if (File(dir, "pom.xml").exists()) "\nNext:\n  cd ${dir.path}\n  mvn compile exec:java" else "\nNext:\n  cd ${dir.path}\n  gradle wrapper   # once, if there is no ./gradlew yet\n  ./gradlew run\n  ./gradlew kest --args=\"g resource orders\"")
            }
            "generate", "g" -> {
                val o = Options.parse(args.drop(1))
                val schematic = o.positional.getOrNull(0) ?: fail("usage: kest generate <schematic> <name>   (kest list shows the schematics)")
                val name = o.positional.getOrNull(1) ?: fail("usage: kest generate $schematic <name>")
                val root = Generator.projectRoot(File(o.flag("root") ?: "."))
                Generator(root).generate(schematic, name, o.flag("path"), update = !o.has("no-update-module")).forEach { out.println(it) }
            }
            "build", "start", "dev", "test", "check", "clean", "run" -> {
                val o = Options.parse(args.drop(1)); val code = Tasks.run(Generator.projectRoot(File(o.flag("root") ?: ".")), cmd, o, out)
                if (code != 0) exitProcess(code)
            }
            else -> fail("unknown command '$cmd'\n\n$HELP")
        }
    } catch (e: CliException) { System.err.println("kest: ${e.message}"); exitProcess(1) }
}

class CliException(message: String) : RuntimeException(message)
fun fail(message: String): Nothing = throw CliException(message)
object Main

/** `--flag value`, `--switch`, and positional words. */
class Options(val positional: List<String>, private val flags: Map<String, String?>) {
    fun flag(name: String): String? = flags[name]
    fun has(name: String) = name in flags
    companion object {
        fun parse(args: List<String>): Options {
            val pos = ArrayList<String>(); val flags = LinkedHashMap<String, String?>()
            var i = 0
            while (i < args.size) {
                val a = args[i]
                if (a.startsWith("--")) {
                    val key = a.removePrefix("--").substringBefore('=')
                    if ('=' in a) flags[key] = a.substringAfter('=')
                    else if (i + 1 < args.size && !args[i + 1].startsWith("--") && key !in SWITCHES) { flags[key] = args[i + 1]; i++ } else flags[key] = null
                } else pos += a
                i++
            }
            return Options(pos, flags)
        }
        private val SWITCHES = setOf("no-update-module", "dry-run", "flat")
    }
}
