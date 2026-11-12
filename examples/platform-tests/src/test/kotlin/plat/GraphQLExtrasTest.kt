package plat

import io.kest.core.*
import io.kest.graphql.Mutation
import io.kest.graphql.Query
import io.kest.graphql.Resolver
import io.kest.graphql.ResolveField
import io.kest.graphql.ResolveReference
import io.kest.graphql.SdlGenerator
import io.kest.graphql.GqlField
import io.kest.graphql.GqlIgnore
import io.kest.graphql.GqlInterface
import io.kest.graphql.GqlType
import io.kest.graphql.GqlUnion
import io.kest.graphql.useGraphQL
import io.kest.http.netty.NettyHttpAdapter
import io.kest.json.jackson.JacksonJsonModule
import io.kest.testing.*
import org.junit.jupiter.api.Test
import kotlin.test.*

data class CatalogItem(val id: String, val name: String, val price: Long?)
data class NewItem(val name: String, val price: Long)
class Review(val id: String, val text: String)

@Resolver
class CatalogResolver {
    @Query fun product(id: String): CatalogItem? = CatalogItem(id, "widget", 5)
    @Query fun products(tag: String?): List<CatalogItem> = listOf(CatalogItem("1", "a", 1), CatalogItem("2", "b", null))
    @Query fun greeting(): String = "hello"
    @Mutation fun addProduct(input: NewItem): CatalogItem = CatalogItem("9", input.name, input.price)
    @ResolveField("CatalogItem") fun reviews(product: CatalogItem): List<Review> = listOf(Review("r1", "great " + product.name))
    @ResolveReference("CatalogItem") fun ref(id: String): CatalogItem? = CatalogItem(id, "ref-$id", 7)
}
@GqlInterface(implementations = [Dog2::class, Cat2::class], description = "Something with a name") interface Pet2 { val name: String }
@GqlType(description = "A good dog") data class Dog2(override val name: String, @GqlField(description = "Does it bark", deprecated = "use loud") val barks: Boolean, @GqlIgnore val secret: String = "x") : Pet2
data class Cat2(override val name: String, val lives: Int) : Pet2
@GqlUnion(description = "Anything a search can find") sealed interface Found
data class Book(val title: String) : Found
@GqlType(name = "Writer") data class Writer2(val name: String) : Found

@Resolver class PetResolver {
    @Query fun pets(): List<Pet2> = listOf(Dog2("Rex", true), Cat2("Tom", 9))
    @Query fun search(q: String): List<Found> = listOf(Book("Dune"), Writer2("Herbert"))
}
@Resolver class ReviewsResolver {
    @ResolveReference("Product") fun product(id: String): Map<String, Any?> = mapOf("id" to id)
    @ResolveField("Product") fun reviews(product: Map<String, Any?>): List<Review> = listOf(Review("r-" + product["id"], "great " + product["id"]))
    @Query fun unused(): Boolean = true
}
@Module(imports = [JacksonJsonModule::class], controllers = [ReviewsResolver::class]) class ReviewsApp
@Module(imports = [JacksonJsonModule::class], controllers = [PetResolver::class]) class PetApp
@Module(imports = [JacksonJsonModule::class], controllers = [CatalogResolver::class]) class CatalogApp

class GraphQLExtrasTest {
    private fun gql(s: TestServer, q: String) = s.post("/graphql", Json.stringify(mapOf("query" to q))).text

    @Test fun `schema is generated from the resolvers and classes`() {
        val m = Testing.createModule<CatalogApp>()
        val sdl = SdlGenerator.generate(m.container)
        assertTrue("type Query {" in sdl && "product(id: ID!): CatalogItem" in sdl, sdl)
        assertTrue("type CatalogItem {" in sdl && "price: Long" in sdl && "reviews: [Review!]!" in sdl, sdl)
        assertTrue("input NewItemInput {" in sdl && "addProduct(input: NewItemInput!): CatalogItem!" in sdl, sdl)
        val s = m.startHttp(NettyHttpAdapter(0)) { useGraphQL { } }
        try { val r = gql(s, """{ product(id: "3") { id name reviews { text } } greeting }""")
            assertTrue("\"name\":\"widget\"" in r && "great widget" in r && "hello" in r, r)
            assertTrue("\"id\":\"9\"" in gql(s, """mutation { addProduct(input: {name: "x", price: 3}) { id } }"""))
        } finally { m.close() }
    }

