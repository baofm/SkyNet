package com.skynet.capture.ui.screens

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.skynet.capture.core.AppDisplayInfo
import com.skynet.capture.core.AppInfoCache
import com.skynet.capture.ui.SkyNetUiState
import com.skynet.capture.ui.theme.SkyNetIcons

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppFilterScreen(
    state: SkyNetUiState,
    appInfoCache: AppInfoCache,
    onModeChange: (String) -> Unit,
    onSearchChange: (String) -> Unit,
    onShowSystemAppsChange: (Boolean) -> Unit,
    onToggleUid: (Int) -> Unit,
    onClearSelected: () -> Unit
) {
    val filteredApps = remember(state.installedApps, state.appSearchQuery, state.selectedUids) {
        val q = state.appSearchQuery.trim().lowercase()
        val list = if (q.isEmpty()) {
            state.installedApps
        } else {
            state.installedApps.filter {
                it.appName.lowercase().contains(q) ||
                    it.packageName.lowercase().contains(q) ||
                    it.uid.toString().contains(q)
            }
        }
        // Selected apps first
        list.sortedWith(
            compareByDescending<AppDisplayInfo> { it.uid in state.selectedUids }
                .thenBy { it.appName.lowercase() }
        )
    }

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("应用过滤 (UID)", fontWeight = FontWeight.SemiBold)
                        Text(
                            text = "已勾选 ${state.selectedUids.size} 个目标应用",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                actions = {
                    if (state.selectedUids.isNotEmpty()) {
                        TextButton(onClick = onClearSelected) {
                            Text("清空勾选")
                        }
                    }
                }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            // Mode selector
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                listOf(
                    "whitelist" to "白名单",
                    "blacklist" to "黑名单",
                    "all" to "全局"
                ).forEach { (mode, label) ->
                    FilterChip(
                        selected = state.captureMode == mode,
                        onClick = { onModeChange(mode) },
                        label = { Text(label) }
                    )
                }
                Spacer(modifier = Modifier.weight(1f))
                Text("系统应用", style = MaterialTheme.typography.labelMedium)
                Spacer(modifier = Modifier.width(4.dp))
                Switch(
                    checked = state.showSystemApps,
                    onCheckedChange = onShowSystemAppsChange
                )
            }

            // Search bar
            OutlinedTextField(
                value = state.appSearchQuery,
                onValueChange = onSearchChange,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 4.dp),
                placeholder = { Text("搜索应用名、包名或 UID...") },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                trailingIcon = {
                    if (state.appSearchQuery.isNotEmpty()) {
                        IconButton(onClick = { onSearchChange("") }) {
                            Icon(Icons.Default.Clear, contentDescription = "清除")
                        }
                    }
                },
                singleLine = true,
                shape = RoundedCornerShape(12.dp)
            )

            Spacer(modifier = Modifier.height(4.dp))
            HorizontalDivider()

            if (state.isLoadingApps) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            } else {
                LazyColumn(modifier = Modifier.fillMaxSize()) {
                    items(filteredApps, key = { it.uid }) { app ->
                        val checked = app.uid in state.selectedUids
                        AppRowItem(
                            app = app,
                            appInfoCache = appInfoCache,
                            checked = checked,
                            enabled = state.captureMode != "all",
                            onToggle = { onToggleUid(app.uid) }
                        )
                        HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.surfaceVariant)
                    }
                }
            }
        }
    }
}

@Composable
private fun AppRowItem(
    app: AppDisplayInfo,
    appInfoCache: AppInfoCache,
    checked: Boolean,
    enabled: Boolean,
    onToggle: () -> Unit
) {
    val icon by produceState(
        initialValue = app.icon ?: appInfoCache.peekIconForUid(app.uid),
        key1 = app.uid
    ) {
        if (value == null) {
            value = appInfoCache.loadIconForUid(app.uid)
        }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, onClick = onToggle)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        val currentIcon = icon
        if (currentIcon != null) {
            Image(
                bitmap = currentIcon,
                contentDescription = app.appName,
                modifier = Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(8.dp))
            )
        } else {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surfaceVariant),
                contentAlignment = Alignment.Center
            ) {
                Icon(SkyNetIcons.Android, contentDescription = null)
            }
        }

        Spacer(modifier = Modifier.width(12.dp))

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = app.appName,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = "${app.packageName} · UID ${app.uid}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        Checkbox(
            checked = checked,
            onCheckedChange = { if (enabled) onToggle() },
            enabled = enabled
        )
    }
}
