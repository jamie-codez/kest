// Mimics exactly what ValidationContributor emits.
@file:Suppress("ClassName")
package example.users

import io.kest.validation.ClassValidator
import io.kest.validation.Constraints
import io.kest.validation.Violation

object CreateUserDto_Validator : ClassValidator {
    override fun validate(target: Any, prefix: String, out: MutableList<Violation>) {
        val t = target as example.users.CreateUserDto
        Constraints.notBlank(t.email, prefix + "email", "", out)
        Constraints.email(t.email, prefix + "email", "", out)
        Constraints.size(t.password, prefix + "password", "", out, 8, 72)
    }
}
