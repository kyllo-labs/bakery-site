package com.kyllobakes.orders.ports

import java.time.LocalDate
import java.util.UUID

/**
 * Owner-alert outbound port (`service-scaffold-plan.md` §3). Real transports
 * (SMTP) are a later milestone behind this same interface.
 */
interface AlertSender {
    /**
     * Notify the owner that a request arrived. Implementations must carry no
     * more PII than reference + needed date (`order-api.md` §7).
     */
    fun orderReceived(reference: UUID, neededDate: LocalDate)
}

/**
 * Default dev adapter (`ALERT_ADAPTER=fake`). Prints a marker to stdout with
 * id + needed date only — never customer PII, and never sends real mail.
 */
class FakeAlertSender : AlertSender {
    override fun orderReceived(reference: UUID, neededDate: LocalDate) {
        println("[fake-alert] order received ref=$reference neededDate=$neededDate — sign in to review (no PII here)")
    }
}
