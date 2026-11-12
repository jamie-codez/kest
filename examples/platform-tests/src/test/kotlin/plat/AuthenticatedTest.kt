package plat

import io.kest.core.*
import io.kest.graphql.Mutation
import io.kest.graphql.Resolver
import io.kest.graphql.useGraphQL
import io.kest.http.*
import io.kest.http.netty.NettyHttpAdapter
import io.kest.json.jackson.JacksonJsonModule
import io.kest.security.*
import io.kest.testing.*
import org.junit.jupiter.api.Test
import kotlin.test.*

/** A resolver is declared like a controller: @Resolver alone, no @Injectable. */
@Resolver
class SecretResolver {
    @io.kest.graphql.Query fun hello(): String = "hello"                                   // open: the class is not protected
    @Authenticated @io.kest.graphql.Query fun me(): String = "me"
    @Authenticated @Roles("admin") @Mutation fun purge(): String = "purged"
}

@Resolver @Authenticated
class PrivateResolver {
    @io.kest.graphql.Query fun secret(): String = "s3cret"
    @Public @io.kest.graphql.Query fun teaser(): String = "teaser"
}

@Controller("/vault") @Authenticated
class VaultController {
    @Get fun list(): List<String> = listOf("a")
    @Public @Get("/open") fun open(): String = "open"
}

@Controller("/mixed")
class MixedController {
    @Get("/open") fun open(): String = "open"
    @Authenticated @Get("/closed") fun closed(): String = "closed"
    @Authenticated @Roles("admin") @Get("/admin") fun admin(): String = "admin"
}

@Module(imports = [JacksonJsonModule::class], controllers = [SecretResolver::class, PrivateResolver::class, VaultController::class, MixedController::class]) class AuthApp

class AuthenticatedTest {
    private fun app(): Pair<TestingModule, TestServer> {
        val m = Testing.createModule<AuthApp> { import(JwtModule.register { secret = "0123456789abcdef0123456789abcdef"; expiresIn = java.time.Duration.ofHours(1) }) }
        val s = m.startHttp(NettyHttpAdapter(0)) { useGraphQL { schema = "type Query { hello: String me: String secret: String teaser: String } type Mutation { purge: String }" } }
        return m to s
    }
    private fun token(m: TestingModule, vararg roles: String) = "Bearer " + m.get<JwtService>().sign(mapOf("sub" to "u1", "roles" to roles.toList()))
    private fun gql(s: TestServer, q: String, auth: String? = null) = s.post("/graphql", """{"query":"$q"}""", if (auth == null) emptyMap() else mapOf("Authorization" to auth))

    @Test fun `controllers - a class or single methods can require authentication, and @Public opts out`() {
        val (m, s) = app()
        try {
            assertEquals(401, s.get("/vault").status, "the whole controller is protected"); assertEquals(200, s.get("/vault/open").status, "except @Public")
            assertEquals(200, s.get("/vault", mapOf("Authorization" to token(m))).status)
            assertEquals(200, s.get("/mixed/open").status); assertEquals(401, s.get("/mixed/closed").status, "only the marked method")
            assertEquals(200, s.get("/mixed/closed", mapOf("Authorization" to token(m))).status)
            assertEquals(403, s.get("/mixed/admin", mapOf("Authorization" to token(m, "user"))).status, "signed in but lacking the role")
            assertEquals(200, s.get("/mixed/admin", mapOf("Authorization" to token(m, "admin"))).status)
            assertEquals(401, s.get("/vault", mapOf("Authorization" to "Bearer garbage")).status, "a bad token says why")
        } finally { m.close() }
    }

    @Test fun `resolvers - declared with @Resolver alone, protected per class or per method`() {
        val (m, s) = app()
        try {
            assertContains(gql(s, "{ hello }").text, "\"hello\":\"hello\"")
            val denied = gql(s, "{ me }").text; assertContains(denied, "UNAUTHENTICATED"); assertContains(denied, "Authentication required"); assertFalse("\"me\":\"me\"" in denied)
            assertContains(gql(s, "{ me }", token(m)).text, "\"me\":\"me\"")
            assertTrue("UNAUTHENTICATED" in gql(s, "{ secret }").text, "@Authenticated on the class covers every method"); assertContains(gql(s, "{ secret }", token(m)).text, "s3cret")
            assertTrue("\"teaser\":\"teaser\"" in gql(s, "{ teaser }").text, "@Public on a method of a protected class")
            assertContains(gql(s, "mutation { purge }", token(m, "user")).text, "FORBIDDEN"); assertContains(gql(s, "mutation { purge }", token(m, "admin")).text, "purged")
            assertContains(gql(s, "mutation { purge }").text, "UNAUTHENTICATED")
        } finally { m.close() }
    }
}
