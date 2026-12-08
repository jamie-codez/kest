package io.kest.cqrs

import kotlin.test.*

class AggregateRootTest {
    data class AccountOpened(val owner: String) : IEvent
    data class Deposited(val amount: Int) : IEvent

    class Account : AggregateRoot() {
        var owner: String? = null; private set
        var balance = 0; private set
        fun open(owner: String) { apply(AccountOpened(owner)) }
        fun deposit(amount: Int) { apply(Deposited(amount)) }
        private fun onAccountOpened(e: AccountOpened) { owner = e.owner }
        private fun onDeposited(e: Deposited) { balance += e.amount }
    }

    @Test fun `recorded events are published on commit and then cleared`() {
        val published = ArrayList<IEvent>()
        val account = Account().also { it.bind { e -> published += e } }
        account.open("Ann"); account.deposit(5)
        assertEquals(listOf(AccountOpened("Ann"), Deposited(5)), account.uncommittedEvents)
        assertTrue(published.isEmpty(), "nothing is published before commit")
        account.commit()
        assertEquals(listOf<IEvent>(AccountOpened("Ann"), Deposited(5)), published)
        assertTrue(account.uncommittedEvents.isEmpty(), "commit clears the recorded events")
    }

    @Test fun `apply runs the on-handler of each event`() {
        val account = Account()
        account.open("Ann"); account.deposit(5); account.deposit(7)
        assertEquals("Ann", account.owner)
        assertEquals(12, account.balance)
    }

    @Test fun `history changes state without being recorded or published`() {
        val account = Account().also { it.bind { error("history must not be published") } }
        account.loadFromHistory(listOf(AccountOpened("Bob"), Deposited(3)))
        assertEquals("Bob", account.owner)
        assertEquals(3, account.balance)
        assertTrue(account.uncommittedEvents.isEmpty())
        account.commit()
    }

    @Test fun `commit without a publisher is refused and keeps the events`() {
        val account = Account()
        account.open("Ann")
        assertFailsWith<CqrsException> { account.commit() }
        assertEquals(1, account.uncommittedEvents.size)
    }

    @Test fun `uncommit drops the recorded events without publishing them`() {
        val published = ArrayList<IEvent>()
        val account = Account().also { it.bind { e -> published += e } }
        account.open("Ann")
        account.uncommit()
        account.commit()
        assertTrue(published.isEmpty())
    }

    @Test fun `autoCommit publishes each event as it is applied`() {
        class AutoAccount : AggregateRoot() {
            init { autoCommit = true }
            fun open(owner: String) { apply(AccountOpened(owner)) }
        }
        val published = ArrayList<IEvent>()
        val account = AutoAccount().also { it.bind { e -> published += e } }
        account.open("Ann")
        assertEquals(listOf<IEvent>(AccountOpened("Ann")), published)
        assertTrue(account.uncommittedEvents.isEmpty())
    }
}
