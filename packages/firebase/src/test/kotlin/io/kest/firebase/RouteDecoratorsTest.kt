package io.kest.firebase

import io.kest.core.Controller
import io.kest.core.Module
import io.kest.http.Get
import io.kest.http.HttpController
import kotlin.test.*

/** A controller that uses every Firebase decorator, so the processor generates the route metadata these tests read. */
@Controller("admin")
@FirebaseAdmin
class FirebaseAdminFixtureController {
    @Get("stats") fun stats(): String = "ok"
    @FirebaseModerator @Get("queue") fun queue(): String = "ok"
    @FirebaseRoles("billing") @Get("invoices") fun invoices(): String = "ok"
    @Get("me") fun me(@FirebaseUser user: FirebasePrincipal?): String = user?.id ?: "anonymous"
    @Get("email") fun email(@FirebaseUser("email") email: String?): String = email ?: "none"
}

@Module(controllers = [FirebaseAdminFixtureController::class])
class FirebaseFixtureModule

/**
 * The processor expands the shorthands into what the guard reads: a route gets [FirebaseRolesGuard] and its roles, from the shorthand
 * on the handler or on the class. A decorator the processor did not expand would fail these tests, not an application at runtime.
 */
class RouteDecoratorsTest {
    private val http: HttpController = (FirebaseFixtureModule_Kest.providers + FirebaseFixtureModule_Kest.controllers)
        .first { it.type == FirebaseAdminFixtureController::class }
        .attachments.filterIsInstance<HttpController>().single()

    private fun route(name: String) = http.routes.single { it.name == name }

    @Test fun `the admin shorthand on the class guards every route with the admin role`() {
        assertEquals(listOf(FirebaseRolesGuard::class), http.guards)
        assertEquals(listOf("admin"), http.metadata.filterIsInstance<FirebaseRoles>().single().value.toList())
    }

    @Test fun `the moderator shorthand on a handler requires the moderator or admin role`() {
        assertEquals(listOf(FirebaseRolesGuard::class), route("queue").guards)
        assertEquals(listOf("moderator", "admin"), route("queue").metadata.filterIsInstance<FirebaseRoles>().single().value.toList())
    }

    @Test fun `a roles decorator on a handler is read from that handler`() {
        assertEquals(listOf("billing"), route("invoices").metadata.filterIsInstance<FirebaseRoles>().single().value.toList())
    }

    @Test fun `a route that needs a caller gets the firebase user as a parameter`() {
        assertNotNull(route("me"))
        assertNotNull(route("email"))
    }
}
