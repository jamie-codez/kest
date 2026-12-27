package io.kest.http

import kotlin.reflect.KType
import kotlin.test.*

class RouteDefCompatTest {
    @Test fun `the constructor precompiled modules call keeps its JVM signature`() {
        // Generated code from an earlier processor calls this one. A parameter added to it would fail at start-up with NoSuchMethodError.
        val constructor = RouteDef::class.java.getConstructor(
            HttpMethod::class.java, String::class.java, KType::class.java, String::class.java, List::class.java, List::class.java,
            List::class.java, List::class.java, List::class.java, List::class.java, Int::class.javaPrimitiveType, List::class.java,
            String::class.java, Int::class.javaPrimitiveType, Boolean::class.javaPrimitiveType, Function3::class.java,
        )
        assertNotNull(constructor)
    }

    @Test fun `a route is not @Sse unless the constructor that takes sse says so`() {
        assertFalse(RouteDef(HttpMethod.GET, "/plain") { _, _ -> null }.sse)
        assertTrue(RouteDef(HttpMethod.GET, "/events", sse = true) { _, _ -> null }.sse)
    }
}
