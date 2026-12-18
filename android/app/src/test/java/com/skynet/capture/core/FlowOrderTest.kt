package com.skynet.capture.core

import com.skynet.capture.data.model.FlowSummary
import org.junit.Assert.assertEquals
import org.junit.Test

class FlowOrderTest {
    private val rows = listOf(
        FlowSummary(id = 1, timestampMs = 9, durationMs = 80, resSize = 8, method = "POST", url = "b"),
        FlowSummary(id = 2, timestampMs = 4, durationMs = 5, resSize = 3, reqSize = 10, method = "PUT", url = "a"),
        FlowSummary(id = 3, timestampMs = 9, durationMs = 10, resSize = 1, method = "GET", url = "c")
    )

    @Test fun defaultOrdersAndReversalsAreStable() {
        val expected = mapOf(
            OrderField.TIME to listOf(3L, 1L, 2L),
            OrderField.DURATION to listOf(1L, 3L, 2L),
            OrderField.SIZE to listOf(2L, 1L, 3L),
            OrderField.RESPONSE to listOf(1L, 2L, 3L),
            OrderField.METHOD to listOf(3L, 1L, 2L),
            OrderField.URL to listOf(2L, 1L, 3L)
        )
        expected.forEach { (field, ids) ->
            val order = FlowOrder(field)
            assertEquals(ids, order.applyTo(rows).map { it.id })
            assertEquals(ids.reversed(), order.copy(descending = !order.descending).applyTo(rows).map { it.id })
        }
        assertEquals(listOf(1L, 2L, 3L), rows.map { it.id })
    }
}
