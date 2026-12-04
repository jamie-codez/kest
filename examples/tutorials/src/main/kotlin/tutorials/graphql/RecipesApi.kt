package tutorials.graphql

import io.kest.core.Container
import io.kest.core.Injectable
import io.kest.core.Kest
import io.kest.core.Module
import io.kest.graphql.Mutation
import io.kest.graphql.Query
import io.kest.graphql.Resolver
import io.kest.graphql.ResolveField
import io.kest.graphql.useGraphQL
import io.kest.http.BadRequestException
import io.kest.http.RunningServer
import io.kest.http.http
import io.kest.json.jackson.JacksonJsonModule
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

// NestJS "GraphQL (code first)": resolvers are plain classes, the schema is generated from their signatures and data classes.
// Nothing here writes SDL by hand: @Query and @Mutation methods become fields, data classes become types, and
// @ResolveField adds a field to a type that another query returns.

data class Author(val id: String, val name: String)
data class Recipe(val id: String, val title: String, val authorId: String, val tags: List<String>)
data class NewRecipeInput(val title: String, val authorId: String, val tags: List<String> = emptyList())

@Injectable
class RecipeStore {
    private val authors = ConcurrentHashMap<String, Author>().apply {
        put("a1", Author("a1", "Ada Lovelace"))
        put("a2", Author("a2", "Grace Hopper"))
    }
    private val recipes = ConcurrentHashMap<String, Recipe>()
    private val ids = AtomicLong(0)

    init {
        add(NewRecipeInput("Shakshuka", "a1", listOf("eggs", "dinner")))
        add(NewRecipeInput("Porridge", "a2", listOf("breakfast")))
    }

    fun add(input: NewRecipeInput): Recipe {
        if (input.title.isBlank()) throw BadRequestException("A recipe needs a title")
        if (!authors.containsKey(input.authorId)) throw BadRequestException("No author ${input.authorId}")
        val id = ids.incrementAndGet().toString()
        return Recipe(id, input.title, input.authorId, input.tags).also { recipes[id] = it }
    }

    fun find(id: String): Recipe? = recipes[id]
    fun all(tag: String?): List<Recipe> = recipes.values.filter { tag == null || tag in it.tags }.sortedBy { it.id.toLong() }
    fun author(id: String): Author? = authors[id]
    fun remove(id: String): Boolean = recipes.remove(id) != null
}

@Resolver
class RecipeResolver(private val store: RecipeStore) {
    /** `recipes(tag: "dinner") { id title }` */
    @Query fun recipes(tag: String?): List<Recipe> = store.all(tag)

    /** `recipe(id: "1")`: null when there is none. */
    @Query fun recipe(id: String): Recipe? = store.find(id)

    @Mutation fun addRecipe(input: NewRecipeInput): Recipe = store.add(input)

    @Mutation fun deleteRecipe(id: String): Boolean = store.remove(id)

    /** A field on `Recipe` that is not a property of it: `recipe(id: "1") { author { name } }`. */
    @ResolveField("Recipe") fun author(recipe: Recipe): Author? = store.author(recipe.authorId)
}

@Module(
    imports = [JacksonJsonModule::class],
    controllers = [RecipeResolver::class],
    providers = [RecipeStore::class],
)
class RecipesModule

/** Serves the schema generated from the resolvers, with the explorer page for browsers at GET /graphql. */
fun recipesApp(): Container = Kest.create<RecipesModule> {}

fun Container.serveRecipes(adapter: io.kest.http.HttpAdapter): RunningServer = http(adapter) {
    useGraphQL {
        maxDepth = 6
        maxComplexity = 200
    }
}