    @Test fun `middleware, directives, plugins and response extensions`() {
        val m = Testing.createModule<CatalogApp>()
        val seen = mutableListOf<String>()
        val s = m.startHttp(NettyHttpAdapter(0)) { useGraphQL {
            schema = "directive @upper on FIELD_DEFINITION\ntype Query { greeting: String @upper }"
            middleware { env, next -> seen += env.field.name; next() }
            directive("upper") { _, _, next -> (next() as String).uppercase() }
            responseExtensions = { mapOf("cost" to 42) }
        } }
        try { val r = gql(s, """{ greeting }""")
            assertTrue("\"greeting\":\"HELLO\"" in r, r); assertTrue("\"cost\":42" in r, r); assertTrue("greeting" in seen, seen.toString())
        } finally { m.close() }
    }

    @Test fun `federation subgraph serves _service and _entities`() {
        val m = Testing.createModule<CatalogApp>()
        val s = m.startHttp(NettyHttpAdapter(0)) { useGraphQL { federation = true
            schema = "type CatalogItem @key(fields: \"id\") { id: ID! name: String! }\ntype Query { greeting: String }" } }
        try {
            assertTrue("@key" in gql(s, "{ _service { sdl } }"))
            val r = gql(s, """{ _entities(representations: [{__typename: "CatalogItem", id: "42"}]) { ... on CatalogItem { id name } } }""")
            assertTrue("ref-42" in r, r)
        } finally { m.close() }
    }

    @Test fun `code-first generates interfaces, unions, descriptions, deprecations and honours ignore and renames`() {
        val m = Testing.createModule<PetApp>()
        val sdl = SdlGenerator.generate(m.container)
        assertTrue("interface Pet2 {" in sdl && "\"Something with a name\"" in sdl, sdl)
        assertTrue("type Dog2 implements Pet2 {" in sdl && "type Cat2 implements Pet2 {" in sdl, sdl)
        assertTrue("barks: Boolean! @deprecated(reason: \"use loud\")" in sdl && "\"Does it bark\"" in sdl, sdl)
        assertFalse("secret" in sdl, "an ignored property is not in the schema")
        assertTrue("union Found = Book | Writer" in sdl && "type Writer {" in sdl, "a sealed interface is a union of its subclasses, and @GqlType renames: $sdl")
        val s = m.startHttp(NettyHttpAdapter(0)) { useGraphQL { } }
        try {
            val r = gql(s, "{ pets { __typename name ... on Dog2 { barks } ... on Cat2 { lives } } search(q: \"x\") { __typename ... on Book { title } ... on Writer { name } } }")
            assertTrue("\"__typename\":\"Dog2\"" in r && "\"barks\":true" in r && "\"lives\":9" in r, r)
            assertTrue("\"__typename\":\"Book\"" in r && "Dune" in r && "\"__typename\":\"Writer\"" in r && "Herbert" in r, r)
        } finally { m.close() }
    }

    @Test fun `a subgraph can extend an entity it does not own`() {
        val m = Testing.createModule<ReviewsApp>()
        val s = m.startHttp(NettyHttpAdapter(0)) { useGraphQL { federation = true
            schema = "type Product @key(fields: \"id\") @extends { id: ID! @external reviews: [Review!]! }\ntype Review { id: ID! text: String! }\ntype Query { unused: Boolean }" } }
        try {
            val r = gql(s, """{ _entities(representations: [{__typename: "Product", id: "42"}]) { ... on Product { id reviews { id text } } } }""")
            assertTrue("great 42" in r && "r-42" in r, r)
        } finally { m.close() }
    }
}
