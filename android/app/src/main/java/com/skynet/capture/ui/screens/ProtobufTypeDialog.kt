package com.skynet.capture.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.skynet.capture.core.ProtobufSchema

@Composable
internal fun ProtobufTypeDialog(
    schema: ProtobufSchema?,
    selected: String?,
    onSelect: (String?) -> Unit,
    onDismiss: () -> Unit
) {
    var search by remember { mutableStateOf("") }
    val names = remember(schema, search) { schema?.messageNames.orEmpty().filter { it.contains(search, true) } }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("选择 Protobuf 消息类型") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("选择会保存到当前接口的请求或响应。", style = MaterialTheme.typography.bodySmall)
                if (schema == null) Text("请先在「工具与设置 → Protobuf 协议」中导入 .proto 或 ZIP。")
                else {
                    OutlinedTextField(
                        value = search, onValueChange = { search = it },
                        label = { Text("搜索完整消息名") }, singleLine = true
                    )
                    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 360.dp)) {
                        items(names, key = { it }) { name ->
                            TextButton(onClick = { onSelect(name) }, modifier = Modifier.fillMaxWidth()) {
                                Text((if (name == selected) "✓ " else "") + name)
                            }
                        }
                        if (names.isEmpty()) item { Text("没有匹配的消息类型") }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { onSelect(null) }) { Text("自动匹配") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("关闭") } }
    )
}
