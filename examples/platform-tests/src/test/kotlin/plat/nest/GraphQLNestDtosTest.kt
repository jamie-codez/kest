package plat.nest

import io.kest.core.Json
import io.kest.core.Module
import io.kest.graphql.Args
import io.kest.graphql.ArgsType
import io.kest.graphql.Field
import io.kest.graphql.InputType
import io.kest.graphql.Mutation
import io.kest.graphql.ObjectType
import io.kest.graphql.Query
import io.kest.graphql.Resolver
import io.kest.graphql.SdlGenerator
import io.kest.graphql.useGraphQL
import io.kest.http.netty.NettyHttpAdapter
import io.kest.json.jackson.JacksonJsonModule
import io.kest.testing.*
import org.junit.jupiter.api.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

// The NestJS GraphQL object type example, written with NestJS's decorator names (ObjectType, Field, Args, ArgsType, InputType). Each one is
// the Kest annotation it names, so the schema comes from the same code path as the GqlType, GqlField and GqlArg annotations.
// https://docs.nestjs.com/graphql/resolvers, https://docs.nestjs.com/graphql/mutations

@ObjectType
data class Post(@Field(type = "Int") val id: Int, @Field val title: String)

@ObjectType
data class Author(
    @Field(type = "Int") val id: Int,
    @Field(nullable = true) val firstName: String,
    @Field val lastName: String,
    val posts: List<Post>,
)

@ArgsType
data class RecipesArgs(
    @Field(type = "Int") val skip: Int = 0,
    @Field(type = "Int") val take: Int? = null,
    @Field val search: String? = null,
)

@InputType
data class NewAuthor(@Field val firstName: String, @Field val lastName: String?)

@ObjectType data class Stats(@Field(type = "Int") val views: Long, @Field(type = "Float") val rating: Int)

@Resolver
class AuthorResolver {
    private val authors = mutableListOf(Author(1, "Ada", "Lovelace", listOf(Post(10, "Notes"))))
    private val posts = listOf(Post(10, "Notes"), Post(11, "Engine"), Post(12, "Loops"))

    @Query fun author(@Args("id") id: Int): Author? = authors.firstOrNull { it.id == id }
    @Query fun recipes(@Args args: RecipesArgs): List<Post> = posts.drop(args.skip).take(args.take ?: posts.size)
    @Query fun stats(@Args("ids", type = "[ID!]!") ids: List<String>): Stats = Stats(ids.size.toLong(), 4)
    @Mutation fun createAuthor(@Args("input") input: NewAuthor): Author =
        Author(authors.size + 1, input.firstName, input.lastName ?: "", emptyList()).also { authors += it }
}

@Module(imports = [JacksonJsonModule::class], controllers = [AuthorResolver::class]) class NestDtoApp

class GraphQLNestDtosTest {
    private fun app(): Pair<TestingModule, TestServer> {
        val m = Testing.createModule<NestDtoApp>()
        return m to m.startHttp(NettyHttpAdapter(0)) { useGraphQL {} }
    }
    private fun gql(s: TestServer, q: String) = s.post("/graphql", Json.stringify(mapOf("query" to q))).text

    @Test fun `an ObjectType with a nullable field and a list field is the schema type, with NestJS's field types`() {
        val (m, s) = app()
        try {
            val sdl = SdlGenerator.generate(m.container)
            assertTrue("type Author {\n  id: Int!\n  firstName: String\n  lastName: String!\n  posts: [Post!]!\n}" in sdl, "the Author type:\n$sdl")
            assertTrue("author(id: Int!): Author" in sdl, sdl)
            assertTrue("type Post {\n  id: Int!\n  title: String!\n}" in sdl, "the Post type:\n$sdl")
            assertTrue("author(id: Int!): Author" in sdl, sdl)
        } finally { m.close() }
    }

    @Test fun `a Field type overrides the inferred GraphQL type, for fields and arguments`() {
        val (m, s) = app()
        try {
            val sdl = SdlGenerator.generate(m.container)
            assertTrue("type Stats {\n  views: Int!\n  rating: Float!\n}" in sdl, "Field(type = ...) is the schema type:\n$sdl")
            assertTrue("stats(ids: [ID!]!): Stats!" in sdl, "Args(type = ...) is the argument type:\n$sdl")
        } finally { m.close() }
    }

    @Test fun `an ArgsType's fields are the arguments of the method that takes it, and fields with a default are optional`() {
        val (m, s) = app()
        try {
            val sdl = SdlGenerator.generate(m.container)
            assertTrue("recipes(skip: Int, take: Int, search: String): [Post!]!" in sdl, "the ArgsType fields are the arguments:\n$sdl")
            assertFalse("RecipesArgs" in sdl, "the ArgsType class is not a schema type:\n$sdl")
        } finally { m.close() }
    }

    @Test fun `an InputType is named exactly as its class, with no Input suffix`() {
        val (m, s) = app()
        try {
            val sdl = SdlGenerator.generate(m.container)
            assertTrue("createAuthor(input: NewAuthor!): Author!" in sdl, sdl)
            assertTrue("input NewAuthor {\n  firstName: String!\n  lastName: String\n}" in sdl, "the input type:\n$sdl")
        } finally { m.close() }
    }

    @Test fun `the resolvers answer the queries and mutation the schema describes`() {
        val (m, s) = app()
        try {
            assertTrue("\"Notes\"" in gql(s, "{ author(id: 1) { firstName posts { title } } }"), "the author's post comes back")
            assertTrue("\"Engine\"" in gql(s, "{ recipes(skip: 1, take: 1) { title } }"), "skip and take bind from ArgsType")
            assertTrue("\"Notes\"" in gql(s, "{ recipes { title } }"), "the ArgsType defaults apply when the arguments are left out")
            assertTrue("\"Lin\"" in gql(s, "mutation { createAuthor(input: { firstName: \"Lin\" }) { firstName } }"), "the InputType argument binds")
        } finally { m.close() }
    }
}
