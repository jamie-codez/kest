package io.kest.microservices.mqtt

import kotlin.test.*

class MqttContextTest {
    @Test fun `the context names the topic, quality of service and retain flag of the message`() {
        val context = MqttContext("sensors/kitchen/temp", 1, retained = true)
        assertEquals("sensors/kitchen/temp", context.topic)
        assertEquals(1, context.qos)
        assertTrue(context.retained)
    }
}
