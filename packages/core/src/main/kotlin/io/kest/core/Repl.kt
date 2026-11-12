package io.kest.core

import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.io.PrintStream
import kotlin.reflect.KClass

/**
 * An interactive console on the running application, to try a service without writing a request or a test:
 *
 * ```
 * > providers                         every provider
 * > get UserService                   the instance (toString)
 * > call UserService.find ["42"]      call a method; arguments are a JSON array
 * > call UserService.count
 * > exit
 * ```
 *
 * Start it from a `main`: `Repl(app).run()` (after `Kest.run<AppModule>()`), or give it streams in a test. Methods are found by name (and argument count); `suspend` functions are not called.
 */
class Repl(private val container: Container, private val input: InputStream = System.`in`, private val output: PrintStream = System.out) {
    fun run() {
        val reader = BufferedReader(InputStreamReader(input)); output.println("Kest REPL. Type help.")
        while (true) {
            output.print("> "); output.flush()
            val line = reader.readLine()?.trim() ?: return
            if (line == "exit" || line == "quit") return
            if (line.isNotEmpty()) output.println(execute(line))
        }
    }

    /** Runs one command and returns what it prints. Errors come back as text, they do not stop the console. */
    fun execute(line: String): String = try {
        val cmd = line.substringBefore(' ').lowercase(); val rest = line.substringAfter(' ', "").trim()
        when (cmd) {
            "help" -> "providers | get <Type> | call <Type>.<method> [json-array-of-arguments] | exit"
            "providers" -> container.providers().map { it.first.type.simpleName ?: it.first.type.toString() }.distinct().sorted().joinToString("\n")
            "get" -> show(find(rest))
            "call" -> {
                val target = rest.substringBefore(' '); val args = rest.substringAfter(' ', "").trim()
                val type = find(target.substringBeforeLast('.')); val name = target.substringAfterLast('.', "")
                val values: List<*> = if (args.isEmpty()) emptyList<Any?>() else (Json.parse(args) as? List<*> ?: throw KestException("Arguments are a JSON array: [\"42\", 3]"))
                val method = type.javaClass.methods.filter { it.name == name && it.parameterCount == values.size && it.parameterTypes.lastOrNull()?.name != "kotlin.coroutines.Continuation" }.firstOrNull()
                    ?: throw KestException("No method $name with ${values.size} argument(s) on ${type.javaClass.simpleName}")
                try { show(method.invoke(type, *values.mapIndexed { i, v -> coerce(v, method.parameterTypes[i]) }.toTypedArray())) }
                catch (e: java.lang.reflect.InvocationTargetException) { "threw ${e.targetException}" }
            }
            else -> "Unknown command '$cmd'. Type help."
        }
    } catch (e: KestException) { e.message ?: "error" } catch (e: Exception) { "error: $e" }

    private fun find(name: String): Any {
        val match = container.providers().map { (_, instance) -> instance }.firstOrNull { instance: Any -> instance.javaClass.simpleName == name || instance.javaClass.name == name }
            ?: throw KestException("No provider '$name'. Type providers to list them.")
        return match
    }
    private fun show(v: Any?): String = when (v) { null -> "null"; is Unit -> "ok"; is String -> "\"$v\""; else -> v.toString() }
    private fun coerce(v: Any?, t: Class<*>): Any? = when {
        v == null -> null
        t == Int::class.java || t == Integer::class.java -> (v as Number).toInt()
        t == Long::class.java || t == java.lang.Long::class.java -> (v as Number).toLong()
        t == Double::class.java || t == java.lang.Double::class.java -> (v as Number).toDouble()
        t == Float::class.java || t == java.lang.Float::class.java -> (v as Number).toFloat()
        t == Short::class.java -> (v as Number).toShort()
        t.isEnum -> t.enumConstants.first { (it as Enum<*>).name.equals(v.toString(), true) }
        else -> v
    }
}
