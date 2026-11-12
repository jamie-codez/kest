import io.kest.http.*
import io.kest.validation.*
import java.math.BigDecimal

// Test model + hand-written validators (what the processor would generate), in the default package.
open class BaseDto(val id: String?)
class Address(val city: String, val zip: String?)
class Order(
    id: String?, val email: String, val qty: Int, val tags: List<String>?, val status: String,
    val address: Address, val lines: List<Address>, val note: String?,
) : BaseDto(id)
class Plain(val x: Int)

object BaseDto_Validator : ClassValidator {
    override fun validate(target: Any, prefix: String, out: MutableList<Violation>) {
        val t = target as BaseDto
        Constraints.notBlank(t.id, prefix + "id", "", out)
    }
}
object Address_Validator : ClassValidator {
    override fun validate(target: Any, prefix: String, out: MutableList<Violation>) {
        val t = target as Address
        Constraints.notBlank(t.city, prefix + "city", "", out)
        Constraints.pattern(t.zip, prefix + "zip", "", out, "\\d{5}")
    }
}
object Order_Validator : ClassValidator {
    override fun validate(target: Any, prefix: String, out: MutableList<Violation>) {
        val t = target as Order
        Constraints.email(t.email, prefix + "email", "", out)
        Constraints.min(t.qty, prefix + "qty", "", out, 1L)
        Constraints.max(t.qty, prefix + "qty", "", out, 10L)
        Constraints.size(t.tags, prefix + "tags", "", out, 1, 3)
        Constraints.oneOf(t.status, prefix + "status", "", out, listOf("NEW", "PAID"))
        Constraints.nested(t.address, prefix + "address", out)
        Constraints.nested(t.lines, prefix + "lines", out)
        Constraints.size(t.note, prefix + "note", "note is too long", out, 0, 5)
    }
}

fun order(
    id: String? = "o1", email: String = "a@b.co", qty: Int = 2, tags: List<String>? = listOf("x"), status: String = "NEW",
    address: Address = Address("Nairobi", "00100"), lines: List<Address> = emptyList(), note: String? = null,
) = Order(id, email, qty, tags, status, address, lines, note)

fun msgs(o: Any) = Validation.validate(o).map { it.message }

fun vcheck(name: String, ok: Boolean, detail: String = "") {
    println((if (ok) "PASS " else "FAIL ") + name + (if (!ok && detail.isNotEmpty()) "   -> $detail" else ""))
    if (!ok) System.exit(1)
}

fun main() {
    vcheck("valid object has no violations", msgs(order()).isEmpty(), msgs(order()).toString())
    vcheck("@Email", msgs(order(email = "nope")) == listOf("email must be an email"), msgs(order(email = "nope")).toString())
    vcheck("@Min", msgs(order(qty = 0)) == listOf("qty must not be less than 1"))
    vcheck("@Max", msgs(order(qty = 11)) == listOf("qty must not be greater than 10"))
    vcheck("@Size on collection (between)", msgs(order(tags = emptyList())) == listOf("tags must contain between 1 and 3 elements"), msgs(order(tags = emptyList())).toString())
    vcheck("nullable skips constraints", msgs(order(tags = null)).isEmpty())
    vcheck("@OneOf", msgs(order(status = "X")) == listOf("status must be one of the following values: NEW, PAID"))
    vcheck("@Valid nested object path", msgs(order(address = Address("", "00100"))) == listOf("address.city should not be empty"), msgs(order(address = Address("", "00100"))).toString())
    vcheck("@Valid collection index path + @Pattern", msgs(order(lines = listOf(Address("A", "12345"), Address("B", "abc")))) == listOf("lines[1].zip must match \\d{5} regular expression"), msgs(order(lines = listOf(Address("A", "12345"), Address("B", "abc")))).toString())
    vcheck("superclass constraints apply", msgs(order(id = " ")) == listOf("id should not be empty"), msgs(order(id = " ")).toString())
    vcheck("custom message wins", msgs(order(note = "too long note")) == listOf("note is too long"))
    vcheck("several violations are all reported", msgs(order(email = "x", qty = 99, status = "Z")).size == 3)
    vcheck("classes without constraints are valid", msgs(Plain(1)).isEmpty() && msgs("a string").isEmpty() && msgs(listOf(1, 2)).isEmpty())

    fun one(f: (MutableList<Violation>) -> Unit): String? = ArrayList<Violation>().also(f).firstOrNull()?.message
    vcheck("positive family on BigDecimal/Double/Int",
        one { Constraints.positive(BigDecimal("0.5"), "p", "", it) } == null &&
        one { Constraints.positive(0, "p", "", it) } == "p must be a positive number" &&
        one { Constraints.positiveOrZero(-1.5, "p", "", it) } == "p must not be a negative number" &&
        one { Constraints.negative(1, "p", "", it) } == "p must be a negative number" &&
        one { Constraints.negativeOrZero(1L, "p", "", it) } == "p must not be a positive number")
    vcheck("numeric constraint on a non-number is a violation, not a crash", one { Constraints.min("abc", "p", "", it, 1) } == "p must be a number")
    vcheck("@Url", one { Constraints.url("https://kest.io/docs", "u", "", it) } == null && one { Constraints.url("not a url", "u", "", it) } == "u must be a URL address" && one { Constraints.url("javascript:alert(1)", "u", "", it) } != null)
    vcheck("@Uuid", one { Constraints.uuid(java.util.UUID.randomUUID().toString(), "i", "", it) } == null && one { Constraints.uuid("123", "i", "", it) } == "i must be a UUID")
    vcheck("@NotEmpty on string/list/null", one { Constraints.notEmpty("", "n", "", it) } != null && one { Constraints.notEmpty(emptyList<Int>(), "n", "", it) } != null && one { Constraints.notEmpty(null, "n", "", it) } != null && one { Constraints.notEmpty(listOf(1), "n", "", it) } == null)
    vcheck("@Size on strings", one { Constraints.size("abc", "s", "", it, 8, 72) } == "s must be between 8 and 72 characters long" && one { Constraints.size("abc", "s", "", it, 8, Int.MAX_VALUE) } == "s must be longer than or equal to 8 characters")

    val pipe = ValidationPipe()
    val bodyMeta = ArgumentMetadata(ParamKind.BODY, "body", kotlin.reflect.typeOf<Order>())
    vcheck("pipe passes valid bodies through", pipe.transform(order(), bodyMeta) is Order)
    val thrown = runCatching { pipe.transform(order(email = "x", qty = 0), bodyMeta) }.exceptionOrNull()
    vcheck("pipe throws ValidationException (400, all messages in details)",
        thrown is ValidationException && thrown.status == 400 && thrown.details.size == 2, thrown.toString())
    vcheck("pipe ignores non-body arguments", pipe.transform(order(email = "x"), ArgumentMetadata(ParamKind.QUERY, "q", kotlin.reflect.typeOf<Order>())) is Order)
    vcheck("pipe validates each element of a body array",
        (runCatching { pipe.transform(listOf(order(), order(email = "bad")), bodyMeta) }.exceptionOrNull() as? ValidationException)?.violations?.single()?.path == "[1].email")
    vcheck("stopAtFirstError reports one", (runCatching { ValidationPipe(true).transform(order(email = "x", qty = 0), bodyMeta) }.exceptionOrNull() as? ValidationException)?.violations?.size == 1)
    vcheck("HttpStatus enum", HttpStatus.NOT_FOUND.code == 404 && HttpStatus.fromCode(429) == HttpStatus.TOO_MANY_REQUESTS && reasonPhrase(201) == "Created")
}
