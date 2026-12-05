package jdemo;

import io.kest.apidocs.ApiOperation;
import io.kest.apidocs.ApiProperty;
import io.kest.apidocs.ApiResponse;
import io.kest.apidocs.ApiTags;
import io.kest.core.Controller;
import io.kest.http.Body;
import io.kest.http.Delete;
import io.kest.http.Get;
import io.kest.http.HttpCode;
import io.kest.http.HttpContext;
import io.kest.http.NotFoundException;
import io.kest.http.PathParam;
import io.kest.http.Post;
import io.kest.http.QueryParam;
import io.kest.http.Role;
import io.kest.http.UseFilters;
import io.kest.http.UseInterceptors;
import io.kest.validation.NotBlank;
import io.kest.validation.Positive;
import io.kest.validation.Size;
import java.util.List;
import org.jetbrains.annotations.Nullable;

/** The request body. A record with validation annotations: no Kotlin involved. */
record CreateBookDto(
        @ApiProperty(description = "ISBN-13", example = "\"9780132350884\"") @NotBlank String isbn,
        @NotBlank @Size(min = 2, max = 80) String title,
        @NotBlank String author,
        @Positive int pages) {
}

/** A library catalogue, written in Java. */
@ApiTags("Books")
@Controller("/books")
@UseInterceptors(StampInterceptor.class)
@UseFilters(DuplicateFilter.class)
public class BookController {
    private final Repositories.BookRepository books;
    private final Repositories.ReaderRepository readers;

    public BookController(Repositories.BookRepository books, Repositories.ReaderRepository readers) {
        this.books = books;
        this.readers = readers;
    }

    /** List books, optionally by author */
    @Public
    @Get
    public List<Book> list(@QueryParam("author") @Nullable String author) {
        return author == null ? books.findAll() : books.findByAuthorOrderByTitleAsc(author);
    }

    /** Get a book by id */
    @Public
    @Get("/{id}")
    public Book get(@PathParam("id") long id) {
        return books.findOptional(id).orElseThrow(() -> new NotFoundException("Book " + id + " not found"));
    }

    /** Find a book by ISBN */
    @Public
    @Get("/isbn/{isbn}")
    public Book byIsbn(@PathParam("isbn") String isbn) {
        return books.findByIsbn(isbn).orElseThrow(() -> new NotFoundException("No book with ISBN " + isbn));
    }

    @Public
    @Get("/long")
    public List<Book> longBooks(@QueryParam(value = "pages", defaultValue = "500") int pages) {
        return books.findByPagesGreaterThan(pages);
    }

    @Public
    @Get("/search")
    public List<Book> search(@QueryParam("q") String q) {
        return books.searchTitles("%" + q + "%");
    }

    /** Add a book. The ISBN is unique: a second try is a 409 from the DuplicateFilter. */
    @ApiOperation(summary = "Add a book")
    @ApiResponse(status = 409, description = "That ISBN exists")
    @Quota(perCaller = 100)
    @Post
    public Book create(@Body CreateBookDto dto) {
        return books.save(new Book(null, dto.isbn(), dto.title(), dto.author(), dto.pages(), 0));
    }

    @Role("LIBRARIAN")
    @HttpCode(204)
    @Delete("/{id}")
    public void remove(@PathParam("id") long id) {
        if (!books.deleteById(id)) throw new NotFoundException("Book " + id + " not found");
    }

    /** Mutable POJO entities work too */
    @Post("/readers")
    public Reader addReader(@Body Reader reader, HttpContext ctx) {
        return readers.save(new Reader(reader.getName()));
    }

    @Get("/readers")
    public List<Reader> activeReaders() {
        return readers.findByActiveTrue();
    }

    @Quota(perCaller = 2)
    @Get("/limited")
    public String limited() {
        return "ok";
    }
}
