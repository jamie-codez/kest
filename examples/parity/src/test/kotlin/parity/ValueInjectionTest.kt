package parity

import io.kest.config.ConfigException
import io.kest.config.ConfigModule
import io.kest.config.Value
import io.kest.core.Injectable
import io.kest.core.Kest
import io.kest.core.Module
import kotlin.test.*

@Injectable
class Mailer(
    @Value("mail.host") val host: String,
    @Value("mail.port", default = "587") val port: Int,
    @Value("mail.cc") val cc: List<String>?,
    @Value("mail.timeout", default = "30s") val timeout: java.time.Duration,
    @Value("mail.tls", default = "true") val tls: Boolean,
)

@Injectable class NeedsKey(@Value("never.set") val key: String)

@Module(imports = [ConfigModule::class], providers = [Mailer::class]) class MailModule
@Module(imports = [ConfigModule::class], providers = [NeedsKey::class]) class StrictModule

/** `@Value` puts a configuration value, converted to the parameter's type, into a constructor. */
class ValueInjectionTest {
    @Test fun `values are converted, defaults apply and optional ones are null`() {
        val app = Kest.create<MailModule> { import(ConfigModule.forRoot { ignoreEnvFile = true; ignoreEnvVars = true; load({ mapOf("mail" to mapOf("host" to "smtp.test", "cc" to "a@x.io, b@x.io")) }) }) }
        val m = app.get(Mailer::class)
        assertEquals("smtp.test", m.host); assertEquals(587, m.port); assertEquals(listOf("a@x.io", "b@x.io"), m.cc)
        assertEquals(java.time.Duration.ofSeconds(30), m.timeout); assertTrue(m.tls)
        app.close()
    }

    @Test fun `a missing required value stops start-up and names the key`() {
        val e = assertFailsWith<Exception> {
            Kest.create<StrictModule> { import(ConfigModule.forRoot { ignoreEnvFile = true; ignoreEnvVars = true }) }
        }
        assertTrue(generateSequence<Throwable>(e) { it.cause }.any { it is ConfigException && it.message!!.contains("never.set") }, e.toString())
    }
}
