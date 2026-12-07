package parity

import io.kest.core.Controller
import io.kest.core.MappedKind
import io.kest.core.MappedType
import io.kest.core.Module
import io.kest.http.*
import io.kest.json.jackson.JacksonJsonModule
import io.kest.testing.Testing
import io.kest.validation.Email
import io.kest.validation.ValidationPipe
import io.kest.validation.NotBlank
import io.kest.validation.Size
import io.kest.validation.ValidationModule
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

// NestJS @nestjs/mapped-types: PartialType, PickType, OmitType and IntersectionType. Kotlin cannot extend a class's properties,
// so each mapped DTO is a marker interface that the processor turns into a data class with the source's properties.

data class CreateUser(
    @NotBlank val name: String,
    @Email val email: String,
    @Size(min = 8) val password: String,
    val age: Int,
)

data class PostalAddress(val city: String, val zip: String)

@MappedType(MappedKind.PARTIAL, of = [CreateUser::class], name = "UpdateUser")
interface UpdateUserSpec

@MappedType(MappedKind.PICK, of = [CreateUser::class], name = "UserSummary", fields = ["name", "email"])
interface UserSummarySpec

@MappedType(MappedKind.OMIT, of = [CreateUser::class], name = "PublicCreateUser", fields = ["password"])
interface PublicCreateUserSpec

@MappedType(MappedKind.INTERSECTION, of = [CreateUser::class, PostalAddress::class], name = "CustomerRecord")
interface CustomerRecordSpec

// a field-target constraint (`@field:NotBlank` on SearchDto.q) is kept by a mapped type that picks the property
@MappedType(MappedKind.PICK, of = [SearchDto::class], name = "SearchPick", fields = ["q"])
interface SearchPickSpec

@Controller("/mapped-search")
class MappedSearchController {
    @Post("/search") fun search(@Body dto: SearchPick): String = dto.q.orEmpty()
}

// two sources that share `label`: the combined type keeps the constraints of both
data class ShareA(@NotBlank val label: String)
data class ShareB(@Size(min = 3) val label: String)

@MappedType(MappedKind.INTERSECTION, of = [ShareA::class, ShareB::class], name = "ShareCombined")
interface ShareCombinedSpec

@Controller("/users")
class MappedController {
    @Patch("/{id}") fun update(@PathParam("id") id: String, @Body dto: UpdateUser): String =
        "$id:${dto.name}:${dto.email}:${dto.password}:${dto.age}"
    @Post("/summary") fun summary(@Body dto: UserSummary): String = "${dto.name}<${dto.email}>"
    @Post("/public") fun public(@Body dto: PublicCreateUser): String = "${dto.name} ${dto.age}"
    @Post("/record") fun record(@Body dto: CustomerRecord): String = "${dto.name} ${dto.city}"
    @Post("/shared") fun shared(@Body dto: ShareCombined): String = dto.label
}

@Module(imports = [JacksonJsonModule::class, ValidationModule::class], controllers = [MappedController::class, MappedSearchController::class])
class MappedModule

class MappedTypesTest {
    @Test fun `PartialType makes every property optional and keeps the constraints that still apply`() {
        Testing.createModule<MappedModule> { }.use { m ->
            val s = m.startHttp(io.kest.http.netty.NettyHttpAdapter(0)) { usePipes(ValidationPipe::class) }
            assertEquals("7:Ann:null:null:null", s.patch("/users/7", """{"name":"Ann"}""").expectStatus(200).text,
                "absent properties stay null")
            assertEquals(400, s.patch("/users/7", """{"name":""}""").status, "a present blank name is still refused (Size(min = 1))")
            assertEquals(400, s.patch("/users/7", """{"name":"   "}""").status, "a present name of only spaces is refused, as NotBlank refuses it")
            assertEquals(400, s.patch("/users/7", "{\"name\":\"  \"}").status, "a name of only non-breaking and em spaces is refused too")
            assertEquals(400, s.patch("/users/7", """{"email":"not-an-email"}""").status, "a present invalid email is still refused")
            assertEquals(400, s.patch("/users/7", """{"password":"short"}""").status, "a present short password is still refused")
        }
        assertEquals(setOf("name", "email", "password", "age"), UpdateUser::class.java.declaredFields.map { it.name }.toSet())
    }

    @Test fun `a constraint written on the backing field of the source is kept by the mapped type`() {
        Testing.createModule<MappedModule> { }.use { m ->
            val s = m.startHttp(io.kest.http.netty.NettyHttpAdapter(0)) { usePipes(ValidationPipe::class) }
            assertEquals(400, s.post("/mapped-search/search", """{"q":"   "}""").status, "@field:NotBlank on SearchDto.q is copied to SearchPick")
            assertEquals(201, s.post("/mapped-search/search", """{"q":"hi"}""").status, "a valid value passes")
        }
    }

    @Test fun `PickType keeps the listed properties and no others`() {
        assertEquals(setOf("name", "email"), UserSummary::class.java.declaredFields.map { it.name }.toSet())
        Testing.createModule<MappedModule> { }.use { m ->
            val s = m.startHttp(io.kest.http.netty.NettyHttpAdapter(0)) { usePipes(ValidationPipe::class) }
            assertEquals("Ann<a@b.co>", s.post("/users/summary", """{"name":"Ann","email":"a@b.co","password":"ignored"}""").expectStatus(201).text,
                "an extra field in the body is ignored")
            assertEquals(400, s.post("/users/summary", """{"name":"Ann"}""").status, "a required property that is missing is refused")
        }
    }

    @Test fun `OmitType drops the listed properties`() {
        assertFalse(PublicCreateUser::class.java.declaredFields.any { it.name == "password" })
        Testing.createModule<MappedModule> { }.use { m ->
            val s = m.startHttp(io.kest.http.netty.NettyHttpAdapter(0)) { usePipes(ValidationPipe::class) }
            assertEquals("Ann 3", s.post("/users/public", """{"name":"Ann","email":"a@b.co","age":3}""").expectStatus(201).text)
        }
    }

    @Test fun `IntersectionType has the properties of every source`() {
        assertEquals(setOf("name", "email", "password", "age", "city", "zip"), CustomerRecord::class.java.declaredFields.map { it.name }.toSet())
        Testing.createModule<MappedModule> { }.use { m ->
            val s = m.startHttp(io.kest.http.netty.NettyHttpAdapter(0)) { usePipes(ValidationPipe::class) }
            val body = """{"name":"Ann","email":"a@b.co","password":"long-enough","age":3,"city":"Oslo","zip":"0150"}"""
            assertEquals("Ann Oslo", s.post("/users/record", body).expectStatus(201).text)
            assertTrue(s.post("/users/record", """{"name":"Ann"}""").status == 400, "the sources' required properties stay required")
        }
    }

    @Test fun `IntersectionType keeps the constraints of every source on a property they share`() {
        Testing.createModule<MappedModule> { }.use { m ->
            val s = m.startHttp(io.kest.http.netty.NettyHttpAdapter(0)) { usePipes(ValidationPipe::class) }
            assertEquals(400, s.post("/users/shared", """{"label":"ab"}""").status, "@Size(min = 3) from ShareB still applies")
            assertEquals(400, s.post("/users/shared", """{"label":"   "}""").status, "@NotBlank from ShareA still applies")
            assertEquals("abc", s.post("/users/shared", """{"label":"abc"}""").expectStatus(201).text)
        }
    }
}
