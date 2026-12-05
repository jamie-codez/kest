package mdemo

import io.kest.core.Controller
import io.kest.core.Injectable
import io.kest.core.Module
import io.kest.http.*
import io.kest.json.jackson.JacksonJsonModule
import io.kest.validation.Min
import io.kest.validation.NotBlank
import io.kest.validation.ValidationModule

data class NewNote(@param:NotBlank val text: String, @param:Min(1) val priority: Int)

@Injectable
class Notes { private val all = java.util.concurrent.CopyOnWriteArrayList<NewNote>(); fun add(n: NewNote): Int { all += n; return all.size }; fun count() = all.size }

@Controller("/notes")
class NoteController(private val notes: Notes) {
    @Get("/count") fun count(): Map<String, Int> = mapOf("count" to notes.count())
    @Get("/{id}") fun find(@PathParam id: Int, @QueryParam tag: String?): String = "note $id" + (tag?.let { " #$it" } ?: "")
    @Post @HttpCode(201) fun add(@Validated @Body note: NewNote): Map<String, Int> = mapOf("total" to notes.add(note))
}

@Module(imports = [JacksonJsonModule::class, ValidationModule::class], providers = [Notes::class], controllers = [NoteController::class])
class AppModule
