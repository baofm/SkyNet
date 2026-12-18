package com.skynet.capture.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.skynet.capture.data.model.FlowRef
import com.skynet.capture.data.model.FlowSummary

internal enum class FlowAction { Delete, Export }

internal class FlowSelection(all: List<FlowSummary>, shown: List<FlowSummary>, val filtered: Boolean) {
    val allRows = all.map(::FlowRef)
    val shownRows = if (filtered) shown.map(::FlowRef) else allRows

    fun rows(includeHidden: Boolean) = if (includeHidden) allRows else shownRows
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FlowActionSheet(
    action: FlowAction,
    selection: FlowSelection,
    onDismiss: () -> Unit,
    onConfirm: (List<FlowRef>, Boolean) -> Unit
) {
    var includeHidden by remember { mutableStateOf(false) }
    var redact by remember { mutableStateOf(true) }
    val rows = selection.rows(includeHidden)
    val deleting = action == FlowAction.Delete
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(start = 20.dp, end = 20.dp, bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(if (deleting) "删除记录" else "导出 HAR", style = MaterialTheme.typography.titleLarge)
            if (selection.filtered) {
                Column(Modifier.selectableGroup()) {
                    for (all in listOf(false, true)) {
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 52.dp)
                                .selectable(all == includeHidden, role = Role.RadioButton, onClick = { includeHidden = all }),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            RadioButton(selected = all == includeHidden, onClick = null)
                            Text(if (all) "全部记录" else "当前筛选结果", Modifier.weight(1f))
                            Text("${selection.rows(all).size} 条")
                        }
                    }
                }
            } else {
                Text("全部记录 · ${rows.size} 条")
            }
            if (!deleting) {
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 52.dp)
                        .toggleable(redact, role = Role.Switch, onValueChange = { redact = it }),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("遮罩敏感请求头和查询参数", Modifier.weight(1f))
                    Switch(checked = redact, onCheckedChange = null)
                }
            }
            Text(
                when {
                    rows.isEmpty() -> "没有符合条件的记录"
                    deleting -> "删除后无法恢复。新到的记录会保留。"
                    redact -> "文件将保存到下载目录。正文仍可能含有隐私信息，分享前请检查。"
                    else -> "完整文件可能包含敏感信息，将保存到下载目录。请谨慎分享。"
                },
                style = MaterialTheme.typography.bodySmall,
                color = if (deleting || !redact) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) { Text("取消") }
                Button(
                    enabled = rows.isNotEmpty(),
                    onClick = { onConfirm(rows, redact) },
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                    colors = if (deleting) ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    ) else ButtonDefaults.buttonColors()
                ) {
                    Text(if (deleting) "确认删除 ${rows.size} 条" else "导出 ${rows.size} 条")
                }
            }
        }
    }
}
