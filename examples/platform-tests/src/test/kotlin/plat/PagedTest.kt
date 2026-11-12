package plat

import io.kest.core.*
import io.kest.http.*
import io.kest.http.netty.NettyHttpAdapter
import io.kest.json.jackson.JacksonJsonModule
import io.kest.testing.*
import org.junit.jupiter.api.Test
import kotlin.test.*

class Widget(val id: Int, val name: String)

@Controller("/widgets")
class WidgetController {
    private val all = (1..95).map { Widget(it, "w%02d".format(it)) }
    @Get fun list(@Paged(defaultSize = 10, maxSize = 25, sortable = ["name", "id"], defaultSort = "-id") page: Pageable): Page<Widget> {
        val sorted = all.sortedWith(Comparator { a, b -> page.sort.orders.fold(0) { acc, o -> if (acc != 0) acc else (if (o.property == "name") a.name.compareTo(b.name) else a.id.compareTo(b.id)).let { if (o.descending) -it else it } } })
        return Page(sorted.drop(page.offset.toInt()).take(page.size), page.page, page.size, all.size.toLong(), page.sort)
    }
    @Get("/echo") fun echo(@Paged page: Pageable) = mapOf("page" to page.page, "size" to page.size, "sort" to page.sort.toString())
}
@Module(imports = [JacksonJsonModule::class], controllers = [WidgetController::class]) class WidgetApp

class PagedTest {
    @Test fun `@Paged binds page, size and sort, defaults and limits, and a Page serialises with its totals`() {
        val m = Testing.createModule<WidgetApp>(); val s = m.startHttp(NettyHttpAdapter(0))
        try {
            val first = Json.parseObject(s.get("/widgets").expectStatus(200).text)
            assertEquals(10L, (first["size"] as Number).toLong()); assertEquals(1L, (first["page"] as Number).toLong()); assertEquals(95L, (first["total"] as Number).toLong()); assertEquals(10L, (first["pages"] as Number).toLong())
            assertEquals(true, first["hasNext"]); assertEquals(false, first["hasPrevious"]); assertEquals(10, (first["items"] as List<*>).size)
            assertEquals(95L, ((first["items"] as List<*>).first() as Map<*, *>)["id"].let { (it as Number).toLong() }, "defaultSort = -id")

            val p10 = Json.parseObject(s.get("/widgets?page=10&size=10&sort=name").text); assertEquals(5, (p10["items"] as List<*>).size, "a short last page"); assertEquals(false, p10["hasNext"]); assertEquals(true, p10["hasPrevious"])
            assertEquals("w15", (((Json.parseObject(s.get("/widgets?page=3&size=7&sort=name").text)["items"]) as List<*>).first() as Map<*, *>)["name"])
            assertEquals("-id,name", Json.parseObject(s.get("/widgets/echo?sort=-id&sort=name").text)["sort"]); assertEquals("name,-id", Json.parseObject(s.get("/widgets/echo?sort=name:asc,id:desc").text)["sort"])
            assertEquals(20L, (Json.parseObject(s.get("/widgets/echo").text)["size"] as Number).toLong(), "the annotation's default size")

            for (bad in listOf("page=0", "page=-1", "page=abc", "size=0", "size=26", "size=x", "sort=secret", "sort=name%3Bdrop"))
                assertEquals(400, s.get("/widgets?$bad").status, "?$bad is refused")
            assertTrue("size" in s.get("/widgets?size=26").text, "and the message says why")
        } finally { m.close() }
    }
}
