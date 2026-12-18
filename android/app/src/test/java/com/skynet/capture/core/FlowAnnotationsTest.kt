package com.skynet.capture.core

import com.skynet.capture.data.model.FlowSummary
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class FlowAnnotationsTest {
    private val marked = FlowSummary(id = 7, timestampMs = 1, marker = ":star:", comment = "Apple")
    private val plain = FlowSummary(id = 9)
    private val rows = listOf(marked, plain)

    @Test fun keepsNotesOnlyOnMatchingRowsAndNeverInSerializedData() {
        val incoming = listOf(plain, FlowSummary(id = 7, timestampMs = 1, status = 200))
        val refreshed = retainAnnotations(rows, incoming)
        assertEquals(marked.copy(status = 200), refreshed[1])
        val reused = listOf(FlowSummary(id = 7, timestampMs = 2))
        assertEquals(reused, retainAnnotations(rows, reused))
        assertEquals(listOf(plain), retainAnnotations(rows, listOf(plain)))
        val encoded = Json.encodeToString(marked)
        assertFalse(encoded.contains("Apple"))
        assertFalse(encoded.contains(":star:"))
    }

    @Test fun annotationsCanBeFilteredAndCombined() {
        val states = listOf(
            CaptureFilterState(query = "~marked"),
            CaptureFilterState(query = "~marker star & ~comment ^app"),
            CaptureFilterState(query = "!~marked", invertMatch = true),
            CaptureFilterState(onlyMarked = true)
        )
        for (state in states) {
            val restored = CaptureFilterState.fromPreset(state.toPreset("test", "marks"))
            assertEquals(state, restored)
            assertEquals(listOf(marked), FlowFilterEngine.prepare(restored).evaluate(rows) { error("unused") }.flows)
        }
    }
}
