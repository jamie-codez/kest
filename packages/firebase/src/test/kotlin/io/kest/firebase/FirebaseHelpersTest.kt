package io.kest.firebase

import com.google.cloud.firestore.FirestoreOptions
import com.google.cloud.NoCredentials
import java.time.Instant
import java.time.ZoneId
import kotlin.test.*

class FirebaseHelpersTest {
    @Test fun `a Bearer header yields its token`() {
        assertEquals("abc.def.ghi", bearerToken("Bearer abc.def.ghi"))
        assertEquals("abc", bearerToken("bearer   abc  "))
    }

    @Test fun `anything else yields no token`() {
        assertNull(bearerToken(null))
        assertNull(bearerToken("Basic dXNlcjpwYXNz"))
        assertNull(bearerToken("Bearer    "))
        assertNull(bearerToken(""))
    }

    @Test fun `roles come from the roles claim and nothing else`() {
        assertEquals(listOf("admin", "user"), rolesFrom(mapOf("roles" to listOf("admin", "user"))))
        assertNull(rolesFrom(mapOf("email" to "a@b.c")))
        assertNull(rolesFrom(mapOf("roles" to "admin")))
        assertNull(rolesFrom(null))
    }

    @Test fun `a public object's URL encodes each path segment but keeps the slashes`() {
        assertEquals(
            "https://storage.googleapis.com/shop-assets/products/red%20shirt%20%282%29.png",
            publicUrl("shop-assets", "products/red shirt (2).png"),
        )
        assertEquals("https://storage.googleapis.com/b/a%2Bb/c.txt", publicUrl("b", "a+b/c.txt"))
    }

    @Test fun `a message with no target is rejected`() {
        val error = assertFailsWith<IllegalArgumentException> { FcmMessage(notification = FcmNotification(title = "hi")).toMessage() }
        assertTrue("exactly one" in error.message!!)
    }

    @Test fun `a message with two targets is rejected`() {
        assertFailsWith<IllegalArgumentException> { FcmMessage(token = "t", topic = "news").toMessage() }
    }

    @Test fun `a message with one target and every optional part builds`() {
        val message = FcmMessage(
            token = "device-token",
            notification = FcmNotification(title = "Order shipped", body = "Your parcel left the depot", imageUrl = "https://example.com/i.png"),
            data = mapOf("orderId" to "42"),
            android = FcmAndroid(priority = FcmPriority.HIGH, channelId = "orders", sound = "chime", color = "#00aa00"),
            apns = FcmApns(sound = "default", badge = 1),
        ).toMessage()
        assertNotNull(message)
    }

    @Test fun `a topic message builds`() {
        assertNotNull(FcmMessage(topic = "news", data = mapOf("k" to "v")).toMessage())
    }

    @Test fun `a query with every kind of clause builds without a database round trip`() {
        val firestore = FirestoreOptions.newBuilder().setProjectId("kest-test").setCredentials(NoCredentials.getInstance()).build().service
        val query = FirestoreQuery(
            where = listOf(
                FirestoreWhere("active", FirestoreOp.EQUAL, true),
                FirestoreWhere("age", FirestoreOp.GREATER_THAN_OR_EQUAL, 18),
                FirestoreWhere("tags", FirestoreOp.ARRAY_CONTAINS, "vip"),
                FirestoreWhere("country", FirestoreOp.IN, listOf("GB", "NG")),
            ),
            orderBy = listOf(FirestoreOrder("createdAt", descending = true)),
            limit = 20,
            offset = 40,
        )
        assertNotNull(firestore.collection("users").applyQuery(query))
    }
}
