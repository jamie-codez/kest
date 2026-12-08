package io.kest.cqrs

import kotlin.test.*

class StreamTest {
    @Test fun `values pass through the operators in order`() {
        val (stream, push) = Stream.source<Int>()
        val seen = ArrayList<Int>()
        stream.filter { it % 2 == 0 }.map { it * 10 }.subscribe { seen += it }
        listOf(1, 2, 3, 4).forEach(push)
        assertEquals(listOf(20, 40), seen)
    }

    @Test fun `an exception in an operator fails the stream instead of vanishing`() {
        val (stream, push) = Stream.source<Int>()
        val seen = ArrayList<Int>()
        val failures = ArrayList<Throwable>()
        stream.map { if (it == 2) error("bad $it") else it }.connect(onValue = { seen += it }, onError = { failures += it })
        push(1); push(2); push(3)
        assertEquals(listOf(1), seen, "after the failure the subscription ignores later values")
        assertEquals(listOf("bad 2"), failures.map { it.message })
    }

    @Test fun `an exception in a subscriber reaches the error handler`() {
        val (stream, push) = Stream.source<Int>()
        val failures = ArrayList<Throwable>()
        stream.connect(onValue = { error("subscriber") }, onError = { failures += it })
        push(1)
        assertEquals("subscriber", failures.single().message)
    }
}
