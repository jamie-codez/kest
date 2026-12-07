package io.kest.orm

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

@Entity(connection = "reports") data class ReportRow(@Id val id: Long = 0)
@Entity data class PlainRow(@Id val id: Long = 0)

class RepositoryTokensTest {
    @Test fun `the same entity on two connections has two repository keys`() {
        assertNotEquals(repositoryToken(PlainRow::class, "main"), repositoryToken(PlainRow::class, "reports"))
    }

    @Test fun `a blank connection is the entity's own connection`() {
        assertEquals(repositoryToken(ReportRow::class), repositoryToken(ReportRow::class, "reports"))
        assertNotEquals(repositoryToken(ReportRow::class), repositoryToken(ReportRow::class, "main"))
    }

    @Test fun `an entity with no connection keeps the plain key`() {
        assertEquals(repositoryToken(PlainRow::class), repositoryToken(PlainRow::class, ""))
    }
}
