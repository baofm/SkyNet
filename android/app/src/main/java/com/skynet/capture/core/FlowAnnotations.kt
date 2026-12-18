package com.skynet.capture.core

import com.skynet.capture.data.model.FlowRef
import com.skynet.capture.data.model.FlowSummary

// The view owns these annotations. Keep only rows still present in this session.
fun retainAnnotations(previous: List<FlowSummary>, incoming: List<FlowSummary>): List<FlowSummary> {
    val annotated = previous.asSequence()
        .filter { it.marker.isNotEmpty() || it.comment.isNotEmpty() }
        .associateBy(::FlowRef)
    if (annotated.isEmpty()) return incoming
    return incoming.map { row ->
        val saved = annotated[FlowRef(row)]
        if (saved == null) row else row.copy(marker = saved.marker, comment = saved.comment)
    }
}
