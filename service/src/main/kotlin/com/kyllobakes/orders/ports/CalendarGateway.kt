package com.kyllobakes.orders.ports

import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * A provider-neutral calendar event payload. PII rule (`order-api.md` §6/§7):
 * keep text minimal; never embed more than the owner needs to identify the
 * order. No attendee/invitation fields exist on purpose.
 */
data class CalendarEventSpec(
    val summary: String,
    val start: Instant,
    val end: Instant,
    val description: String,
)

/** Raised when a provider call fails; the sync reconciler retries on it. */
class CalendarProviderException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

/**
 * Google-Calendar outbound port (`service-scaffold-plan.md` §3) with the
 * semantics of `order-api.md` §6: create-once keyed by a stable external key,
 * then update/mark the same tracked event id.
 */
interface CalendarGateway {
    /** Idempotent create: the same [externalKey] always maps to one event id. */
    fun create(externalKey: String, spec: CalendarEventSpec): String

    fun patch(eventId: String, spec: CalendarEventSpec)

    fun markCancelled(eventId: String)
}

/**
 * Default dev adapter (`CALENDAR_ADAPTER=fake`): an in-memory map simulating
 * provider behavior with deterministic fake ids. Supports scripted failures
 * so tests can exercise the option-B pending/failed/retry path without ever
 * touching a real provider.
 */
class FakeCalendarGateway : CalendarGateway {
    private data class FakeEvent(val externalKey: String, var spec: CalendarEventSpec, var cancelled: Boolean)

    private val eventsByExternalKey = ConcurrentHashMap<String, String>()
    private val eventsById = ConcurrentHashMap<String, FakeEvent>()
    private val nextId = AtomicLong(1)

    /** Number of upcoming [n] provider calls that must fail (test hook). */
    @Volatile
    var scriptedFailures: Int = 0

    private fun maybeFail(action: String) {
        if (scriptedFailures > 0) {
            scriptedFailures -= 1
            throw CalendarProviderException("fake provider failure during $action")
        }
    }

    override fun create(externalKey: String, spec: CalendarEventSpec): String {
        maybeFail("create")
        // Idempotent create (port contract above): a repeated key returns the
        // existing id and preserves the stored record — a duplicate create
        // must never reset `cancelled` or overwrite the event spec.
        val candidate = "evt-" + nextId.getAndIncrement()
        val raced = eventsByExternalKey.putIfAbsent(externalKey, candidate)
        if (raced == null) {
            eventsById[candidate] = FakeEvent(externalKey, spec, cancelled = false)
            return candidate
        }
        return raced
    }

    override fun patch(eventId: String, spec: CalendarEventSpec) {
        maybeFail("patch")
        val event = eventsById[eventId] ?: throw CalendarProviderException("unknown event id")
        event.spec = spec
    }

    override fun markCancelled(eventId: String) {
        maybeFail("markCancelled")
        val event = eventsById[eventId] ?: throw CalendarProviderException("unknown event id")
        event.cancelled = true
    }

    /** Test inspection helpers. */
    fun eventCount(): Int = eventsById.size

    fun externalKeyOf(eventId: String): String? = eventsById[eventId]?.externalKey

    fun isCancelled(eventId: String): Boolean? = eventsById[eventId]?.cancelled
}
