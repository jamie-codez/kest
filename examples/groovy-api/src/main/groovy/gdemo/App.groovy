package gdemo

import io.kest.core.*
import io.kest.http.*
import io.kest.validation.*

class NewNote {
    @NotBlank String text
    @Min(1L) int priority
}

@Injectable
class Notes {
    final List<NewNote> all = new java.util.concurrent.CopyOnWriteArrayList<NewNote>()
    int add(NewNote n) { all << n; all.size() }
}

@Controller("/notes")
class NoteController {
    private final Notes notes
    NoteController(Notes notes) { this.notes = notes }

    @Get("/count") Map<String, Integer> count() { [count: notes.all.size()] }
    @Get("/{id}") String find(@PathParam("id") int id, @QueryParam(value = "tag") String tag) { "note $id" + (tag ? " #$tag" : "") }
    @Post("") @HttpCode(201) Map<String, Integer> add(@Validated @Body NewNote note) { [total: notes.add(note)] }
}

@Module(imports = [io.kest.json.jackson.JacksonJsonModule, io.kest.validation.ValidationModule], providers = [Notes], controllers = [NoteController])
class AppModule {}
