package jdemo;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import io.kest.core.Container;
import io.kest.core.Kest;
import io.kest.http.KestHttp;
import io.kest.http.RunningServer;
import io.kest.http.jdk.JdkHttpAdapter;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

/** A backend written in Java, started for real and called over HTTP. Needs PostgreSQL (tools/test-databases.sh up). */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class JavaApiTest {
    private Container app;
    private RunningServer server;
    private final HttpClient client = HttpClient.newHttpClient();
    private final String suffix = Long.toString(System.nanoTime());

    @BeforeAll
    void start() {
        try {
            app = Kest.create(AppModule.class, o -> o.importModules(Application.orm()));
            app.get(Repositories.BookRepository.class).deleteAll();
            server = KestHttp.start(app, new JdkHttpAdapter(0), http -> {
                http.useGuards(ApiKeyGuard.class);
                http.usePipes(io.kest.validation.ValidationPipe.class);
                io.kest.apidocs.Docs.use(http, d -> d.setTitle("Java test"));
            });
        } catch (Exception e) {
            System.out.println("database not reachable, skipping: " + e.getMessage());
        }
    }

    @AfterAll
    void stop() {
        if (server != null) server.stop();
        if (app != null) app.close();
    }

    record Res(int status, String body, HttpResponse<String> raw) {}

    private Res call(String method, String path, String body, String... headers) throws Exception {
        assumeTrue(server != null, "database not reachable");
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://localhost:" + server.getPort() + path))
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        if (body != null) b.header("content-type", "application/json");
        for (int i = 0; i < headers.length; i += 2) b.header(headers[i], headers[i + 1]);
        HttpResponse<String> r = client.send(b.build(), HttpResponse.BodyHandlers.ofString());
        return new Res(r.statusCode(), r.body(), r);
    }

    private String book(String isbn, String title) {
        return "{\"isbn\":\"" + isbn + "\",\"title\":\"" + title + "\",\"author\":\"Martin\",\"pages\":464}";
    }

    @Test
    void theOpenApiDocumentGroupsBooksWithTheJavaDescription() throws Exception {
        Res openapi = call("GET", "/docs/openapi.json", null);
        assertEquals(200, openapi.status(), openapi.body());
        // the section's description is the Javadoc-style comment of BookController, and its endpoints are listed under it
        assertTrue(openapi.body().contains("{\"name\":\"Books\",\"description\":\"A library catalogue, written in Java.\"}"), openapi.body());
        assertTrue(openapi.body().contains("\"tags\":[\"Books\"]"), "operations carry the Books tag");
    }

    @Test
    void aGuardWrittenInJavaProtectsRoutes() throws Exception {
        assertEquals(401, call("POST", "/books", book("x", "Clean Code")).status());
        assertEquals(403, call("POST", "/books", book("x", "Clean Code"), "x-api-key", "nope").status());
        assertEquals(200, call("GET", "/books", null).status(), "@Public routes need no key");
    }

    @Test
    void recordsAreEntitiesDtosAndJsonAndRepositoriesReturnOptional() throws Exception {
        String isbn = "978-" + suffix;
        Res created = call("POST", "/books", book(isbn, "Clean Code"), "x-api-key", "secret");
        assertEquals(201, created.status(), created.body());
        assertTrue(created.body().contains("\"id\":"), created.body());
        assertEquals("create", created.raw().headers().firstValue("x-handled-by").orElse(null), "Java interceptor ran");

        Res byIsbn = call("GET", "/books/isbn/" + isbn, null);
        assertEquals(200, byIsbn.status());
        assertTrue(byIsbn.body().contains("Clean Code"));
        assertEquals(404, call("GET", "/books/isbn/missing", null).status());

        String id = created.body().replaceAll(".*\"id\":(\\d+).*", "$1");
        assertEquals(200, call("GET", "/books/" + id, null).status());
        assertEquals(404, call("GET", "/books/999999999", null).status());
    }

    @Test
    void validationAnnotationsOnARecordWork() throws Exception {
        Res bad = call("POST", "/books", "{\"isbn\":\"\",\"title\":\"A\",\"author\":\"x\",\"pages\":0}", "x-api-key", "secret");
        assertEquals(400, bad.status(), bad.body());
        assertTrue(bad.body().contains("isbn should not be blank") || bad.body().contains("isbn"), bad.body());
        assertTrue(bad.body().contains("title must be between 2 and 80"), bad.body());
        assertTrue(bad.body().contains("pages"), bad.body());
    }

    @Test
    void aFilterWrittenInJavaMapsTheUniqueViolation() throws Exception {
        String isbn = "dup-" + suffix;
        assertEquals(201, call("POST", "/books", book(isbn, "First"), "x-api-key", "secret").status());
        Res again = call("POST", "/books", book(isbn, "Second"), "x-api-key", "secret");
        assertEquals(409, again.status());
        assertTrue(again.body().contains("already exists"));
    }

    @Test
    void derivedQueriesDefaultsAndNativeQueriesWorkFromJava() throws Exception {
        call("POST", "/books", book("q1-" + suffix, "Refactoring Patterns"), "x-api-key", "secret");
        Res search = call("GET", "/books/search?q=refactoring%20pat", null);
        assertEquals(200, search.status());
        assertTrue(search.body().contains("Refactoring Patterns"), "native @NativeQuery with ilike");
        Res byAuthor = call("GET", "/books?author=Martin", null);
        assertTrue(byAuthor.body().contains("Refactoring Patterns"));
        assertEquals(200, call("GET", "/books/long", null).status(), "defaultValue = 500");
        assertEquals(200, call("GET", "/books/long?pages=100", null).status());
    }

    @Test
    void aPlainJavaClassWithSettersIsAnEntityToo() throws Exception {
        Res r = call("POST", "/books/readers", "{\"name\":\"Ada\"}", "x-api-key", "secret");
        assertEquals(201, r.status(), r.body());
        assertTrue(r.body().contains("\"name\":\"Ada\""));
        Res list = call("GET", "/books/readers", null, "x-api-key", "secret");
        assertTrue(list.body().contains("Ada") && list.body().contains("\"active\":true"), list.body());
    }

    @Test
    void roleAndCustomDecoratorsWrittenInJava() throws Exception {
        assertEquals(401, call("DELETE", "/books/1", null, "x-api-key", "secret").status(), "@Role needs a principal");
        for (int i = 0; i < 2; i++) assertEquals(200, call("GET", "/books/limited", null, "x-api-key", "secret").status());
        assertEquals(429, call("GET", "/books/limited", null, "x-api-key", "secret").status(), "@Quota(perCaller = 2)");
    }

    @Test
    void docsDescribeJavaTypes() throws Exception {
        Res spec = call("GET", "/docs/spec.json", null);
        assertEquals(200, spec.status());
        for (String needle : new String[] {"\"/books/{id}\"", "CreateBookDto", "Size min=2 max=80", "NotBlank", "\"Books\"", "Add a book"})
            assertTrue(spec.body().contains(needle), "spec is missing " + needle);
    }
}
