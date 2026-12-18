package com.skynet.capture.core

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FilterPresetTest {
    @Test fun restoresAppsAndOtherConditionsAfterSerialization() {
        val state = CaptureFilterState(
            selectedAppUids = setOf(10008, 10002), query = "~m POST",
            methods = setOf("POST"), statusGroups = setOf("2xx"),
            bodyQuery = "fruit", focusHosts = setOf("example.org")
        )
        val encoded = Json.encodeToString(state.toPreset("1", "demo"))
        val restored = CaptureFilterState.fromPreset(Json.decodeFromString(encoded))
        assertEquals(state, restored)
    }

    @Test fun oldPresetsHaveNoAppRestriction() {
        val old = Json.decodeFromString<FilterPreset>("""{"id":"1","name":"old","query":"~s >50k"}""")
        assertTrue(CaptureFilterState.fromPreset(old).selectedAppUids.isEmpty())
    }
}
