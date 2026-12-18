package com.skynet.capture.core

import com.skynet.capture.data.model.FlowRef
import com.skynet.capture.data.model.FlowSummary
import kotlinx.serialization.Serializable
import java.util.concurrent.ConcurrentHashMap

@Serializable
data class FlowAnnotation(
    val id: Long,
    val timestampMs: Long,
    val marker: String = "",
    val comment: String = ""
)

/**
 * Shared in-process session annotation store so Android UI, Remote Web console,
 * and MCP clients stay in sync on markers and comments for the active capture session.
 */
object FlowAnnotationStore {
    private val map = ConcurrentHashMap<FlowRef, Pair<String, String>>()

    fun get(ref: FlowRef): Pair<String, String>? = map[ref]

    fun set(ref: FlowRef, marker: String, comment: String) {
        val m = marker.trim()
        val c = comment.trim()
        if (m.isEmpty() && c.isEmpty()) {
            map.remove(ref)
        } else {
            map[ref] = m to c
        }
    }

    fun applyTo(flows: List<FlowSummary>): List<FlowSummary> {
        if (map.isEmpty()) return flows
        return flows.map { row ->
            val saved = map[FlowRef(row)] ?: return@map row
            row.copy(marker = saved.first, comment = saved.second)
        }
    }

    fun pruneTo(present: List<FlowSummary>) {
        if (map.isEmpty()) return
        val live = present.map(::FlowRef).toSet()
        map.keys.removeIf { it !in live }
    }

    fun clear() {
        map.clear()
    }

    fun snapshot(): List<FlowAnnotation> = map.entries.map { (ref, pair) ->
        FlowAnnotation(ref.id, ref.timestamp, pair.first, pair.second)
    }.sortedByDescending { it.timestampMs }
}

// Keep only rows still present in this session, merging with shared FlowAnnotationStore.
fun retainAnnotations(previous: List<FlowSummary>, incoming: List<FlowSummary>): List<FlowSummary> {
    val annotated = previous.asSequence()
        .filter { it.marker.isNotEmpty() || it.comment.isNotEmpty() }
        .associateBy(::FlowRef)
    FlowAnnotationStore.pruneTo(incoming)
    return incoming.map { row ->
        val ref = FlowRef(row)
        val shared = FlowAnnotationStore.get(ref)
        if (shared != null) {
            row.copy(marker = shared.first, comment = shared.second)
        } else {
            val saved = annotated[ref]
            if (saved == null) row else row.copy(marker = saved.marker, comment = saved.comment)
        }
    }
}
