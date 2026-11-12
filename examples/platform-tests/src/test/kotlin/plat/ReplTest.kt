package plat

import io.kest.core.*
import io.kest.testing.*
import org.junit.jupiter.api.Test
import kotlin.test.*

@Injectable class CounterService { fun add(a: Int, b: Int): Int = a + b; fun greet(name: String): String = "hi $name"; fun boom(): String = error("nope") }
@Module(providers = [CounterService::class]) class ReplApp

class ReplTest {
    @Test fun `the console lists providers, gets them and calls methods`() {
        val m = Testing.createModule<ReplApp>()
        try {
            val repl = Repl(m.container)
            assertTrue("CounterService" in repl.execute("providers"))
            assertTrue(repl.execute("get CounterService").isNotEmpty())
            assertEquals("5", repl.execute("call CounterService.add [2, 3]"))
            assertEquals("\"hi Ann\"", repl.execute("call CounterService.greet [\"Ann\"]"))
            assertTrue(repl.execute("call CounterService.boom").startsWith("threw"))
            assertTrue("No provider" in repl.execute("get Nope")); assertTrue("No method" in repl.execute("call CounterService.add [1]"))
            val out = java.io.ByteArrayOutputStream()
            Repl(m.container, "call CounterService.add [1, 1]\nexit\n".byteInputStream(), java.io.PrintStream(out)).run()
            assertTrue("> 2\n" in out.toString(), out.toString())
        } finally { m.close() }
    }
}
