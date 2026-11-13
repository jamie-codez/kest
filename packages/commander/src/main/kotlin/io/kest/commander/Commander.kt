package io.kest.commander

import io.kest.core.*
import java.io.PrintStream

/**
 * A command-line command, declared like a controller (no `@Injectable`; list it in the module's `controllers`): `kest-app greet Ann --shout`.
 * ```
 * @Command("greet", "Says hello")
 * class GreetCommand(private val greeter: Greeter) : CommandRunner {
 *     override fun run(args: CommandArgs): Int { println(greeter.hello(args.positional.firstOrNull() ?: "world", args.flag("shout"))); return 0 }
 * }
 * fun main(argv: Array<String>) { val app = Kest.create<AppModule>(); exitProcess(app.runCommand(argv)) }
 * ```
 */
@Injectable
@Discoverable
@Target(AnnotationTarget.CLASS) @Retention(AnnotationRetention.RUNTIME)
annotation class Command(val name: String, val description: String = "", val aliases: Array<String> = [])

interface CommandRunner {
    /** Does the work; returns the exit code (0 means success). Throwing prints the message and exits with 1. */
    fun run(args: CommandArgs): Int
}

/** `--name=value`, `--name value` (when the next word is not an option), `--flag`, `-f`, `-abc` (three flags), words without dashes, and `--` to stop reading options. */
class CommandArgs(val positional: List<String>, val options: Map<String, String>) {
    fun flag(name: String) = options[name]?.let { it != "false" } ?: false
    fun option(name: String): String? = options[name]
    fun option(name: String, default: String) = options[name] ?: default
    fun int(name: String): Int? = options[name]?.let { it.toIntOrNull() ?: throw CommandException("--$name must be a whole number, was '$it'") }
    fun required(name: String): String = options[name] ?: throw CommandException("--$name is required")

    companion object {
        fun parse(argv: List<String>): CommandArgs {
            val positional = ArrayList<String>(); val options = LinkedHashMap<String, String>()
            var i = 0; var onlyWords = false
            while (i < argv.size) {
                val a = argv[i]
                when {
                    onlyWords || !a.startsWith("-") || a == "-" -> positional += a
                    a == "--" -> onlyWords = true
                    a.startsWith("--") -> { val body = a.removePrefix("--"); val eq = body.indexOf('=')
                        if (eq >= 0) options[body.substring(0, eq)] = body.substring(eq + 1)
                        else if (i + 1 < argv.size && !argv[i + 1].startsWith("-")) options[body] = argv[++i] else options[body] = "true" }
                    else -> a.removePrefix("-").forEach { options[it.toString()] = "true" }
                }
                i++
            }
            return CommandArgs(positional, options)
        }
    }
}

class CommandException(message: String) : RuntimeException(message)

/** Finds the `@Command` classes of a container and runs one. `help` (or no arguments) lists them; `<command> --help` shows one. */
class Commander(private val container: Container, private val out: PrintStream = System.out, private val err: PrintStream = System.err, private val program: String = "app") {
    private class Entry(val name: String, val description: String, val aliases: List<String>, val runner: CommandRunner)
    private val commands: List<Entry> by lazy {
        container.classesWith(Command::class).map { (instance, ann, _) ->
            Entry(ann.name, ann.description, ann.aliases.toList(), instance as? CommandRunner ?: throw KestException("${instance.javaClass.name} has @Command but does not implement CommandRunner"))
        }.sortedBy { it.name }
    }

    fun run(argv: Array<String>): Int = run(argv.toList())
    fun run(argv: List<String>): Int {
        val name = argv.firstOrNull()
        if (name == null || name == "help" || name == "--help" || name == "-h") { help(); return if (name == null) 2 else 0 }
        val cmd = commands.firstOrNull { it.name == name || name in it.aliases } ?: run { err.println("Unknown command '$name'."); help(err); return 2 }
        val args = CommandArgs.parse(argv.drop(1))
        if (args.flag("help") || args.flag("h")) { out.println("$program ${cmd.name}  ${cmd.description}"); return 0 }
        return try { cmd.runner.run(args) } catch (e: CommandException) { err.println(e.message); 2 } catch (e: Exception) { err.println("${cmd.name} failed: ${e.message ?: e.javaClass.simpleName}"); 1 }
    }
    private fun help(to: PrintStream = out) {
        to.println("Usage: $program <command> [options]\n\nCommands:")
        commands.forEach { to.println("  ${(it.name + if (it.aliases.isEmpty()) "" else " (${it.aliases.joinToString()})").padEnd(24)}${it.description}") }
        to.println("\nRun '$program <command> --help' for a command.")
    }
}

/** Runs the command named by the first argument; use as the end of `main`: `exitProcess(app.runCommand(args))`. */
fun Container.runCommand(argv: Array<String>, program: String = "app"): Int = Commander(this, program = program).run(argv)
