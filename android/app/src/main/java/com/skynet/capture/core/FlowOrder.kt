package com.skynet.capture.core

import com.skynet.capture.data.model.FlowSummary

enum class OrderField(val label: String, val defaultDescending: Boolean = true) {
    TIME("时间"), DURATION("耗时"), SIZE("总大小"), RESPONSE("响应大小"),
    METHOD("方法", false), URL("URL", false)
}

data class FlowOrder(
    val field: OrderField = OrderField.TIME,
    val descending: Boolean = field.defaultDescending
) {
    fun applyTo(rows: List<FlowSummary>): List<FlowSummary> {
        val byField = when (field) {
            OrderField.TIME -> compareBy<FlowSummary> { it.timestampMs }
            OrderField.DURATION -> compareBy { it.durationMs }
            OrderField.SIZE -> compareBy { it.reqSize + it.resSize }
            OrderField.RESPONSE -> compareBy { it.resSize }
            OrderField.METHOD -> compareBy { it.method }
            OrderField.URL -> compareBy { it.url }
        }.thenBy { it.id }
        return rows.sortedWith(if (descending) byField.reversed() else byField)
    }
}
