package io.kest.firebase

import java.time.Instant
import java.time.ZoneId
import kotlin.test.*

class FirebaseUsersTest {
    private val zone = ZoneId.of("UTC")
    private val now = Instant.parse("2026-12-02T12:00:00Z")
    private fun at(iso: String) = Instant.parse(iso).toEpochMilli()

    @Test fun `stats count active, disabled and verified accounts`() {
        val stats = userStats(
            listOf(
                AccountSummary(disabled = false, emailVerified = true, createdAtMillis = null),
                AccountSummary(disabled = true, emailVerified = false, createdAtMillis = null),
                AccountSummary(disabled = false, emailVerified = false, createdAtMillis = null),
            ),
            now, zone,
        )
        assertEquals(3, stats.totalUsers)
        assertEquals(2, stats.activeUsers)
        assertEquals(1, stats.disabledUsers)
        assertEquals(1, stats.emailVerifiedUsers)
    }

    @Test fun `new accounts are counted in the day, week and month windows`() {
        val accounts = listOf(
            AccountSummary(false, false, at("2026-12-02T01:00:00Z")),   // today
            AccountSummary(false, false, at("2026-11-28T09:00:00Z")),   // within 7 days, within 30
            AccountSummary(false, false, at("2026-11-20T09:00:00Z")),   // within 30 only
            AccountSummary(false, false, at("2026-09-01T09:00:00Z")),   // older than 30 days
        )
        val stats = userStats(accounts, now, zone)
        assertEquals(1, stats.newUsersToday)
        assertEquals(2, stats.newUsersThisWeek)
        assertEquals(3, stats.newUsersThisMonth)
    }

    @Test fun `the day starts at midnight in the given zone, not in UTC`() {
        val tokyo = ZoneId.of("Asia/Tokyo")
        // 2026-12-02 01:00 in Tokyo is 2026-12-01 16:00 UTC: "today" in Tokyo began at 2026-12-01 15:00 UTC.
        val stats = userStats(listOf(AccountSummary(false, false, at("2026-12-01T16:00:00Z"))), Instant.parse("2026-12-01T16:30:00Z").plusSeconds(0), tokyo)
        assertEquals(1, stats.newUsersToday)
    }

    @Test fun `the roles claim is read in order and a missing one is null`() {
        assertEquals(listOf("admin"), rolesFrom(mapOf("roles" to listOf("admin"))))
        assertNull(rolesFrom(emptyMap()))
    }
}
