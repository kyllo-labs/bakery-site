package com.kyllobakes.orders.domain

/**
 * The transition table from `docs/order-api.md` §5, implemented **exactly**:
 * only the ✅ cells are legal; every other pair (including self-transitions)
 * is refused with 409 by the service layer.
 *
 * Footnotes honored:
 *  - ¹ `new → cancelled` is a silent close with no calendar effect.
 *  - ² `accepted/rescheduled → declined` is NOT legal; declining an accepted
 *    order is modeled as `cancelled`.
 *  - ³ from `rescheduled`, re-entering `accepted` and `cancelled` are legal.
 *    "Or stays `rescheduled`" is read as *no transition* (the table's diagonal
 *    is "—", i.e. not a ✅ edge), so `rescheduled → rescheduled` is refused;
 *    see the M2b report note on this reading.
 */
object StateMachine {

    private val allowedEdges: Map<OrderStatus, Set<OrderStatus>> = mapOf(
        OrderStatus.NEW to setOf(OrderStatus.ACCEPTED, OrderStatus.CANCELLED, OrderStatus.DECLINED),
        OrderStatus.ACCEPTED to setOf(OrderStatus.RESCHEDULED, OrderStatus.CANCELLED),
        OrderStatus.RESCHEDULED to setOf(OrderStatus.ACCEPTED, OrderStatus.CANCELLED),
        OrderStatus.CANCELLED to emptySet(),
        OrderStatus.DECLINED to emptySet(),
    )

    fun isAllowed(from: OrderStatus, to: OrderStatus): Boolean =
        allowedEdges.getValue(from).contains(to)

    /** Targets listed in the 409 body ("names the current state and the allowed targets"). */
    fun allowedTargets(from: OrderStatus): Set<OrderStatus> = allowedEdges.getValue(from)
}
