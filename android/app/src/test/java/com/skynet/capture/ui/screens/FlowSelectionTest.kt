package com.skynet.capture.ui.screens

import com.skynet.capture.data.model.FlowRef
import com.skynet.capture.data.model.FlowSummary
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FlowSelectionTest {
    @Test fun selectionIsFrozenAndNeverFallsBackToAllWhenEmpty() {
        val rows = mutableListOf(FlowSummary(id = 1, timestampMs = 111), FlowSummary(id = 2))
        val selected = FlowSelection(rows, rows.take(1), true)
        val empty = FlowSelection(rows, emptyList(), true)
        rows.add(FlowSummary(id = 3))
        assertEquals(listOf(FlowRef(1, 111)), selected.rows(false))
        assertEquals(2, selected.rows(true).size)
        assertTrue(empty.rows(false).isEmpty())
        assertEquals("""[{"id":1,"timestamp_ms":111}]""", Json.encodeToString(selected.rows(false)))
    }
}
