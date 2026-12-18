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

    @Test fun standardResponseAndProtocolFiltersAreIndependentOfSizeAndError() {
        val sample = listOf(
            FlowSummary(id = 1, status = 0),
            FlowSummary(id = 2, status = 204),
            FlowSummary(id = 3, status = 0, error = "offline"),
            FlowSummary(id = 4, status = 101, protocol = "WSS", resSize = 51201),
            FlowSummary(id = 5, status = 0, protocol = "TCP")
        )
        assertEquals(listOf(1L, 3L), ids("~q", source = sample))
        assertEquals(listOf(2L, 4L), ids("~s", source = sample))
        assertEquals(listOf(3L), ids("~e", source = sample))
        assertEquals(listOf(4L), ids("~s >50k", source = sample))
        assertEquals(listOf(4L), ids("~size >50k", source = sample))
        assertEquals(listOf(4L), ids("~websocket", source = sample))
        assertEquals(listOf(5L), ids("!~http", source = sample))
        assertEquals(listOf(5L), ids("~tcp", source = sample))
    }

    @Test fun urlMimeAndAssetsFollowTheDisplayedHttpFields() {
        val sample = listOf(
            FlowSummary(id = 1, status = 200, requestType = "application/json", responseType = "text/plain; charset=utf-8",
                url = "https://demo.test/items", path = "/items", host = "demo.test"),
            FlowSummary(id = 2, status = 200, contentType = "application/json", path = "/icon.jpg"),
            FlowSummary(id = 3, status = 200, contentType = "video/mp4"),
            FlowSummary(id = 4, status = 200, contentType = "image/png")
        )
        assertEquals(listOf(1L, 2L), ids("~t json", source = sample))
        assertEquals(listOf(1L), ids("~tq JSON", source = sample))
        assertEquals(listOf(2L), ids("~ts json", source = sample))
        assertEquals(listOf(1L), ids("~ts charset", source = sample))
        assertEquals(listOf(4L), ids("~a", source = sample))
        assertEquals(listOf(1L), ids("~dst demo.test:443", source = sample))
        assertEquals(emptyList<Long>(), ids("~u ^/items", source = sample))
        assertEquals(emptyList<Long>(), ids("json", source = sample))
        assertEquals(listOf(1L), ids("/items?", source = sample))
    }

    @Test fun handlesImplicitAndAfterExplicitOperators() {
        assertEquals(listOf(2L), ids("~m GET ~c 500 | ~m POST"))
        assertEquals(listOf(1L, 2L), ids("~m GET & ~c 500 | ~m POST"))
    }

    @Test fun validatesIncompleteExpressionsEvenWhenInverted() {
        for (query in listOf("~m", "~c", "~m ~s", "~u [", "~b [", "~unknown", "!", "()", "(", "~m POST |",
            "~m GET )", "~c abc", "~c 600-500", "~b \"open", "~size bad", "~src a", "~replay")) {
            val plan = FlowFilterEngine.prepare(CaptureFilterState(query = query, invertMatch = true))
            val result = plan.evaluate(rows) { error("unused") }
            check(result.syntaxWarning != null && result.flows.isEmpty()) { query }
        }
    }

    @Test fun contentRegexIsExplicitForStructuredFieldsAndDefaultForTildeOperators() {
        val state = CaptureFilterState(query = "~b app.*e | ~hq \"^x-color: red\"", bodyQuery = "app.*e")
        assertEquals(listOf(true, true, false), FlowFilterEngine.prepare(state).terms.map { it.regex })
        assertEquals(listOf(true, true), FlowFilterEngine.prepare(state.copy(useRegex = true)).terms.map { it.regex })
    }
}
