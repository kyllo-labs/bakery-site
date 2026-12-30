package com.kyllobakes.orders.repo

import com.kyllobakes.orders.domain.CalendarSyncState
import com.kyllobakes.orders.domain.OrderRequest
import com.kyllobakes.orders.domain.OrderStatus
import com.kyllobakes.orders.domain.Uuid7
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

class InMemoryOrderRepositoryTest {

    private fun order(
        createdAt: Instant,
        clientRef: UUID? = UUID.randomUUID(),
        sync: CalendarSyncState = CalendarSyncState.NONE,
        status: OrderStatus = OrderStatus.NEW,
    ) = OrderRequest(
        id = Uuid7.next(createdAt.toEpochMilli()),
        status = status,
        contactName = "Synthetic",
        replyEmail = "s@example.invalid",
        replyPhone = null,
        neededDate = LocalDate.of(2027, 1, 15),
        productSummary = "test",
        flavorPreferences = null,
        designNotes = null,
        clientRef = clientRef,
        calendarEventId = null,
        calendarSyncState = sync,
        createdAt = createdAt,
        updatedAt = createdAt,
        statusChangedAt = null,
    )

    @Test
    fun `list is newest-first with paging and total`() {
        val repo = InMemoryOrderRepository()
        val base = Instant.parse("2026-12-18T08:00:00Z")
        listOf(base, base.plusSeconds(60), base.plusSeconds(120)).forEach {
            assertTrue(repo.insert(order(it)))
        }
        val page = repo.list(null, 0, 2)
        assertEquals(3, page.total)
        assertEquals(2, page.items.size)
        assertEquals(base.plusSeconds(120), page.items[0].createdAt)
        assertEquals(base.plusSeconds(60), page.items[1].createdAt)
        assertEquals(1, repo.list(null, 1, 2).items.size)
    }

    @Test
    fun `duplicate clientRef insert is rejected like the unique index`() {
        val repo = InMemoryOrderRepository()
        val ref = UUID.randomUUID()
        val base = Instant.parse("2026-12-18T08:00:00Z")
        assertTrue(repo.insert(order(base, ref)))
        assertFalse(repo.insert(order(base.plusSeconds(1), ref)))
        assertEquals(1, repo.list(null, 0, 10).total)
    }

    @Test
    fun `null clientRef rows are unlimited like the partial index`() {
        val repo = InMemoryOrderRepository()
        val base = Instant.parse("2026-12-18T08:00:00Z")
        assertTrue(repo.insert(order(base, clientRef = null)))
        assertTrue(repo.insert(order(base.plusSeconds(1), clientRef = null)))
    }

    @Test
    fun `pending scan finds only pending rows`() {
        val repo = InMemoryOrderRepository()
        val base = Instant.parse("2026-12-18T08:00:00Z")
        repo.insert(order(base, sync = CalendarSyncState.PENDING))
        repo.insert(order(base.plusSeconds(1), sync = CalendarSyncState.SYNCED))
        repo.insert(order(base.plusSeconds(2), sync = CalendarSyncState.NONE))
        assertEquals(1, repo.findPendingCalendarSync(10).size)
    }
}
