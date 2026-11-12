package plat

import io.kest.core.*
import io.kest.graphql.Query
import io.kest.graphql.Resolver
import io.kest.graphql.useGraphQL
import io.kest.http.netty.NettyHttpAdapter
import io.kest.json.jackson.JacksonJsonModule
import io.kest.testing.*
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.LocalDate
import kotlin.test.*

interface Animal { val name: String }
data class Dog(override val name: String, val barks: Boolean) : Animal
data class Cat(override val name: String, val lives: Int) : Animal
enum class Mood { CALM, ANGRY }
class Tree(val name: String, val child: Tree?)

val TYPES_SCHEMA = """
    scalar DateTime
    scalar Date
    scalar Long
    scalar JSON
    scalar UUID
    scalar Money
    enum Mood { CALM ANGRY }
    interface Animal { name: String! }
    type Dog implements Animal { name: String! barks: Boolean! }
    type Cat implements Animal { name: String! lives: Int! }
    union Pet = Dog | Cat
    type Tree { name: String! child: Tree }
    type Query {
        animals: [Animal!]!
        pets(onlyDogs: Boolean): [Pet!]!
        flip(mood: Mood!): Mood!
        now: DateTime
        day(on: Date!): Date!
        big: Long!
        meta: JSON
        id: UUID!
        price: Money!
        tree(depth: Int!): Tree
    }
"""

@Resolver
class TypesResolver {
    @Query fun animals(): List<Animal> = listOf(Dog("Rex", true), Cat("Tom", 9))
    @Query fun pets(onlyDogs: Boolean?): List<Animal> = if (onlyDogs == true) listOf(Dog("Rex", true)) else listOf(Dog("Rex", true), Cat("Tom", 9))
    @Query fun flip(mood: Mood): Mood = if (mood == Mood.CALM) Mood.ANGRY else Mood.CALM
    @Query fun now(): Instant = Instant.parse("2026-11-12T10:15:30Z")
    @Query fun day(on: LocalDate): LocalDate = on.plusDays(1)
    @Query fun big(): Long = 9_000_000_000L
    @Query fun meta(): Map<String, Any?> = mapOf("a" to 1, "b" to listOf(true, null), "c" to mapOf("d" to "e"))
    @Query fun id(): java.util.UUID = java.util.UUID.fromString("123e4567-e89b-12d3-a456-426614174000")
    @Query fun price(): Long = 1999
    @Query fun tree(depth: Int): Tree? = (depth downTo 1).fold(null as Tree?) { child, i -> Tree("n$i", child) }
}
@Module(imports = [JacksonJsonModule::class], controllers = [TypesResolver::class]) class TypesApp

class GraphQLTypesTest {
    private fun app(configure: io.kest.graphql.GraphQLOptions.() -> Unit = {}): Pair<TestingModule, TestServer> {
        val m = Testing.createModule<TypesApp>()
        return m to m.startHttp(NettyHttpAdapter(0)) { useGraphQL { schema = TYPES_SCHEMA; scalar(graphql.schema.GraphQLScalarType.newScalar().name("Money").coercing(object : graphql.schema.Coercing<Long, String> {
            override fun serialize(r: Any): String = "$" + (r as Long) / 100 + "." + "%02d".format(r % 100)
            override fun parseValue(i: Any): Long = 0; override fun parseLiteral(i: Any): Long = 0 }).build()); configure() } }
    }
    private fun gql(s: TestServer, q: String) = s.post("/graphql", Json.stringify(mapOf("query" to q))).text

    @Test fun `interfaces, unions, enums and custom scalars work, with fragments on the concrete types`() {
        val (m, s) = app()
        try {
            val a = gql(s, "{ animals { name ... on Dog { barks } ... on Cat { lives } __typename } }")
            assertTrue("\"name\":\"Rex\"" in a && "\"barks\":true" in a && "\"__typename\":\"Dog\"" in a, a); assertTrue("\"lives\":9" in a && "\"__typename\":\"Cat\"" in a, a)
            val p = gql(s, "{ pets(onlyDogs: false) { ... on Dog { name } ... on Cat { name lives } } }"); assertTrue("Rex" in p && "Tom" in p && "\"lives\":9" in p, p)
            assertTrue("\"flip\":\"ANGRY\"" in gql(s, "{ flip(mood: CALM) }"), "an enum goes in and comes out")
            assertTrue("errors" in gql(s, "{ flip(mood: SLEEPY) }"), "an unknown enum value is refused")
            assertTrue("\"now\":\"2026-11-12T10:15:30Z\"" in gql(s, "{ now }")); assertTrue("\"day\":\"2026-02-01\"" in gql(s, """{ day(on: "2026-01-31") }"""))
            assertTrue("\"big\":9000000000" in gql(s, "{ big }")); assertTrue("\"id\":\"123e4567-e89b-12d3-a456-426614174000\"" in gql(s, "{ id }")); assertTrue("\"price\":\"${'$'}19.99\"" in gql(s, "{ price }"), "your own scalar")
            val meta = gql(s, "{ meta }"); assertTrue("\"a\":1" in meta && "\"d\":\"e\"" in meta, meta)
            assertTrue("errors" in gql(s, """{ day(on: "not a date") }"""), "a bad scalar value is a GraphQL error")
        } finally { m.close() }
    }

    @Test fun `queries that nest too deeply or select too much are refused`() {
        val (m, s) = app { maxDepth = 5; maxComplexity = 20 }
        try {
            fun nest(n: Int): String = if (n == 0) "name" else "name child { ${nest(n - 1)} }"
            assertTrue("\"name\":\"n1\"" in gql(s, "{ tree(depth: 3) { ${nest(2)} } }"), "within the limit")
            val deep = gql(s, "{ tree(depth: 10) { ${nest(8)} } }"); assertTrue("errors" in deep && "depth" in deep.lowercase(), deep)
            val wide = gql(s, "{ " + (1..30).joinToString(" ") { "a$it: big" } + " }"); assertTrue("errors" in wide && "complexity" in wide.lowercase(), wide)
        } finally { m.close() }
        val (m2, s2) = app { maxDepth = 0; maxComplexity = 0 }          // 0 turns a limit off
        try { assertFalse("errors" in gql(s2, "{ tree(depth: 30) { ${(1..20).fold("name") { acc, _ -> "name child { $acc }" }} } }")) } finally { m2.close() }
    }

    @Test fun `a scalar declared in the schema with no implementation fails at start-up with the way out`() {
        val m = Testing.createModule<TypesApp>()
        try {
            val e = assertFailsWith<KestException> { m.startHttp(NettyHttpAdapter(0)) { useGraphQL { schema = "scalar Mystery type Query { x: Mystery }" } } }
            assertTrue("scalar Mystery" in e.message!! && "scalar(" in e.message!!, e.message)
        } finally { m.close() }
    }
}
