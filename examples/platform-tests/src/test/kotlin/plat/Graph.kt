package plat

import io.kest.core.Injectable
import io.kest.graphql.Mutation
import io.kest.graphql.Query
import io.kest.graphql.ResolveField
import io.kest.graphql.Resolver

class GqlUser(val id: String, val name: String)
class GqlOrder(val id: String, val total: Double)
class NewUser(val name: String = "", val tags: List<String> = emptyList())

val GRAPHQL_SCHEMA = """
    type User { id: ID!  name: String!  orders: [Order!]! }
    type Order { id: ID!  total: Float! }
    input NewUser { name: String!  tags: [String!] }
    type Query { hello(name: String = "world"): String!  user(id: ID!): User  users: [User!]! }
    type Mutation { addUser(name: String!): User!  addTagged(input: NewUser!): String! }
"""

@Resolver
class GraphResolvers {
    private val users = java.util.concurrent.ConcurrentHashMap<String, GqlUser>().apply { put("1", GqlUser("1", "Ann")); put("2", GqlUser("2", "Bob")) }

    @Query fun hello(name: String): String = "Hello, $name!"
    @Query fun user(id: String): GqlUser? = users[id]
    @Query fun users(): List<GqlUser> = users.values.sortedBy { it.id }
    @Mutation fun addUser(name: String): GqlUser = GqlUser((users.size + 1).toString(), name).also { users[it.id] = it }
    @Mutation fun addTagged(input: NewUser): String = "${input.name}:${input.tags.joinToString("+")}"
    @ResolveField("User", "orders") fun orders(user: GqlUser): List<GqlOrder> = listOf(GqlOrder("o-${user.id}", user.id.toDouble() * 10))
}
