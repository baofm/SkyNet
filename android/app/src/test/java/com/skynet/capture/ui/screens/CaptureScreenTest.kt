package com.skynet.capture.ui.screens

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.performTextInput
import com.skynet.capture.core.AppInfoCache
import com.skynet.capture.core.CaptureFilterState
import com.skynet.capture.core.FlowOrder
import com.skynet.capture.core.OrderField
import com.skynet.capture.data.model.FlowRef
import com.skynet.capture.data.model.FlowSummary
import com.skynet.capture.ui.SkyNetUiState
import com.skynet.capture.ui.theme.SkyNetTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w360dp-h720dp")
class CaptureScreenTest {
    @get:Rule val compose = createEmptyComposeRule()

    private val rows = listOf(
        FlowSummary(id = 1, host = "demo.test", path = "/items", method = "GET", status = 200),
        FlowSummary(id = 2, host = "demo.test", path = "/cart", method = "POST", status = 204)
    )
    private var removed: List<FlowRef>? = null
    private var exported: Pair<List<FlowRef>, Boolean>? = null
    private var order = FlowOrder()
    private var markedId: Long? = null

    private var note: String? = null

    private fun open(empty: Boolean = false, searching: Boolean = false) {
        val state = SkyNetUiState(
            isDaemonOnline = true, captureMode = "all", rawFlows = rows,
            isSearchingContent = searching,
            flows = if (empty) emptyList() else rows.take(1), totalFlows = 2,
            filterState = CaptureFilterState(query = if (empty) "~m PUT" else "~m GET")
        )
        // The release manifest intentionally has no Compose test activity.
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent {
            val context = LocalContext.current
            SkyNetTheme {
                CaptureScreen(
                    state = state, appInfoCache = remember { AppInfoCache(context) },
                    onToggleCapture = {}, onOrderChange = { order = it },
                    onUpdateAnnotation = { row, marked, text ->
                        if (marked) markedId = row.id
                        note = text
                    },
                    onFilterQueryChange = {}, onAppendFilterQuery = {}, onUpdateFilterState = {},
                    onToggleMethodFilter = {}, onToggleStatusFilter = {}, onToggleContentCategory = {},
                    onToggleHideAssets = {}, onToggleOnlyRewritten = {}, onToggleSlowFilter = {},
                    onFocusHost = {}, onRemoveFocusHost = {}, onExcludeHost = {}, onRemoveExcludeHost = {},
                    onFocusAppUid = { _, _ -> }, onRemoveFilterAppUid = {}, onResetFilters = {},
                    onApplyPreset = {}, onSavePreset = {}, onDeletePreset = {},
                    onClearFlows = { removed = it }, onExportHar = { ids, redact -> exported = ids to redact },
                    onRefresh = {}, onFlowClick = {}, onToggleFloatingWindow = {},
                    onOpenPendingBreakpoint = {}, onStartDaemon = {}, onNavigateToApps = {},
                    onNavigateToTools = {}, onShowToast = {}
                )
            }
        }
    }

    @Test fun deleteRequiresExplicitScopeChangeWhenNothingMatches() {
        open(empty = true)
        compose.onNodeWithContentDescription("删除记录").performClick()
        compose.onNodeWithText("当前筛选结果").assertIsSelected()
        compose.onNodeWithText("确认删除 0 条").assertIsNotEnabled()
        compose.onNodeWithText("全部记录").performClick()
        compose.onNodeWithText("确认删除 2 条").assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(rows.map(::FlowRef), removed) }
    }

    @Test fun changingSearchDisablesBothActions() {
        open(searching = true)
        compose.onNodeWithContentDescription("删除记录").assertIsNotEnabled()
        compose.onNodeWithContentDescription("导出 HAR").assertIsNotEnabled()
    }

    @Config(sdk = [33], qualifiers = "w320dp-h568dp")
    @Test fun editNoteOnCompactScreen() {
        open()
        compose.onNodeWithText("/items").performTouchInput { longClick() }
        compose.onNodeWithText("添加备注").assertIsDisplayed().performClick()
        compose.onNodeWithText("备注").performTextInput("回归测试")
        compose.onNodeWithText("保存").assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals("回归测试", note) }
    }

    @Test fun exportStartsWithShownRecordsAndRedaction() {
        open()
        compose.onNodeWithContentDescription("导出 HAR").performClick()
        compose.onNodeWithText("导出 1 条").assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(listOf(FlowRef(rows.first())) to true, exported) }
    }

    @Test fun canReverseDurationOrdering() {
        open()
        compose.onNodeWithContentDescription("排序，时间降序").performClick()
        compose.onNodeWithText("耗时").performClick()
        compose.onNodeWithText("↑ 升序").performClick()
        compose.onNodeWithText("应用排序").assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(FlowOrder(OrderField.DURATION, false), order) }
    }

    @Test fun longPressOpensActionsForTheCorrectRow() {
        open()
        compose.onNodeWithText("/items").performTouchInput { longClick() }
        compose.onNodeWithText("添加备注").assertIsDisplayed()
        compose.onNodeWithText("标记").assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(1L, markedId) }
    }
}
