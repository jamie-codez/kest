package tutorials.graphql

import io.kest.graphql.SdlGenerator
import io.kest.http.jdk.JdkHttpAdapter
import org.junit.jupiter.api.Test
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The GraphQL tutorial over HTTP: the generated schema, queries with nested fields, mutations, and the errors. */
class RecipesApiTest {
    private val http = HttpClient.newHttpClient()

    private fun gql(base: String, query: String): String {
        val body = """{"query":${io.kest.core.Json.stringify(query)}}"""
        val r = http.send(
            HttpRequest.newBuilder(URI("$base/graphql")).header("content-type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build(),
            HttpResponse.BodyHandlers.ofString(),
        )
        assertEquals(200, r.statusCode(), r.body())
        return r.body()
    }

    @Test fun `the schema is generated from the resolvers`() {
        val sdl = SdlGenerator.generate(recipesApp())
        assertTrue("type Query {" in sdl && "recipes(tag: String): [Recipe!]!" in sdl, sdl)
        assertTrue("recipe(id: ID!): Recipe" in sdl, sdl)
        assertTrue("type Recipe {" in sdl && "author: Author" in sdl, sdl)
        assertTrue("input NewRecipeInput {" in sdl && "addRecipe(input: NewRecipeInput!): Recipe!" in sdl, sdl)
    }

    @Test fun `queries, nested fields, mutations and errors`() {
        val app = recipesApp()
        val server = app.serveRecipes(JdkHttpAdapter(0))
        val base = "http://localhost:${server.port}"
        try {
            val dinner = gql(base, """{ recipes(tag: "dinner") { id title author { name } } }""")
            assertTrue("\"title\":\"Shakshuka\"" in dinner && "\"name\":\"Ada Lovelace\"" in dinner, dinner)
            assertFalse("Porridge" in dinner)

            val one = gql(base, """{ recipe(id: "2") { title tags author { id name } } }""")
            assertTrue("\"title\":\"Porridge\"" in one && "\"name\":\"Grace Hopper\"" in one, one)

            assertTrue("\"recipe\":null" in gql(base, """{ recipe(id: "999") { id } }"""))

            val added = gql(base, """mutation { addRecipe(input: {title: "Toast", authorId: "a2", tags: ["breakfast"]}) { id title } }""")
            assertTrue("\"title\":\"Toast\"" in added, added)
            assertTrue("Toast" in gql(base, """{ recipes(tag: "breakfast") { title } }"""))

            assertTrue("\"deleteRecipe\":true" in gql(base, """mutation { deleteRecipe(id: "2") }"""))
            assertTrue("\"recipe\":null" in gql(base, """{ recipe(id: "2") { id } }"""))

            val bad = gql(base, """mutation { addRecipe(input: {title: "", authorId: "a1", tags: []}) { id } }""")
            assertTrue("\"errors\"" in bad && "A recipe needs a title" in bad, bad)
        } finally {
            server.stop()
            app.close()
        }
    }
}
