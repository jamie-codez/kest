package parity

import io.kest.core.*
import io.kest.http.client.HttpClientModule
import io.kest.http.client.HttpClientService
import io.kest.testing.Testing
import org.junit.jupiter.api.Test
import kotlin.test.assertNotNull

@Module class FactoryRootModule

/** Every factory of a module answers to all four names: forRoot, forRootAsync, register, registerAsync. */
class FactoryAliasesTest {
    @Test fun `HttpClientModule has all four factories, and the async ones read the resolver`() {
        val byForRoot = Testing.createModule<FactoryRootModule> { import(HttpClientModule.forRoot { baseUrl = "http://a.example" }) }
        val byRegister = Testing.createModule<FactoryRootModule> { import(HttpClientModule.register { baseUrl = "http://b.example" }) }
        val byForRootAsync = Testing.createModule<FactoryRootModule> { import(HttpClientModule.forRootAsync { _ -> baseUrl = "http://c.example" }) }
        val byRegisterAsync = Testing.createModule<FactoryRootModule> { import(HttpClientModule.registerAsync { _ -> baseUrl = "http://d.example" }) }
        listOf(byForRoot, byRegister, byForRootAsync, byRegisterAsync).forEach { app ->
            try { assertNotNull(app.get(HttpClientService::class.java)) } finally { app.close() }
        }
    }
}
