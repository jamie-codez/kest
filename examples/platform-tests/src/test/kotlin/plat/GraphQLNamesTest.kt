package plat

import io.kest.core.*
import io.kest.graphql.GqlArg
import io.kest.graphql.GqlField
import io.kest.graphql.GqlType
import io.kest.graphql.GraphQLOptions
import io.kest.graphql.Mutation
import io.kest.graphql.Query
import io.kest.graphql.Resolver
import io.kest.graphql.ResolveField
import io.kest.graphql.SdlGenerator
import io.kest.graphql.useGraphQL
import io.kest.http.netty.NettyHttpAdapter
import io.kest.json.jackson.JacksonJsonModule
import io.kest.testing.*
import org.junit.jupiter.api.Test
import java.io.File
import kotlin.test.*

@GqlType(name = "Account")
data class GqlCustomer(@GqlField(name = "full_name") val name: String, @GqlField(name = "ext_id") val externalId: String)

data class GqlNewCustomer(@GqlField(name = "full_name") val name: String, @GqlField(name = "ext_id") val externalId: String)

@Resolver
class GqlNamesResolver {
    private val store = listOf(GqlCustomer("Ada", "x-1"), GqlCustomer("Lin", "x-3"))

    @Query("customerById") fun byId(@GqlArg("customer_id") id: String): GqlCustomer? = store.firstOrNull { it.externalId == id }
    @Query("customers") fun list(@GqlArg("page_size") size: Int?): List<GqlCustomer> = store.take(size ?: 10)
    @Mutation("createCustomer") fun create(@GqlArg("customer") input: GqlNewCustomer): GqlCustomer = GqlCustomer(input.name, input.externalId)
    @ResolveField(type = "Account", field = "greeting") fun greeting(c: GqlCustomer): String = "Hi ${c.name}"
}

@Resolver
class GqlPingResolver {
    @Query fun ping(): String = "pong"
}

@Module(imports = [JacksonJsonModule::class], controllers = [GqlNamesResolver::class, GqlPingResolver::class]) class GqlNamesApp

class GraphQLNamesTest {
    private fun app(configure: GraphQLOptions.() -> Unit = {}): Pair<TestingModule, TestServer> {
        val m = Testing.createModule<GqlNamesApp>()
        return m to m.startHttp(NettyHttpAdapter(0)) { useGraphQL(configure) }
    }
    private fun gql(s: TestServer, q: String) = s.post("/graphql", Json.stringify(mapOf("query" to q))).text

    @Test fun `custom names of queries, mutations, arguments, fields and inputs show in the generated schema`() {
        val (m, s) = app()
        try {
            val sdl = SdlGenerator.generate(m.container)
            assertTrue("customerById(customer_id: String!): Account" in sdl, sdl)
            assertTrue("customers(page_size: Int): [Account!]!" in sdl, sdl)
            assertTrue("createCustomer(customer: GqlNewCustomerInput!): Account!" in sdl, sdl)
            assertTrue("type Account {" in sdl && "full_name: String!" in sdl && "ext_id: String!" in sdl && "greeting: String!" in sdl, sdl)
            assertTrue("input GqlNewCustomerInput {" in sdl, sdl)
            assertFalse(Regex("^\\s+name: ", RegexOption.MULTILINE).containsMatchIn(sdl), "the Kotlin property names are not in the schema:\n$sdl")
            assertFalse(Regex("\\bbyId\\b|\\bid: String").containsMatchIn(sdl), "the Kotlin names are replaced:\n$sdl")
        } finally { m.close() }
    }

    @Test fun `renamed fields are read from their properties and renamed arguments bind to their parameters`() {
        val (m, s) = app()
        try {
            val q = gql(s, """{ customerById(customer_id: "x-1") { full_name ext_id greeting } }""")
            assertTrue("\"full_name\":\"Ada\"" in q && "\"ext_id\":\"x-1\"" in q && "\"greeting\":\"Hi Ada\"" in q, q)
            assertTrue("[{\"full_name\":\"Ada\"}]" in gql(s, """{ customers(page_size: 1) { full_name } }"""), "page_size limits the list")
            assertTrue("errors" in gql(s, """{ customerById(customer_id: "x-1") { name } }"""), "the Kotlin property name is not a field any more")
            assertTrue("errors" in gql(s, """{ customerById(id: "x-1") { full_name } }"""), "the Kotlin parameter name is not an argument any more")
            assertTrue("errors" in gql(s, """{ byId(customer_id: "x-1") { full_name } }"""), "the Kotlin function name is not a query any more")
        } finally { m.close() }
    }

    @Test fun `input fields are read by their schema names into the Kotlin class`() {
        val (m, s) = app()
        try {
            val r = gql(s, """mutation { createCustomer(customer: { full_name: "Bob", ext_id: "x-2" }) { full_name ext_id } }""")
            assertTrue("\"full_name\":\"Bob\"" in r && "\"ext_id\":\"x-2\"" in r, r)
        } finally { m.close() }
    }

    @Test fun `the schema can be generated from chosen resolvers only, and written to a file`() {
        val (m, s) = app()
        try {
            val all = SdlGenerator.generate(m.container)
            assertTrue("ping: String!" in all && "customerById" in all, all)
            val only = SdlGenerator.generate(m.container, listOf(GqlNamesResolver::class))
            assertTrue("customerById" in only && "ping" !in only, only)
        } finally { m.close() }

        val file = File("build/tmp/graphql-names/schema.graphql").also { it.delete() }
        val (m2, s2) = app { resolvers = listOf(GqlNamesResolver::class); autoSchemaFile = file.path }
        try {
            assertTrue("errors" in gql(s2, "{ ping }"), "the ping resolver is left out of the generated schema")
            assertTrue("[{\"full_name\":\"Ada\"}]" in gql(s2, "{ customers(page_size: 1) { full_name } }"))
            assertTrue(file.exists() && "customerById(customer_id: String!): Account" in file.readText(), "the schema was written to ${file.path}")
        } finally { m2.close() }
    }
}
