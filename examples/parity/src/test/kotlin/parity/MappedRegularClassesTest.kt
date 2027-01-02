package parity

import io.kest.core.MappedKind
import io.kest.core.MappedType
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

// A regular class source: constructor properties and body properties are copied; a computed property and a private one are not.
class RegularAccount(val id: String, var email: String?) {
    val nickname: String = "guest"
    var score: Int = 0
    private val secret: String = "hidden"
    val label: String get() = "$id:$email"
}

@MappedType(MappedKind.PARTIAL, of = [RegularAccount::class], name = "RegularAccountPatch")
interface RegularAccountPatchSpec

@MappedType(MappedKind.PICK, of = [RegularAccount::class], name = "RegularAccountView", fields = ["id", "nickname"])
interface RegularAccountViewSpec

class MappedRegularClassesTest {
    private fun Class<*>.hasCopy() = methods.any { it.name == "copy" }
    private fun Class<*>.hasField(name: String) = declaredFields.any { it.name == name }

    @Test fun `a regular class source copies constructor and body properties and gives a regular class`() {
        val patch = RegularAccountPatch(nickname = "neo", score = 7)
        assertEquals("neo", patch.nickname)
        assertEquals(7, patch.score)
        assertEquals(null, patch.id, "a partial leaves an absent property null")
        assertFalse(RegularAccountPatch::class.java.hasCopy(), "a regular class source gives a regular class, not a data class")
        assertTrue(RegularAccountPatch::class.java.hasField("nickname"), "the body property is copied")
        assertFalse(RegularAccountPatch::class.java.hasField("secret"), "a private body property is not copied")
        assertFalse(RegularAccountPatch::class.java.hasField("label"), "a computed property is not copied")
    }

    @Test fun `a PICK of a regular class keeps the picked body property`() {
        val view = RegularAccountView(id = "a1", nickname = "neo")
        assertEquals("neo", view.nickname)
        assertFalse(RegularAccountView::class.java.hasCopy())
        assertFalse(RegularAccountView::class.java.hasField("score"), "only the picked properties are kept")
    }

    @Test fun `a data class source still gives a data class`() {
        assertTrue(UpdateUser::class.java.hasCopy(), "the generated class from a data class source is a data class")
    }
}
