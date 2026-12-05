package jdemo;

import io.kest.core.Controller;
import io.kest.http.*;
import java.util.Map;
import org.jetbrains.annotations.Nullable;

@Controller("/notes")
public class NoteController {
    private final Notes notes;
    public NoteController(Notes notes) { this.notes = notes; }

    @Get("/count") public Map<String, Integer> count() { return Map.of("count", notes.count()); }
    @Get("/{id}") public String find(@PathParam("id") int id, @QueryParam("tag") @Nullable String tag) { return "note " + id + (tag == null ? "" : " #" + tag); }
    @Post("") @HttpCode(201) public Map<String, Integer> add(@Body NewNote note) { return Map.of("total", notes.add(note)); }
}
