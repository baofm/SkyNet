package com.skynet.capture.core

import com.skynet.capture.data.model.FlowSummary
import org.junit.Assert.assertEquals
import org.junit.Test

class FlowFilterEngineTest {
    private val rows = listOf(
        FlowSummary(id = 1, method = "POST", status = 200),
        FlowSummary(id = 2, method = "GET", status = 500),
        FlowSummary(id = 3, method = "GET", status = 200),
        FlowSummary(id = 4, method = "GET", status = 200)
    )
    private val hits = mapOf(
        "body:apple" to setOf(1L, 3L),
        "body:banana" to setOf(2L, 3L),
        "request_header:red" to setOf(1L, 4L),
        "response_body:banana" to setOf(2L, 3L)
    )

    private fun ids(
        query: String, invert: Boolean = false, body: String = "", source: List<FlowSummary> = rows
    ): List<Long> {
        val plan = FlowFilterEngine.prepare(CaptureFilterState(query = query, invertMatch = invert, bodyQuery = body))
        val snapshot = source.map { row ->
            row.copy(matches = plan.terms.indices.filter { index ->
                val term = plan.terms[index]
                row.id in hits.getValue(term.field + ":" + term.pattern)
            }.toSet())
        }
        return plan.evaluate(snapshot) { AppDisplayInfo(it, "example", "Demo", null, false) }
            .flows.map { it.id }
    }

    @Test fun keepsNegationAndDisjunctionAcrossContentAndSummaryFields() {
        assertEquals(listOf(2L, 4L), ids("!~b apple"))
        assertEquals(listOf(2L, 4L), ids("~b apple", invert = true))
        assertEquals(listOf(1L, 2L, 3L), ids("~b apple | ~c 500"))
        assertEquals(listOf(1L, 2L, 3L, 4L), ids("~hq red | ~bs banana"))
        assertEquals(listOf(1L), ids("~m POST & (~b apple | ~hq red)"))
        assertEquals(listOf(2L, 3L), ids("-reqheader:red"))
    }

    @Test fun repeatedAndStructuredClausesRemainIndependent() {
        assertEquals(listOf(3L), ids("~b apple ~b banana"))
        assertEquals(listOf(1L, 2L, 3L), ids("~b apple | ~b banana"))
        assertEquals(listOf(3L), ids("body:banana", body = "apple"))
        assertEquals(listOf(2L, 4L), ids("", invert = true, body = "apple"))
        assertEquals(1, FlowFilterEngine.prepare(CaptureFilterState(query = "~b apple | ~b apple")).terms.size)
    }

    @Test fun appliesLocalFiltersToEntireSnapshot() {
        val many = (2000L downTo 1L).map { FlowSummary(id = it, method = if (it == 1L) "POST" else "GET") }
        assertEquals(listOf(1L), ids("~m POST", source = many))
    }
}
