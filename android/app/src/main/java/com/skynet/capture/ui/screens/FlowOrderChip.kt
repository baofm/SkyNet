package com.skynet.capture.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.skynet.capture.core.FlowOrder
import com.skynet.capture.core.OrderField

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FlowOrderChip(order: FlowOrder, onChange: (FlowOrder) -> Unit) {
    var editing by remember { mutableStateOf<FlowOrder?>(null) }
    val direction = if (order.descending) "降序" else "升序"
    FilterChip(
        selected = order != FlowOrder(),
        onClick = { editing = order },
        modifier = Modifier.semantics { contentDescription = "排序，${order.field.label}$direction" },
        label = { Text(order.field.label + if (order.descending) " ↓" else " ↑") }
    )
    val draft = editing ?: return
    ModalBottomSheet(
        onDismissRequest = { editing = null },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(start = 20.dp, end = 20.dp, bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text("列表排序", style = MaterialTheme.typography.titleLarge)
            OrderField.entries.chunked(3).forEach { fields ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    fields.forEach { field ->
                        FilterChip(
                            selected = draft.field == field,
                            onClick = { if (draft.field != field) editing = FlowOrder(field) },
                            label = { Text(field.label) },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
            Text("排列方向", style = MaterialTheme.typography.titleSmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (descending in listOf(false, true)) {
                    FilterChip(
                        selected = draft.descending == descending,
                        onClick = { editing = draft.copy(descending = descending) },
                        label = { Text(if (descending) "↓ 降序" else "↑ 升序") },
                        modifier = Modifier.weight(1f)
                    )
                }
            }
            Button(
                onClick = { editing = null; onChange(draft) },
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
            ) { Text("应用排序") }
        }
    }
}
