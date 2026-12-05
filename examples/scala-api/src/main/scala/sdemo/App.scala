package sdemo

import io.kest.core._
import io.kest.http._
import io.kest.validation._
import scala.annotation.meta.field

case class NewBook(@(NotBlank @field) title: String, @(Min @field)(1) pages: Int)

@Injectable
class Library { private val books = new java.util.concurrent.CopyOnWriteArrayList[NewBook](); def add(b: NewBook): Int = { books.add(b); books.size }; def count: Int = books.size }

@Controller("/books")
class BookController(library: Library) {
  @Get("/count") def count(): java.util.Map[String, Int] = java.util.Map.of("count", library.count)
  @Get("/{id}") def find(@PathParam("id") id: Int, @QueryParam("verbose") verbose: java.util.Optional[java.lang.Boolean]): String = s"book $id" + (if (verbose.isPresent) " (verbose)" else "")
  @Post("") @HttpCode(201) def add(@Validated(groups = Array[Class[_]]()) @Body book: NewBook): java.util.Map[String, Int] = java.util.Map.of("total", library.add(book))
}

@Module(imports = Array(classOf[io.kest.json.jackson.JacksonJsonModule], classOf[io.kest.validation.ValidationModule]), providers = Array(classOf[Library]), controllers = Array(classOf[BookController]))
class AppModule
