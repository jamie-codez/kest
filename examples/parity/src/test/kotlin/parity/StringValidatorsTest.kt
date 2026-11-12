package parity

import io.kest.validation.*
import kotlin.test.*

data class ContactForm(
    @field:MinLength(3, message = "Name needs 3+ letters") @field:MaxLength(10) val name: String? = null,
    @Phone val phone: String? = null,
    @IpAddress val ip: String? = null,
    @IpAddress(version = 4, message = "IPv4 only") val ip4: String? = null,
    @IpAddress(version = 6) val ip6: String? = null,
    @Address val address: String? = null,
    @MacAddress val mac: String? = null,
    @Hostname val host: String? = null,
    @Alpha val letters: String? = null,
    @Alphanumeric val code: String? = null,
    @Numeric val pin: String? = null,
    @Slug val slug: String? = null,
    @JsonString val json: String? = null,
    @CountryCode val country: String? = null,
    @CreditCard val card: String? = null,
    @StrongPassword(minLength = 10) val password: String? = null,
    @IsoDate val date: String? = null,
    @Pattern("^[A-Z]{2}-\\d{4}$", message = "Plate looks like KA-1234") val plate: String? = null,
    @Email(message = "That is not an email") val email: String? = null,
)

class StringValidatorsTest {
    private fun bad(p: ContactForm) = Validation.validate(p).associate { it.path to it.message }

    @Test fun `valid values pass and null passes (use NotBlank to require)`() {
        assertEquals(emptyMap(), bad(ContactForm()))
        assertEquals(emptyMap(), bad(ContactForm(name = "Ann", phone = "+254 712 345 678", ip = "10.0.0.1", ip4 = "192.168.1.254", ip6 = "2001:db8::1", address = "12 Kenyatta Avenue, Nairobi", mac = "00:1A:2B:3C:4D:5E",
            host = "api.internal.example.com", letters = "Wanjiru", code = "abc123", pin = "0042", slug = "my-first-post", json = """{"a":[1,2]}""", country = "KE", card = "4111 1111 1111 1111",
            password = "Sup3r-secret!", date = "2026-11-12", plate = "KA-1234", email = "a@b.co")))
    }

    @Test fun `each validator rejects what it should, with its own message when given`() {
        val v = bad(ContactForm(name = "Al", phone = "12345", ip = "300.1.1.1", ip4 = "::1", ip6 = "1.2.3.4", address = "Nairobi", mac = "00:1A:2B", host = "bad_host!", letters = "abc1", code = "ab-c", pin = "12a",
            slug = "Bad Slug", json = "{oops", country = "ZZ", card = "4111 1111 1111 1112", password = "short1!", date = "12/11/2026", plate = "ka-1234", email = "nope"))
        assertEquals(setOf("name", "phone", "ip", "ip4", "ip6", "address", "mac", "host", "letters", "code", "pin", "slug", "json", "country", "card", "password", "date", "plate", "email"), v.keys, "$v")
        assertEquals("Name needs 3+ letters", v["name"]); assertEquals("IPv4 only", v["ip4"]); assertEquals("Plate looks like KA-1234", v["plate"]); assertEquals("That is not an email", v["email"])
        assertContains(v["phone"]!!, "phone number"); assertContains(v["password"]!!, "at least 10 characters")
        assertTrue(bad(ContactForm(name = "x".repeat(11))).containsKey("name"), "max length")
        assertTrue(bad(ContactForm(phone = "+1 (415) 555-2671")).isEmpty(), "punctuation is allowed in a phone number")
        assertTrue(bad(ContactForm(address = "Nairobi Street")).isNotEmpty(), "an address needs a number by default")
    }
}
