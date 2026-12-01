package io.kest.cqrs

import kotlin.test.*

class AggregateRootTest {
    data class AccountOpened(val owner: String)

    class Account : AggregateRoot() {
        fun open(owner: String) { apply(AccountOpened(owner)) }
    }

    @Test fun `recorded events are kept until they are committed`() {
        val account = Account()
        account.open("Ann")
        account.open("Bob")
        assertEquals(listOf(AccountOpened("Ann"), AccountOpened("Bob")), account.uncommittedEvents)
        account.commit()
        assertTrue(account.uncommittedEvents.isEmpty(), "commit clears the recorded events")
    }
}
