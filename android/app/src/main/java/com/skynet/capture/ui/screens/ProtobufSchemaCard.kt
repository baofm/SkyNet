package com.skynet.capture.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.skynet.capture.core.ProtobufSchemaStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun ProtobufSchemaCard() {
    val context = LocalContext.current
    val store = remember { ProtobufSchemaStore.get(context) }
    val catalog by store.catalog.collectAsState()
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<String?>(null) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(store) { store.load() }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) scope.launch {
            busy = true
            try {
                val imported = store.importDocuments(uris)
                result = "导入成功 · " + imported.fileCount + " 个协议文件，" + (imported.schema?.methodCount ?: 0) + " 个接口"
                failed = false
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                result = "导入失败，已保留原协议：" + (e.message ?: "无法读取协议").take(1500)
                failed = true
            } finally {
                busy = false
            }
        }
    }
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Protobuf 协议", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Text(
                "导入 .proto 后，所有应用的 gRPC 请求和响应会按接口自动显示参数名。没有 service 定义的 Protobuf 可在详情中选择消息类型。",
                style = MaterialTheme.typography.bodySmall
            )
            Text(
                "可多选 .proto；包含 import 依赖时建议导入 ZIP，保留协议目录结构。同路径文件会更新，其他协议会保留。",
                style = MaterialTheme.typography.bodySmall
            )
            Text(
                "已加载 " + catalog.fileCount + " 个文件 · " + (catalog.schema?.methodCount ?: 0) + " 个接口 · " +
                    (catalog.schema?.messageNames?.size ?: 0) + " 个消息类型",
                style = MaterialTheme.typography.bodySmall
            )
            (result ?: catalog.error)?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = if (failed || catalog.error != null)
                    MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (busy || !catalog.loaded) LinearProgressIndicator(Modifier.fillMaxWidth())
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { picker.launch(arrayOf("*/*")) }, enabled = !busy && catalog.loaded) {
                    Text("导入 .proto / ZIP")
                }
                TextButton(
                    onClick = {
                        scope.launch {
                            busy = true
                            try { store.clear(); result = null; failed = false } finally { busy = false }
                        }
                    },
                    enabled = !busy && catalog.fileCount > 0
                ) { Text("清除协议") }
            }
        }
    }
}
