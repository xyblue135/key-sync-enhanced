package com.devoid.keysync.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ExitToApp
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.devoid.keysync.R
import com.devoid.keysync.domain.InputStats
import com.devoid.keysync.model.AppConfig
import com.devoid.keysync.model.DraggableItem
import com.devoid.keysync.model.Profile
import com.devoid.keysync.model.ProfileAssist
import com.devoid.keysync.model.PlayMode
import com.devoid.keysync.model.DefaultPlayModes
import com.devoid.keysync.model.QuickMeleeMacro
import com.devoid.keysync.model.assist
import com.devoid.keysync.model.defaultQuickSwapSteps
import com.devoid.keysync.model.defaultScallopDashSteps
import com.devoid.keysync.model.defaultScallopSteps
import com.devoid.keysync.model.defaultShieldSteps
import com.devoid.keysync.model.KeySeqMacro
import com.devoid.keysync.model.KeySeqStep
import com.devoid.keysync.model.keyCodeForName
import com.devoid.keysync.model.keyName
import com.devoid.keysync.model.keySequenceToText
import com.devoid.keysync.model.parseKeySequence
import com.devoid.keysync.model.withAssist
import com.devoid.keysync.model.TouchMode
import com.devoid.keysync.util.keyCodeToString
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Preview
@Composable
fun SettingsScreen(
    modifier: Modifier = Modifier,
    appConfig: AppConfig = AppConfig.Default,
    profiles: List<Profile> = emptyList(),
    activeProfileId: String? = null,
    onSave: (AppConfig) -> Unit = {},
    onCreateProfile: (String) -> Unit = {},
    onExportAllProfiles: () -> String = { "" },
    onSwitchProfile: (String) -> Unit = {},
    onRenameProfile: (String, String) -> Unit = { _, _ -> },
    onDeleteProfile: (String) -> Unit = {},
    onDuplicateProfile: (String) -> Unit = {},
    onExportProfile: (String) -> String? = { null },
    onImportProfile: (String) -> String? = { null },
    onSaveProfileAssist: (String, ProfileAssist) -> Unit = { _, _ -> },
    overlayOpacity: Float = 0.5f,
    onSetOverlayOpacity: (Float) -> Unit = {},
    /** 播放态输入接收窗：停靠角（0=左上 1=右上 2=左下 3=右下）与 dp 尺寸。 */
    overlaySinkCorner: Int = 1,
    onSetOverlaySinkCorner: (Int) -> Unit = {},
    overlaySinkWidthDp: Int = 60,
    overlaySinkHeightDp: Int = 30,
    onSetOverlaySinkSize: (Int, Int) -> Unit = { _, _ -> },
    /** 内核级注入（uinput）开关与运行状态。 */
    uinputEnabled: Boolean = false,
    uinputActive: Boolean = false,
    uinputError: String? = null,
    /** 禁止自动回退：uinput 失败时丢弃事件，而不是退回 injectInputEvent。 */
    uinputNoFallback: Boolean = true,
    onSetUinputEnabled: (Boolean) -> Unit = {},
    onSetUinputNoFallback: (Boolean) -> Unit = {},
    /** 光标渲染刷新率（Hz），默认 60；只影响显示。 */
    cursorRenderHz: Int = 60,
    onSetCursorRenderHz: (Int) -> Unit = {},
    statusBarVisible: Boolean = true,
    onSetStatusBarVisible: (Boolean) -> Unit = {},
    mouseJumpThresholdPx: Int = 240,
    onSetMouseJumpThreshold: (Int) -> Unit = {},
    mouseModeLatch: Boolean = true,
    onSetMouseModeLatch: (Boolean) -> Unit = {},
    screenSizeCacheEnabled: Boolean = true,
    onSetScreenSizeCache: (Boolean) -> Unit = {},
    mouseGuardEnabled: Boolean = true,
    onSetMouseGuardEnabled: (Boolean) -> Unit = {},
    discardDragEnabled: Boolean = false,
    onSetDiscardDragEnabled: (Boolean) -> Unit = {},
    discardDragSpeed: Float = 25f,
    onSetDiscardDragSpeed: (Float) -> Unit = {},
    discardPressHoldMs: Int = 200,
    onSetDiscardPressHoldMs: (Int) -> Unit = {},
    fScrollControlEnabled: Boolean = true,
    onSetFScrollControlEnabled: (Boolean) -> Unit = {},
    fScrollSwipePx: Float = 120f,
    onSetFScrollSwipePx: (Float) -> Unit = {},
    fScrollInvert: Boolean = false,
    onSetFScrollInvert: (Boolean) -> Unit = {},
    fScrollStepDelayMs: Int = 7,
    onSetFScrollStepDelayMs: (Int) -> Unit = {},
    fScrollUpKeyCode: Int = 0,
    fScrollDownKeyCode: Int = 0,
    onSetFScrollTriggerKeys: (Int, Int) -> Unit = { _, _ -> },
    playModes: List<PlayMode> = DefaultPlayModes,
    currentPlayModeIndex: Int = 1,
    onSetCurrentPlayMode: (Int) -> Unit = {},
    onUpdatePlayMode: (Int, PlayMode) -> Unit = { _, _ -> },
    onAddPlayMode: () -> Unit = {},
    mapMouseToggleEnabled: Boolean = true,
    onSetMapMouseToggleEnabled: (Boolean) -> Unit = {},
    fCursorClickEnabled: Boolean = true,
    onSetFCursorClickEnabled: (Boolean) -> Unit = {},
    fCursorClickWindowMs: Int = 1000,
    onSetFCursorClickWindowMs: (Int) -> Unit = {},
    tabEscAimEnabled: Boolean = true,
    onSetTabEscAimEnabled: (Boolean) -> Unit = {},
    tabEscAimDelayMs: Int = 110,
    onSetTabEscAimDelayMs: (Int) -> Unit = {},
    escAfterTapEnabled: Boolean = false,
    onSetEscAfterTapEnabled: (Boolean) -> Unit = {},
    escAfterTapDelayMs: Int = 100,
    onSetEscAfterTapDelayMs: (Int) -> Unit = {},
    escAfterTapIntervalMs: Int = 50,
    onSetEscAfterTapIntervalMs: (Int) -> Unit = {},
    onStopOverlay: () -> Unit = {},
    wasdHumanization: Boolean = false,
    keyHumanization: Boolean = false,
    humanizationStrength: Float = 0f,
    humanizationInterval: Long = 1000L,
    wasdJitterRandomEnabled: Boolean = true,
    wasdJitterMinMs: Int = 200,
    wasdJitterMaxMs: Int = 300,
    wasdSway: Float = 50f,
    inputReportHz: Int = 0,
    blockWasdInCursor: Boolean = true,
    onSetBlockWasdInCursor: (Boolean) -> Unit = {},
    keyShapeRound: Boolean = true,
    onSetKeyShapeRound: (Boolean) -> Unit = {},
    onSetInputReportHz: (Int) -> Unit = {},
    wasdSwayW: Float = 0.45f,
    wasdSwayA: Float = 1f,
    wasdSwayS: Float = 1f,
    wasdSwayD: Float = 1f,
    wasdSwayDiagonal: Float = 1f,
    wasdTransition: Boolean = true,
    wasdTransitionMs: Int = 80,
    onSetWasdHumanization: (Boolean) -> Unit = {},
    onSetKeyHumanization: (Boolean) -> Unit = {},
    onSetHumanizationStrength: (Float) -> Unit = {},
    onSetHumanizationInterval: (Long) -> Unit = {},
    onSetWasdJitterRandomEnabled: (Boolean) -> Unit = {},
    onSetWasdJitterRange: (Int, Int) -> Unit = { _, _ -> },
    onSetWasdSway: (Float) -> Unit = {},
    onSetWasdSwayScales: (Float, Float, Float, Float, Float) -> Unit = { _, _, _, _, _ -> },
    onSetWasdTransition: (Boolean) -> Unit = {},
    onSetWasdTransitionMs: (Int) -> Unit = {},
    wasdTransitTremor: Float = 0.4f,
    wasdHoldTremor: Float = 0.8f,
    wasdHoldSettleMs: Int = 150,
    wasdCenterJitterPx: Int = 8,
    aimRecenterIntervalMs: Int = 50,
    aimIdleReanchorMs: Int = 1000,
    fireFreeAim: Boolean = true,
    onSetWasdTransitTremor: (Float) -> Unit = {},
    onSetWasdHoldTremor: (Float) -> Unit = {},
    onSetWasdHoldSettleMs: (Int) -> Unit = {},
    onSetWasdCenterJitterPx: (Int) -> Unit = {},
    onSetAimRecenterIntervalMs: (Int) -> Unit = {},
    onSetAimIdleReanchorMs: (Int) -> Unit = {},
    onSetFireFreeAim: (Boolean) -> Unit = {},
    onNavigateBack: () -> Unit = {},
    onNavigateAbout: () -> Unit = {}
) {
    // Local working copy. Re-seeded only when the backing config actually
    // changes underneath us (first load, or a save we performed ourselves).
    // Every control on this screen edits this copy, including the
    // profile-switch master switch — writing that one straight through used to
    // change `appConfig`, which re-seeded this state and silently threw away
    // any unsaved slider / theme / touch-mode edits.
    var newConfig by remember(appConfig) { mutableStateOf(appConfig) }
    var showResetConfirm by remember { mutableStateOf(false) }
    var showDiscardConfirm by remember { mutableStateOf(false) }

    val activeProfile = profiles.firstOrNull { it.id == activeProfileId }
    // 「按键辅助」草稿：和 newConfig 一样先收在本地，点保存才写回预设。
    var assistDraft by remember(activeProfileId, activeProfile) {
        mutableStateOf(activeProfile?.assist() ?: ProfileAssist())
    }
    var pendingSwitch by remember { mutableStateOf<(() -> Unit)?>(null) }

    val assistDirty = activeProfile != null && assistDraft != activeProfile.assist()
    val isDirty = newConfig != appConfig || assistDirty

    /** 保存当前页面的全部草稿（应用配置 + 当前预设的按键辅助）。 */
    fun saveStaged() {
        onSave(newConfig)
        if (activeProfile != null && assistDraft != activeProfile.assist()) {
            onSaveProfileAssist(activeProfile.id, assistDraft)
        }
    }

    /** 切换预设/新建会换掉草稿归属，有未保存修改时先确认。 */
    fun runAfterDirtyCheck(action: () -> Unit) {
        if (isDirty) pendingSwitch = action else action()
    }

    // Leaving with unsaved edits used to be silent: the back arrow just
    // popped the stack and every pending change vanished.
    BackHandler(enabled = isDirty) { showDiscardConfirm = true }

    if (showDiscardConfirm) {
        AlertDialog(
            onDismissRequest = { showDiscardConfirm = false },
            title = { Text(stringResource(R.string.settings_discard_title)) },
            text = { Text(stringResource(R.string.settings_discard_message)) },
            confirmButton = {
                TextButton(onClick = {
                    showDiscardConfirm = false
                    onNavigateBack()
                }) { Text(stringResource(R.string.settings_discard_leave)) }
            },
            dismissButton = {
                TextButton(onClick = { showDiscardConfirm = false }) {
                    Text(stringResource(R.string.settings_discard_keep))
                }
            }
        )
    }

    if (pendingSwitch != null) {
        AlertDialog(
            onDismissRequest = { pendingSwitch = null },
            title = { Text("有未保存的修改") },
            text = { Text("切换预设或新建会离开当前预设。要先保存这里的修改吗？") },
            confirmButton = {
                TextButton(onClick = {
                    val action = pendingSwitch
                    pendingSwitch = null
                    saveStaged()
                    action?.invoke()
                }) { Text("保存并继续") }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = {
                        val action = pendingSwitch
                        pendingSwitch = null
                        action?.invoke()
                    }) { Text("放弃修改") }
                    TextButton(onClick = { pendingSwitch = null }) { Text("取消") }
                }
            }
        )
    }

    if (showResetConfirm) {
        AlertDialog(
            onDismissRequest = { showResetConfirm = false },
            title = { Text(stringResource(R.string.settings_reset_title)) },
            text = { Text(stringResource(R.string.settings_reset_message)) },
            confirmButton = {
                TextButton(onClick = {
                    showResetConfirm = false
                    // Saved straight away: this reads as an action button, and
                    // only staging the defaults made it look like it did
                    // nothing until the user also pressed 保存.
                    newConfig = AppConfig.Default
                    onSave(AppConfig.Default)
                }) { Text(stringResource(R.string.common_confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { showResetConfirm = false }) {
                    Text(stringResource(R.string.common_cancel))
                }
            }
        )
    }

    var detail by remember { mutableStateOf<SettingsDetail?>(null) }
    val pagerState = rememberPagerState(pageCount = { 4 })
    val pageScope = rememberCoroutineScope()
    // 齿轮详情页：系统返回先回到「模式」，不直接退出设置。
    // 只清空 detail，翻页统一交给下面的 LaunchedEffect，避免两处同时动画互相取消后卡在详情页。
    BackHandler(enabled = pagerState.currentPage == 3) {
        detail = null
    }
    // 详情页只能由齿轮进入；detail 清空后自动退回「模式」。
    // 只以 detail 作为 key：若把 currentPage 也放进 key，翻页过程中 key 变化会取消动画，停在空白页。
    LaunchedEffect(detail) {
        if (detail == null && pagerState.currentPage == 3) {
            pagerState.animateScrollToPage(1)
        }
    }

    Scaffold(
        topBar = {
            CenterAlignedTopAppBar(
                title = {
                    Text(text = detail?.title ?: stringResource(R.string.settings_title))
                },
                navigationIcon = {
                    IconButton(onClick = {
                        if (pagerState.currentPage == 3) {
                            detail = null
                        } else if (isDirty) {
                            showDiscardConfirm = true
                        } else {
                            onNavigateBack()
                        }
                    }) {
                        Icon(
                            Icons.AutoMirrored.Rounded.KeyboardArrowLeft,
                            contentDescription = stringResource(R.string.cd_back)
                        )
                    }
                }, actions = {
                    Button(
                        modifier = Modifier.padding(end = 8.dp),
                        enabled = isDirty,
                        onClick = {
                            saveStaged()
                            // 保存后停留在当前页，方便继续调整；返回上一级只走左上角箭头。
                        }
                    ) {
                        Text(stringResource(R.string.settings_save))
                    }
                })
        }
    ) { innerPadding ->
        // 设置页按主题分区，顶部标签或左右滑动切换；每页各自滚动。
        val pageTitles = listOf("预设", "模式", "维护")
        Column(
            Modifier
                .padding(innerPadding)
                .fillMaxSize()
        ) {
            ScrollableTabRow(
                // 详情页（page 3）仍高亮「模式」，让用户感觉只是进了子页面。
                selectedTabIndex = if (pagerState.currentPage == 3) 1 else pagerState.currentPage,
                edgePadding = 8.dp,
            ) {
                pageTitles.forEachIndexed { index, title ->
                    Tab(
                        selected = pagerState.currentPage == index,
                        onClick = {
                            pageScope.launch { pagerState.animateScrollToPage(index) }
                        },
                        text = { Text(title) },
                    )
                }
            }
            HorizontalPager(
                state = pagerState,
                modifier = Modifier.fillMaxSize(),
                userScrollEnabled = pagerState.currentPage < 2,
            ) { page ->
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (page == 0) {
                        ProfileManagerCard(
                    profiles = profiles,
                    activeProfileId = activeProfileId,
                    onCreate = { name -> runAfterDirtyCheck { onCreateProfile(name) } },
                    onExportAllProfiles = onExportAllProfiles,
                    onSwitch = { id -> runAfterDirtyCheck { onSwitchProfile(id) } },
                    onRename = onRenameProfile,
                    onDelete = onDeleteProfile,
                    onDuplicate = onDuplicateProfile,
                    onExport = onExportProfile,
                    onImport = onImportProfile,
                        )
                    }
                    if (page == 1) {
                        PlayModeCard(
                            modes = playModes,
                            currentIndex = currentPlayModeIndex,
                            onSelect = onSetCurrentPlayMode,
                            onUpdate = onUpdatePlayMode,
                            onAdd = onAddPlayMode,
                            onOpenDetail = { d ->
                                detail = d
                                pageScope.launch { pagerState.animateScrollToPage(3) }
                            },
                            tabEscAimEnabled = tabEscAimEnabled,
                            onSetTabEscAimEnabled = onSetTabEscAimEnabled,
                            mapMouseToggleEnabled = mapMouseToggleEnabled,
                            onSetMapMouseToggleEnabled = onSetMapMouseToggleEnabled,
                            mouseGuardEnabled = mouseGuardEnabled,
                            onSetMouseGuardEnabled = onSetMouseGuardEnabled,
                        )
                    }
                    if (page == 3 && detail == SettingsDetail.DISPLAY) {
                        SettingsSectionCard(
                            title = "显示",
                    scope = SettingsScope.GLOBAL,
                    hint = "全局 · 立即生效并保存",
                    initiallyExpanded = true,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = stringResource(R.string.slider_overlay_opacity),
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f),
                            style = MaterialTheme.typography.titleMedium
                        )
                        Text("${(overlayOpacity * 100).roundToInt()} %")
                    }
                    Slider(
                        value = overlayOpacity,
                        valueRange = 0f..1f,
                        steps = 9,
                        onValueChange = onSetOverlayOpacity
                    )
                    Text(
                        "0% 时按键完全不显示；改动立即生效，无需点保存。",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "输入接收窗",
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.titleMedium
                        )
                        Text("已停用")
                    }
                    Text(
                        "缩窗会把整个绘制内容压进几十像素的盒子里，WASD 摇杆的落点由 Compose " +
                            "按窗口尺寸实测，缩小后几何全错（按 W 会拉到状态栏）。" +
                            "在把摇杆测量与窗口尺寸解耦之前，播放态保持全屏。" +
                            "代价：下层窗口的触摸会带「被遮挡」标记。",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                    var showUinputConfirm by remember { mutableStateOf(false) }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("内核级注入（uinput）", style = MaterialTheme.typography.titleMedium)
                            Text(
                                when {
                                    !uinputEnabled -> "关闭。当前走系统注入接口。"
                                    uinputActive -> "已启用：系统中存在一个真实的输入设备。"
                                    else -> "已请求启用，正在建立或已失败。"
                                },
                                style = MaterialTheme.typography.labelMedium,
                                color = if (uinputEnabled && !uinputActive) MaterialTheme.colorScheme.error
                                else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            uinputError?.takeIf { uinputEnabled }?.let {
                                Text(it, style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.error)
                            }
                        }
                        Switch(
                            checked = uinputEnabled,
                            onCheckedChange = { want ->
                                if (want) showUinputConfirm = true else onSetUinputEnabled(false)
                            }
                        )
                    }
                    if (uinputEnabled) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("禁止自动回退", style = MaterialTheme.typography.titleMedium)
                                Text(
                                    "内核注入已请求但设备没建起来时，直接丢弃输入，不退回 injectInputEvent。" +
                                        "关闭后恢复“失败自动回退”。",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = uinputNoFallback,
                                onCheckedChange = onSetUinputNoFallback
                            )
                        }
                    }
                    if (showUinputConfirm) {
                        AlertDialog(
                            onDismissRequest = { showUinputConfirm = false },
                            title = { Text("启用内核级注入？") },
                            text = {
                                Text(
                                    "这项功能会通过 Shizuku 的 shell 权限，在系统里创建一个" +
                                        "**真实的触摸屏设备**，并由它发出触摸事件。\n\n" +
                                        "好处：注入事件的设备来源、时间戳、历史采样都由内核产生，" +
                                        "应用层无法用普通注入接口伪造这些字段。\n\n" +
                                        "需要注意：\n" +
                                        "• 名为「屏幕助手」的真实输入设备会出现在系统设备列表里；\n" +
                                        "• 服务重启后约 1 秒内按键无响应（设备重新枚举）；\n" +
                                        "• 建立失败时：默认丢弃输入并在首页警示（禁止自动回退），" +
                                        "可在下方开关里允许自动回退；\n" +
                                        "• 依赖 Shizuku 已授权，撤销授权后立即失效；\n" +
                                        "• 属于实验功能，出问题时优先关闭它再排查。",
                                    style = MaterialTheme.typography.bodyMedium
                                )
                            },
                            confirmButton = {
                                TextButton(onClick = {
                                    showUinputConfirm = false
                                    onSetUinputEnabled(true)
                                }) { Text("我了解，启用") }
                            },
                            dismissButton = {
                                TextButton(onClick = { showUinputConfirm = false }) { Text("取消") }
                            }
                        )
                    }
                    HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "光标渲染刷新率",
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.titleMedium
                        )
                        Text("${cursorRenderHz} Hz")
                    }
                    Slider(
                        value = cursorRenderHz.toFloat().coerceIn(15f, 240f),
                        valueRange = 15f..240f,
                        onValueChange = { onSetCursorRenderHz(it.roundToInt()) }
                    )
                    Text(
                        "默认 60Hz。只影响光标圆点的显示刷新；鼠标坐标、视角、点击、滚轮和宏始终按事件全速注入，" +
                            "不受这个值限制。上限 240Hz，实际还受屏幕刷新率限制；调低可减少悬浮层重绘。",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "顶部状态提示条",
                                style = MaterialTheme.typography.titleMedium
                            )
                            Text(
                                text = "屏幕最上边那行「预设名 · 模式 · 最近输入」。关掉后游戏画面上不再出现，通知栏也有同名按钮，改动立即生效并会保存。",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = statusBarVisible,
                            onCheckedChange = onSetStatusBarVisible
                        )
                    }
                    HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                }
                SettingsSectionCard(
                    title = "按钮与操作",
                    scope = SettingsScope.PRESET,
                    hint = "跟随当前预设 · 改动需点右上角保存",
                    initiallyExpanded = true,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = stringResource(R.string.settings_button_size),
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f),
                            style = MaterialTheme.typography.titleMedium
                        )
                        Text(stringResource(R.string.settings_button_size_value, (newConfig.buttonScale * 100).roundToInt()))
                    }
                    // 0.5 lower bound: at 0 the overlay buttons shrink to
                    // nothing, leaving no handle to drag or remove them
                    // again, and no way to recover short of a reinstall.
                    Slider(
                        value = newConfig.buttonScale,
                        valueRange = 0.5f..2f,
                        steps = 14,
                        onValueChange = {
                            newConfig = newConfig.copy(buttonScale = it)
                        })
                    Text(
                        "所有按钮一起缩放；单个按钮可在编辑态双击它单独调整。改动需点保存生效。",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = stringResource(R.string.slider_pointer_sensitivity),
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f),
                            style = MaterialTheme.typography.titleMedium
                        )
                        Text("${(newConfig.pointerSensitivity * 100).roundToInt()} %")
                    }
                    Slider(
                        value = newConfig.pointerSensitivity,
                        valueRange = 0.1f..1f,
                        steps = 8,
                        onValueChange = {
                            newConfig = newConfig.copy(pointerSensitivity = it)
                        })
                    Text(
                        "只作用于射击模式转视角，跟随当前预设保存；唤出光标后的速度用下一项单独调。",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "光标灵敏度（唤出鼠标）",
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f),
                            style = MaterialTheme.typography.titleMedium
                        )
                        Text("${(newConfig.cursorSensitivity * 100).roundToInt()} %")
                    }
                    Slider(
                        value = newConfig.cursorSensitivity,
                        valueRange = 0.5f..3f,
                        steps = 24,
                        onValueChange = {
                            newConfig = newConfig.copy(cursorSensitivity = it)
                        })
                    Text(
                        "只影响唤出光标后的移动速度，不改变射击模式的转视角灵敏度；" +
                            "100% = 原来的 1:1。跟随预设保存，改动需点保存生效。",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "垂直灵敏度（相对水平）",
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f),
                            style = MaterialTheme.typography.titleMedium
                        )
                        Text("${(newConfig.aimVerticalScale * 100).roundToInt()} %")
                    }
                    Slider(
                        value = newConfig.aimVerticalScale,
                        valueRange = 0.05f..1f,
                        steps = 18,
                        onValueChange = {
                            newConfig = newConfig.copy(aimVerticalScale = it)
                        })
                    Text(
                        "只影响上下转视角，左右保持不变。默认 20%，即纵向行程只有横向的五分之一；" +
                            "觉得「一抬鼠标就大范围转向」就继续调小。跟随预设保存。",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("自动跟随屏幕刷新率", style = MaterialTheme.typography.titleMedium)
                            Text(
                                "注入触点的上报节奏。触摸面板的上报率通常与刷新率同频，" +
                                    "注入频率对不上时轨迹在时间轴上会明显偏稀。",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = inputReportHz == 0,
                            onCheckedChange = { auto ->
                                onSetInputReportHz(if (auto) 0 else 120)
                            }
                        )
                    }
                    if (inputReportHz == 0) {
                        Text(
                            "当前按显示刷新率自动对齐（本机 120Hz → 每 8ms 一个采样）。",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                "采样率",
                                modifier = Modifier.weight(1f),
                                style = MaterialTheme.typography.bodyMedium
                            )
                            Text("${inputReportHz} Hz")
                        }
                        Slider(
                            value = inputReportHz.toFloat().coerceIn(60f, 240f),
                            valueRange = 60f..240f,
                            steps = 17,
                            onValueChange = { onSetInputReportHz(it.roundToInt()) }
                        )
                    }
                }
                    }
                    if (page == 3 && detail in setOf(
                            SettingsDetail.MACROS,
                            SettingsDetail.ASSIST,
                        )
                    ) {
                        ProfileAssistCard(
                            profile = activeProfile,
                            draft = assistDraft,
                            onDraftChange = { assistDraft = it },
                            title = detail?.title ?: "按键辅助",
                            sections = when (detail) {
                                SettingsDetail.MACROS -> setOf(AssistSection.MACROS)
                                else -> setOf(AssistSection.ASSIST)
                            },
                        )
                    }
                    if (page == 3 && detail in setOf(
                            SettingsDetail.MOUSE_GUARD,
                            SettingsDetail.ESC_TAB_AIM,
                            SettingsDetail.MAP_MOUSE,
                            SettingsDetail.F_CURSOR,
                            SettingsDetail.DISCARD,
                            SettingsDetail.SCROLL,
                        )
                    ) {
                        SettingsSectionCard(
                            title = detail?.title ?: "鼠标与兼容",
                    scope = SettingsScope.GLOBAL,
                    hint = "全局 · 立即生效并保存",
                    initiallyExpanded = true,
                ) {
                    if (detail == SettingsDetail.MOUSE_GUARD) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "单帧断点阈值",
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.titleMedium
                        )
                        Text("${mouseJumpThresholdPx}px")
                    }
                    Slider(
                        value = mouseJumpThresholdPx.toFloat().coerceIn(40f, 800f),
                        valueRange = 40f..800f,
                        steps = 37,
                        onValueChange = { onSetMouseJumpThreshold(it.roundToInt()) }
                    )
                    Text(
                        "鼠标单帧位移超过该值就当作光标跳变丢弃，不参与瞄准或光标移动。默认 240px；" +
                            "正常手速远低于它，投屏端或高 DPI 鼠标可调高。逐事件判定，本身不引入延迟。",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    HorizontalDivider()
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                "锁定鼠标输入模式",
                                style = MaterialTheme.typography.titleMedium
                            )
                            Text(
                                "开启后同一段操作只采用一种解析方式（相对轴或绝对坐标），避免设备偶尔上报相对轴时" +
                                    "速度忽快忽慢；关闭后每个鼠标事件各自判断。默认开启，切换设备后重新选择。",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = mouseModeLatch,
                            onCheckedChange = onSetMouseModeLatch
                        )
                    }
                    HorizontalDivider()
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                "缓存屏幕尺寸",
                                style = MaterialTheme.typography.titleMedium
                            )
                            Text(
                                "缓存当前屏幕尺寸，避免每个鼠标事件都查询系统窗口；默认开启。" +
                                    "屏幕旋转或分辨率变化时自动失效并重新读取，不会用旧尺寸算错坐标。",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = screenSizeCacheEnabled,
                            onCheckedChange = onSetScreenSizeCache
                        )
                    }
                    Text(
                        "关闭「防止大幅甩动导致视角问题」总开关后，以上三项都不生效。",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    }
                    if (detail == SettingsDetail.ESC_TAB_AIM) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                "ESC / Tab 关闭界面后回瞄准",
                                style = MaterialTheme.typography.titleMedium
                            )
                            Text(
                                "按物理 ESC 或 Tab 关掉背包/地图后，等待设定时间切回射击模式，再等 150ms 幂等重建准心触点，" +
                                    "避免界面切换瞬间注入的触点被游戏丢掉。默认 110ms；已在射击模式时不动作；不吞按键；" +
                                    "光标模式下按 ` 仍可手动切回。",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = tabEscAimEnabled,
                            onCheckedChange = onSetTabEscAimEnabled
                        )
                    }
                    if (tabEscAimEnabled) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                "回瞄准延迟",
                                modifier = Modifier.weight(1f),
                                style = MaterialTheme.typography.bodyMedium
                            )
                            Text("${tabEscAimDelayMs} ms", style = MaterialTheme.typography.bodyMedium)
                        }
                        Slider(
                            value = tabEscAimDelayMs.toFloat().coerceIn(50f, 1000f),
                            valueRange = 50f..1000f,
                            steps = 94,
                            onValueChange = { onSetTabEscAimDelayMs(it.roundToInt()) }
                        )
                        Text(
                            "界面关闭动画较长或回瞄准总被吞时可调高；默认 110ms。",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    HorizontalDivider(Modifier.padding(vertical = 12.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                "松开后批量点击落点（ESC / F 等）",
                                style = MaterialTheme.typography.titleMedium
                            )
                            Text(
                                "任何配了「连按落点」的键都适用：普通按钮照常触发，按键松开后等待设定时间，" +
                                    "再依次点击该键的全部落点，落点之间间隔可调。例如 ESC 关背包后补点，" +
                                    "或 F 交互后补点另一个位置。落点通过编辑态「＋」→「工具」→「连按落点」按钮配置。",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = escAfterTapEnabled,
                            onCheckedChange = onSetEscAfterTapEnabled
                        )
                    }
                    if (escAfterTapEnabled) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                "首次点击延迟",
                                modifier = Modifier.weight(1f),
                                style = MaterialTheme.typography.bodyMedium
                            )
                            Text("${escAfterTapDelayMs} ms", style = MaterialTheme.typography.bodyMedium)
                        }
                        Slider(
                            value = escAfterTapDelayMs.toFloat().coerceIn(0f, 1000f),
                            valueRange = 0f..1000f,
                            steps = 19,
                            onValueChange = { onSetEscAfterTapDelayMs(it.roundToInt()) }
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                "落点间隔",
                                modifier = Modifier.weight(1f),
                                style = MaterialTheme.typography.bodyMedium
                            )
                            Text("${escAfterTapIntervalMs} ms", style = MaterialTheme.typography.bodyMedium)
                        }
                        Slider(
                            value = escAfterTapIntervalMs.toFloat().coerceIn(0f, 500f),
                            valueRange = 0f..500f,
                            steps = 9,
                            onValueChange = { onSetEscAfterTapIntervalMs(it.roundToInt()) }
                        )
                        Text(
                            "默认：松开后 100ms 点第一个，之后每 50ms 点下一个；每次按下保持 45–95ms。" +
                                "ESC / Tab 的全部落点跑完后，再按上面的回瞄准延迟切回射击模式。",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    }
                    if (detail == SettingsDetail.MAP_MOUSE) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                "M 键开关地图并切光标",
                                style = MaterialTheme.typography.titleMedium
                            )
                            Text(
                                "第一下按 M 正常触发 M 映射（开图）并立即切出鼠标；第二下不再按 M，" +
                                    "改为点击 ESC 按钮的映射位置（按下约 50–125ms 后抬起）再收回鼠标。" +
                                    "预设里没有 ESC 按钮时只切鼠标模式。",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = mapMouseToggleEnabled,
                            onCheckedChange = onSetMapMouseToggleEnabled
                        )
                    }
                    }
                    if (detail == SettingsDetail.F_CURSOR) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                "F 交互后左键/中键唤出光标",
                                style = MaterialTheme.typography.titleMedium
                            )
                            Text(
                                "射击模式下按 F 后的设定时间内，第一次点鼠标左键或中键会直接切出光标，" +
                                    "并把这一下变成光标位置点击（适合开箱子/拾取）；默认 1000ms；" +
                                    "每轮只触发一次，狂按 F 不会叠加。按住 Shift 再按 F 不触发。" +
                                    "按 Tab/ESC 回射击模式后立即失效。",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = fCursorClickEnabled,
                            onCheckedChange = onSetFCursorClickEnabled
                        )
                    }
                    if (fCursorClickEnabled) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                "左键/中键触发间隔",
                                modifier = Modifier.weight(1f),
                                style = MaterialTheme.typography.bodyMedium
                            )
                            Text("${fCursorClickWindowMs} ms", style = MaterialTheme.typography.bodyMedium)
                        }
                        Slider(
                            value = fCursorClickWindowMs.toFloat().coerceIn(100f, 3000f),
                            valueRange = 100f..3000f,
                            steps = 28,
                            onValueChange = { onSetFCursorClickWindowMs((it / 100f).roundToInt() * 100) }
                        )
                        Text(
                            "按 F 后多久内点左键仍算唤出光标；默认 1000ms，可调 100–3000ms（100ms 步进）。",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    }
                    if (detail == SettingsDetail.DISCARD) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                "Alt+D 拖拽丢弃",
                                style = MaterialTheme.typography.titleMedium
                            )
                            Text(
                                "光标模式下按住 Alt 再按 D：在光标处按住物品（默认 200ms），分 12 步拖到编辑态放置的「丢弃点」" +
                                    "（默认 ×25 速，约为旧默认的一半），停顿 70ms 后松开，再按同样速度把光标送回原位。" +
                                    "射击模式、还没出现过鼠标、或没按住 Alt 时不生效。",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = discardDragEnabled,
                            onCheckedChange = onSetDiscardDragEnabled
                        )
                    }
                    if (discardDragEnabled) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                "按下后先按住",
                                modifier = Modifier.weight(1f),
                                style = MaterialTheme.typography.bodyMedium
                            )
                            Text(
                                "${discardPressHoldMs} ms",
                                style = MaterialTheme.typography.bodyMedium
                            )
                        }
                        Slider(
                            value = discardPressHoldMs.toFloat().coerceIn(0f, 1000f),
                            valueRange = 0f..1000f,
                            steps = 19,
                            onValueChange = {
                                onSetDiscardPressHoldMs(it.roundToInt())
                            }
                        )
                        Text(
                            "默认 200ms：先按住物品再开始拖动。游戏识别不了「拿起」或刚拖就掉了可以调高；" +
                                "调到 0 则按下后立刻移动。",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                "拖拽速度",
                                modifier = Modifier.weight(1f),
                                style = MaterialTheme.typography.bodyMedium
                            )
                            Text(
                                "×${String.format(java.util.Locale.US, "%.0f", discardDragSpeed)}",
                                style = MaterialTheme.typography.bodyMedium
                            )
                        }
                        Slider(
                            value = discardDragSpeed.coerceIn(1f, 100f),
                            valueRange = 1f..100f,
                            steps = 98,
                            onValueChange = {
                                onSetDiscardDragSpeed(it.roundToInt().toFloat())
                            }
                        )
                        Text(
                            "1 = 原始速度（每步 14ms），25 = 25 倍速（默认），100 = 100 倍速（约 2ms 走完）。" +
                                "只影响移动过程；按下后的按住时长、松开前的 70ms 停顿不受影响。",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    }
                    if (detail == SettingsDetail.SCROLL) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                "F 光标滚轮操控",
                                style = MaterialTheme.typography.titleMedium
                            )
                            Text(
                                "F 后左键唤出光标时接管滚轮：直接在光标当前位置向上/下滑一小段，每格结束复位，" +
                                    "不再区分左右半屏，也不需要放置锚点。按 ESC / Tab 或切回射击模式后立即恢复原来的滚轮映射。",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = fScrollControlEnabled,
                            onCheckedChange = onSetFScrollControlEnabled
                        )
                    }
                    if (fScrollControlEnabled) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                "每格滑动距离",
                                modifier = Modifier.weight(1f),
                                style = MaterialTheme.typography.bodyMedium
                            )
                            Text(
                                "${fScrollSwipePx.roundToInt()} px",
                                style = MaterialTheme.typography.bodyMedium
                            )
                        }
                        Slider(
                            value = fScrollSwipePx.coerceIn(40f, 400f),
                            valueRange = 40f..400f,
                            steps = 17,
                            onValueChange = { onSetFScrollSwipePx(it.roundToInt().toFloat()) }
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                "每格延迟",
                                modifier = Modifier.weight(1f),
                                style = MaterialTheme.typography.bodyMedium
                            )
                            Text("${fScrollStepDelayMs} ms", style = MaterialTheme.typography.bodyMedium)
                        }
                        Slider(
                            value = fScrollStepDelayMs.toFloat().coerceIn(2f, 40f),
                            valueRange = 2f..40f,
                            steps = 37,
                            onValueChange = { onSetFScrollStepDelayMs(it.roundToInt()) }
                        )
                        Text(
                            "每格滑动分 5 小步，这是每小步的间隔；默认 7ms。慢一点更容易被游戏识别，快一点更跟手。",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("方向反转", style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    "默认滚轮向下 = 手指向下滑；如果列表方向相反就打开。",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(checked = fScrollInvert, onCheckedChange = onSetFScrollInvert)
                        }
                        HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                        Text("上 / 下滑触发键", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "默认就是鼠标滚轮向上 / 向下；也可以改成其他鼠标键。只在光标模式接管滚轮期间生效。",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("向上滑", modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                            MouseInputPicker(fScrollUpKeyCode) {
                                onSetFScrollTriggerKeys(it, fScrollDownKeyCode)
                            }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("向下滑", modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                            MouseInputPicker(fScrollDownKeyCode) {
                                onSetFScrollTriggerKeys(fScrollUpKeyCode, it)
                            }
                        }
                    }
                    }
                }
                    }
                    if (page == 3 && detail == SettingsDetail.HUMANIZATION) {
                        // ── WASD 拟人化 ────────────────────────────────────────
                        SettingsSectionCard(
                            title = "WASD 拟人化",
                            scope = SettingsScope.GLOBAL,
                            hint = "全局 · 立即生效并保存",
                            initiallyExpanded = true,
                        ) {
                            Text(
                                "只影响 WASD 摇杆。换向的「跟手」由时间基准负责，" +
                                    "「像人手」由极小的轨迹毛刺和到位后的驻留抖动负责，两者互不拖累。",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text("启用 WASD 拟人化", style = MaterialTheme.typography.titleMedium)
                                }
                                Switch(checked = wasdHumanization, onCheckedChange = onSetWasdHumanization)
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text("按键形状：圆形", style = MaterialTheme.typography.titleMedium)
                                    Text(
                                        "关掉改成轻圆角方形。落点区域会跟着形状走：" +
                                            "圆形按内切圆取点，方形按整块取点。",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Switch(
                                    checked = keyShapeRound,
                                    onCheckedChange = onSetKeyShapeRound
                                )
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text("光标模式下屏蔽 WASD", style = MaterialTheme.typography.titleMedium)
                                    Text(
                                        "按 ` 唤出鼠标（光标模式）时不响应 WASD 与 Shift，" +
                                            "避免点界面时误触摇杆让角色乱跑。其他按键不受影响。",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Switch(
                                    checked = blockWasdInCursor,
                                    onCheckedChange = onSetBlockWasdInCursor
                                )
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    "乱线幅度（1–100）",
                                    modifier = Modifier.weight(1f),
                                    style = MaterialTheme.typography.titleMedium
                                )
                                Text("${wasdSway.roundToInt()} / 100")
                            }
                            Slider(
                                enabled = wasdHumanization,
                                value = wasdSway.coerceIn(1f, 100f),
                                valueRange = 1f..100f,
                                steps = 98,
                                onValueChange = { onSetWasdSway(it.roundToInt().toFloat()) }
                            )
                            Text(
                                "按住时触点围绕当前方向的摆动范围：默认 50 约 ±0.3 倍摇杆半径，" +
                                    "拉满约 ±0.55。跑动觉得方向飘就调小。",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                "每个方向的偏移系数（相对上面的乱线幅度）",
                                style = MaterialTheme.typography.titleMedium,
                                modifier = Modifier.padding(top = 8.dp)
                            )
                            Text(
                                "W 默认只有 45%：它是最主要的移动方向，幅度稍大就会「推着不动」。",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            SwayScaleSlider(
                                label = "W 前进",
                                value = wasdSwayW,
                                enabled = wasdHumanization,
                                onChange = { onSetWasdSwayScales(it, wasdSwayA, wasdSwayS, wasdSwayD, wasdSwayDiagonal) },
                            )
                            SwayScaleSlider(
                                label = "A 左移",
                                value = wasdSwayA,
                                enabled = wasdHumanization,
                                onChange = { onSetWasdSwayScales(wasdSwayW, it, wasdSwayS, wasdSwayD, wasdSwayDiagonal) },
                            )
                            SwayScaleSlider(
                                label = "S 后退",
                                value = wasdSwayS,
                                enabled = wasdHumanization,
                                onChange = { onSetWasdSwayScales(wasdSwayW, wasdSwayA, it, wasdSwayD, wasdSwayDiagonal) },
                            )
                            SwayScaleSlider(
                                label = "D 右移",
                                value = wasdSwayD,
                                enabled = wasdHumanization,
                                onChange = { onSetWasdSwayScales(wasdSwayW, wasdSwayA, wasdSwayS, it, wasdSwayDiagonal) },
                            )
                            SwayScaleSlider(
                                label = "斜向（WA / WD / SA / SD）",
                                value = wasdSwayDiagonal,
                                enabled = wasdHumanization,
                                onChange = { onSetWasdSwayScales(wasdSwayW, wasdSwayA, wasdSwayS, wasdSwayD, it) },
                            )
                            Text(
                                "晃动只持续按下后的前 1–3 秒，之后按住的触点会静止不动（真人推稳就不动了）。",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text("换向 / 疾跑推杆过渡", style = MaterialTheme.typography.titleMedium)
                                }
                                Switch(
                                    checked = wasdTransition,
                                    onCheckedChange = onSetWasdTransition
                                )
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    "过渡时长",
                                    modifier = Modifier.weight(1f),
                                    style = MaterialTheme.typography.titleMedium
                                )
                                Text("$wasdTransitionMs ms")
                            }
                            Slider(
                                enabled = wasdTransition,
                                value = wasdTransitionMs.toFloat().coerceIn(40f, 200f),
                                valueRange = 40f..200f,
                                steps = 15,
                                onValueChange = { onSetWasdTransitionMs(it.roundToInt()) }
                            )
                            Text(
                                "这个值现在就是真实总时长：不会再因为「最少 6ms 一步」被偷偷拉长。" +
                                    "默认 60ms；调小更跟手，调大更像拇指推杆。",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    "过渡段毛刺",
                                    modifier = Modifier.weight(1f),
                                    style = MaterialTheme.typography.titleMedium
                                )
                                Text("${(wasdTransitTremor * 10).roundToInt() / 10f} px")
                            }
                            Slider(
                                enabled = wasdHumanization && wasdTransition,
                                value = wasdTransitTremor.coerceIn(0f, 2f),
                                valueRange = 0f..2f,
                                steps = 19,
                                onValueChange = { onSetWasdTransitTremor(it) }
                            )
                            Text(
                                "默认 0.4px。只让轨迹不是完美曲线，不参与时长和落点计算，调到 0 就是完全光滑。",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    "到位驻留抖动",
                                    modifier = Modifier.weight(1f),
                                    style = MaterialTheme.typography.titleMedium
                                )
                                Text("${(wasdHoldTremor * 10).roundToInt() / 10f} px")
                            }
                            Slider(
                                enabled = wasdHumanization,
                                value = wasdHoldTremor.coerceIn(0f, 4f),
                                valueRange = 0f..4f,
                                steps = 39,
                                onValueChange = { onSetWasdHoldTremor(it) }
                            )
                            Text(
                                "默认 0.8px。触点停稳后围绕落点的小幅呼吸，不会把方向拽偏。",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    "到位后静默",
                                    modifier = Modifier.weight(1f),
                                    style = MaterialTheme.typography.titleMedium
                                )
                                Text("$wasdHoldSettleMs ms")
                            }
                            Slider(
                                enabled = wasdHumanization,
                                value = wasdHoldSettleMs.toFloat().coerceIn(0f, 800f),
                                valueRange = 0f..800f,
                                steps = 15,
                                onValueChange = { onSetWasdHoldSettleMs(it.roundToInt()) }
                            )
                            Text(
                                "默认 150ms。先停稳再抖，避免「还没到位就开始晃」影响手感。",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    "回中落点半径",
                                    modifier = Modifier.weight(1f),
                                    style = MaterialTheme.typography.titleMedium
                                )
                                Text(
                                    if (wasdCenterJitterPx <= 0) "关闭"
                                    else "$wasdCenterJitterPx px"
                                )
                            }
                            Slider(
                                value = wasdCenterJitterPx.toFloat().coerceIn(0f, 160f),
                                valueRange = 0f..160f,
                                steps = 31,
                                onValueChange = { onSetWasdCenterJitterPx(it.roundToInt()) }
                            )
                            Text(
                                "默认 8px。疾跑松手后触点收回的位置不会每次都落在同一个像素，" +
                                    "而是在这个**圆形区域**内均匀取点（面积均匀，不是聚在中心）；" +
                                    "编辑映射时会在摇杆中心画出对应的圆圈，0 表示严格回到中心。" +
                                    "想看出均匀铺开的形态，把它调到 40–80px。",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text("随机偏移间隔", style = MaterialTheme.typography.titleMedium)
                                    Text(
                                        "打开后在下方区间内随机，默认 200–300ms；关闭时回落到通用间隔。",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Switch(
                                    checked = wasdJitterRandomEnabled,
                                    onCheckedChange = onSetWasdJitterRandomEnabled
                                )
                            }
                            if (wasdJitterRandomEnabled) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        "间隔下限",
                                        modifier = Modifier.weight(1f),
                                        style = MaterialTheme.typography.bodyMedium
                                    )
                                    Text("${wasdJitterMinMs} ms")
                                }
                                Slider(
                                    value = wasdJitterMinMs.toFloat().coerceIn(50f, 1000f),
                                    valueRange = 50f..1000f,
                                    onValueChange = {
                                        onSetWasdJitterRange(it.roundToInt(), wasdJitterMaxMs)
                                    }
                                )
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        "间隔上限",
                                        modifier = Modifier.weight(1f),
                                        style = MaterialTheme.typography.bodyMedium
                                    )
                                    Text("${wasdJitterMaxMs} ms")
                                }
                                Slider(
                                    value = wasdJitterMaxMs.toFloat().coerceIn(50f, 1000f),
                                    valueRange = 50f..1000f,
                                    onValueChange = {
                                        onSetWasdJitterRange(wasdJitterMinMs, it.roundToInt())
                                    }
                                )
                            }
                        }

                        // ── 其他按键拟人化 ─────────────────────────────────────
                        SettingsSectionCard(
                            title = "其他按键拟人化",
                            scope = SettingsScope.GLOBAL,
                            hint = "开火 / 自定义等 · 与 WASD 独立",
                            initiallyExpanded = false,
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text("启用其他按键拟人化", style = MaterialTheme.typography.titleMedium)
                                }
                                Switch(checked = keyHumanization, onCheckedChange = onSetKeyHumanization)
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    "落点偏移强度（1–100）",
                                    modifier = Modifier.weight(1f),
                                    style = MaterialTheme.typography.titleMedium
                                )
                                Text("${humanizationStrength.roundToInt()} / 100")
                            }
                            Slider(
                                enabled = keyHumanization,
                                value = humanizationStrength.coerceIn(1f, 100f),
                                valueRange = 1f..100f,
                                steps = 98,
                                onValueChange = { onSetHumanizationStrength(it.roundToInt().toFloat()) }
                            )
                            Text(
                                "普通按键落点最大 8px，默认 50。WASD 的摆头与毛刺在上面单独控制。",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    "抖动间隔",
                                    modifier = Modifier.weight(1f),
                                    style = MaterialTheme.typography.titleMedium
                                )
                                Text(
                                    if (humanizationInterval >= 1000L)
                                        "${humanizationInterval / 1000f} 秒"
                                    else "${humanizationInterval} ms"
                                )
                            }
                            Slider(
                                enabled = keyHumanization,
                                value = humanizationInterval.toFloat().coerceIn(200f, 3000f),
                                valueRange = 200f..3000f,
                                steps = 27,
                                onValueChange = { onSetHumanizationInterval(it.roundToInt().toLong()) }
                            )
                            Text(
                                "默认 1000ms（约每秒一次）。关闭 WASD 随机间隔时，WASD 也复用它。",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }

                        // ── 鼠标拟人化（与 WASD 完全独立） ─────────────────────
                        SettingsSectionCard(
                            title = "鼠标拟人化",
                            scope = SettingsScope.GLOBAL,
                            hint = "瞄准回中 / 空闲重锚 · 与 WASD 互不影响",
                            initiallyExpanded = false,
                        ) {
                            Text(
                                "鼠标走「累加位移 + 顶边回中」：不会插入过渡动画，也不会被 WASD 的毛刺影响。",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text("开火时整屏自由视角", style = MaterialTheme.typography.titleMedium)
                                    Text(
                                        "按住开火键时不再套用鼠标活动范围，改用整块屏幕当行程，" +
                                            "顶到屏幕边缘才回中一次，可一直 360° 转；松火自动收回原范围。",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Switch(
                                    checked = fireFreeAim,
                                    onCheckedChange = onSetFireFreeAim
                                )
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    "回中最小间隔",
                                    modifier = Modifier.weight(1f),
                                    style = MaterialTheme.typography.titleMedium
                                )
                                Text("$aimRecenterIntervalMs ms")
                            }
                            Slider(
                                value = aimRecenterIntervalMs.toFloat().coerceIn(0f, 120f),
                                valueRange = 0f..120f,
                                steps = 23,
                                onValueChange = { onSetAimRecenterIntervalMs(it.roundToInt()) }
                            )
                            Text(
                                "默认 50ms。调小跟手更紧，但抬按更频繁；" +
                                    "没有按 WASD 时会自动降到 16ms，纯转视角不会等这么久。" +
                                    "回中策略（经典 / 即回中 / 缓冲补发）仍在射击键的齿轮里。",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    "空闲重锚",
                                    modifier = Modifier.weight(1f),
                                    style = MaterialTheme.typography.titleMedium
                                )
                                Text(
                                    if (aimIdleReanchorMs <= 0) "关闭"
                                    else "停手 $aimIdleReanchorMs ms 后重新落指"
                                )
                            }
                            Slider(
                                value = aimIdleReanchorMs.toFloat().coerceIn(0f, 5000f),
                                valueRange = 0f..5000f,
                                steps = 49,
                                onValueChange = { onSetAimIdleReanchorMs(it.roundToInt()) }
                            )
                            Text(
                                "停手超过这个时间，下次移动前会抬指重按，轨迹出现自然断点；" +
                                    "拖到 0 表示一直沿用原位置。",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }

                        // ── 输入监控（仅 debug 构建） ─────────────────────────
                        val debugContext = LocalContext.current
                        val debuggable =
                            (debugContext.applicationInfo.flags and
                                android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0
                        if (debuggable) {
                            var stats by remember { mutableStateOf(InputStats.snapshot()) }
                            LaunchedEffect(Unit) {
                                while (true) {
                                    stats = InputStats.snapshot()
                                    delay(1000L)
                                }
                            }
                            SettingsSectionCard(
                                title = "输入监控（调试）",
                                scope = SettingsScope.GLOBAL,
                                hint = "仅 debug 构建 · 每秒刷新",
                                initiallyExpanded = false,
                            ) {
                                Text(
                                    "入队 ${stats.enqueued} · 出队 ${stats.dequeued} · 注入 ${stats.injectPerSec}/s",
                                    style = MaterialTheme.typography.bodyMedium
                                )
                                Text(
                                    "队列等待 P50 ${stats.waitP50}ms · P95 ${stats.waitP95}ms · " +
                                        "P99 ${stats.waitP99}ms · 最大 ${stats.waitMax}ms",
                                    style = MaterialTheme.typography.bodyMedium
                                )
                                Text(
                                    "WASD 过渡：配置 ${stats.transitionConfiguredMs}ms · " +
                                        "实际 ${stats.transitionActualMs}ms",
                                    style = MaterialTheme.typography.bodyMedium
                                )
                                Text(
                                    "回中 ${stats.recenterCount} 次 · 上次间隔 ${stats.recenterIntervalMs}ms · " +
                                        "鼠标解析 ${stats.mouseAxisMode}",
                                    style = MaterialTheme.typography.bodyMedium
                                )
                                Text(
                                    "P95 长期大于一帧（约 16ms）说明注入队列在积压；" +
                                        "过渡实际值远大于配置值说明调度被拖慢。",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                    if (page == 2) {
                SettingsSectionCard(
                    title = "维护",
                    scope = SettingsScope.NONE,
                    hint = "低频与危险操作",
                    initiallyExpanded = true,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                stringResource(R.string.settings_delete_data),
                                style = MaterialTheme.typography.titleMedium
                            )
                            Text(
                                modifier = Modifier.padding(top = 4.dp),
                                text = stringResource(R.string.settings_delete_keymap),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(checked = newConfig.deleteDataOnRemove, onCheckedChange = {
                            newConfig = newConfig.copy(deleteDataOnRemove = it)
                        })
                    }
                    HorizontalDivider()
                    FilledTonalButton(
                        modifier = Modifier.fillMaxWidth(),
                        onClick = onStopOverlay
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.Start
                        ) {
                            Icon(Icons.AutoMirrored.Rounded.ExitToApp, contentDescription = null)
                            Text(
                                modifier = Modifier.padding(start = 16.dp),
                                text = stringResource(R.string.overlay_close_overlay),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                    FilledTonalButton(
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.filledTonalButtonColors(
                            containerColor = MaterialTheme.colorScheme.errorContainer,
                            contentColor = MaterialTheme.colorScheme.onErrorContainer
                        ),
                        onClick = { showResetConfirm = true }
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.Start
                        ) {
                            Icon(Icons.Rounded.Refresh, contentDescription = null)
                            Text(
                                modifier = Modifier.padding(start = 16.dp),
                                text = stringResource(R.string.settings_reset_defaults),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                    FilledTonalButton(modifier = Modifier.fillMaxWidth(), onClick = onNavigateAbout) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.Start
                        ) {
                            Icon(Icons.Rounded.Info, contentDescription = null)
                            Text(
                                modifier = Modifier.padding(start = 16.dp),
                                text = stringResource(R.string.settings_about),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }
                    }
                }
            }
        }
    }
}

/** 设置页的齿轮详情页：从「模式」里的功能行进入，复用原来的分区内容。 */
private enum class SettingsDetail(val title: String) {
    MACROS("宏"),
    ASSIST("按键辅助"),
    F_CURSOR("F 交互唤出光标"),
    SCROLL("F 光标滚轮操控"),
    DISCARD("Alt+D 拖拽丢弃"),
    HUMANIZATION("拟人化"),
    DISPLAY("显示与操作"),
    MOUSE_GUARD("防止大幅甩动视角问题"),
    ESC_TAB_AIM("ESC / Tab 回瞄准"),
    MAP_MOUSE("M 键地图光标"),
}

/** 按键辅助卡按齿轮拆成两组：辅助 / 宏（快速近战也收在宏里）。 */
private enum class AssistSection { ASSIST, MACROS }

/** 设置分区的作用域标签：预设级跟随当前预设，全局级对所有预设统一生效。 */
private enum class SettingsScope(val label: String) {
    PRESET("预设级"),
    GLOBAL("全局"),
    NONE(""),
}

/**
 * 玩法模式：简易 + 两个可编辑高级槽。模式只做运行时门控，
 * 不覆盖各功能自己的开关，所以来回切换不会丢单项配置。
 */
@Composable
private fun PlayModeCard(
    modes: List<PlayMode>,
    currentIndex: Int,
    onSelect: (Int) -> Unit,
    onUpdate: (Int, PlayMode) -> Unit,
    onAdd: () -> Unit,
    onOpenDetail: (SettingsDetail) -> Unit,
    tabEscAimEnabled: Boolean,
    onSetTabEscAimEnabled: (Boolean) -> Unit,
    mapMouseToggleEnabled: Boolean,
    onSetMapMouseToggleEnabled: (Boolean) -> Unit,
    mouseGuardEnabled: Boolean,
    onSetMouseGuardEnabled: (Boolean) -> Unit,
) {
    SettingsSectionCard(
        title = "玩法模式",
        scope = SettingsScope.GLOBAL,
        hint = "全局 · 立即生效并保存",
        initiallyExpanded = true,
    ) {
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            modes.forEachIndexed { index, mode ->
                ModeChip(
                    text = mode.name,
                    selected = currentIndex == index,
                    onClick = { onSelect(index) },
                )
            }
            ModeAddChip(onClick = onAdd)
        }
        Text(
            "简易模式只保留基础映射和鼠标；方案里的勾选决定运行时启用哪些功能。" +
                "模式不会覆盖各功能原本的开关，切回来不会丢设置。",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        val mode = modes.getOrNull(currentIndex) ?: modes[1]
        val editable = currentIndex != 0
        if (editable) {
            OutlinedTextField(
                value = mode.name,
                onValueChange = { onUpdate(currentIndex, mode.copy(name = it.take(8))) },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("方案名称") },
                singleLine = true,
            )
        } else {
            Text(
                "当前：简易模式，下面只保留基础设置；切到方案后可查看并配置高级功能。",
                style = MaterialTheme.typography.bodyMedium
            )
        }
        if (editable) {
        ModeFeatureRow(
            label = "宏（切枪 / 合盾 / 扇贝 / 冲刺）",
            checked = mode.macros,
            enabled = editable,
            onCheckedChange = { onUpdate(currentIndex, mode.copy(macros = it)) },
            onGear = { onOpenDetail(SettingsDetail.MACROS) },
        )
        ModeFeatureRow(
            label = "按键辅助（换位 / 2-3-4）",
            checked = mode.assists,
            enabled = editable,
            onCheckedChange = { onUpdate(currentIndex, mode.copy(assists = it)) },
            onGear = { onOpenDetail(SettingsDetail.ASSIST) },
        )
        ModeFeatureRow(
            label = "F 交互后左键唤出光标",
            checked = mode.fCursor,
            enabled = editable,
            onCheckedChange = { onUpdate(currentIndex, mode.copy(fCursor = it)) },
            onGear = { onOpenDetail(SettingsDetail.F_CURSOR) },
        )
        ModeFeatureRow(
            label = "F 光标滚轮操控",
            checked = mode.scrollControl,
            enabled = editable,
            onCheckedChange = { onUpdate(currentIndex, mode.copy(scrollControl = it)) },
            onGear = { onOpenDetail(SettingsDetail.SCROLL) },
        )
        ModeFeatureRow(
            label = "Alt+D 拖拽丢弃",
            checked = mode.discard,
            enabled = editable,
            onCheckedChange = { onUpdate(currentIndex, mode.copy(discard = it)) },
            onGear = { onOpenDetail(SettingsDetail.DISCARD) },
        )
        ModeFeatureRow(
            label = "拟人化抖动",
            checked = mode.humanization,
            enabled = editable,
            onCheckedChange = { onUpdate(currentIndex, mode.copy(humanization = it)) },
            onGear = { onOpenDetail(SettingsDetail.HUMANIZATION) },
        )
        }
        if (editable) {
        ModeFeatureRow(
            label = "ESC / Tab 关闭背包回瞄准",
            checked = tabEscAimEnabled,
            enabled = true,
            onCheckedChange = onSetTabEscAimEnabled,
            onGear = { onOpenDetail(SettingsDetail.ESC_TAB_AIM) },
        )
        ModeFeatureRow(
            label = "M 键开关地图并切光标",
            checked = mapMouseToggleEnabled,
            enabled = true,
            onCheckedChange = onSetMapMouseToggleEnabled,
            onGear = { onOpenDetail(SettingsDetail.MAP_MOUSE) },
        )
        ModeFeatureRow(
            label = "防止大幅甩动导致视角问题",
            checked = mouseGuardEnabled,
            enabled = true,
            onCheckedChange = onSetMouseGuardEnabled,
            onGear = { onOpenDetail(SettingsDetail.MOUSE_GUARD) },
        )
        }
        BasicSettingRow(
            title = "显示与操作",
            desc = "透明度、顶部状态条、按钮大小、指针灵敏度",
            onGear = { onOpenDetail(SettingsDetail.DISPLAY) },
        )
    }
}

@Composable
private fun ModeChip(text: String, selected: Boolean, onClick: () -> Unit) {
    // 选中才有主色边框；未选中只留浅色底，避免「没用到的方案反而更显眼」。
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(50),
        color = if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)
        else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
        border = if (selected) BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary) else null,
    ) {
        Text(
            text,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
            style = MaterialTheme.typography.labelLarge,
            color = if (selected) MaterialTheme.colorScheme.primary
            else MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun ModeAddChip(onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(50),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
    ) {
        Icon(
            Icons.Rounded.Add,
            contentDescription = "添加方案",
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp).size(18.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun ModeFeatureRow(
    label: String,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    onGear: () -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            label,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodyMedium
        )
        IconButton(onClick = onGear) {
            Icon(Icons.Rounded.Settings, contentDescription = "配置")
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            enabled = enabled,
        )
    }
}

@Composable
private fun BasicSettingRow(title: String, desc: String, onGear: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(
                desc,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        IconButton(onClick = onGear) {
            Icon(Icons.Rounded.Settings, contentDescription = "配置")
        }
    }
}

/**
 * 设置页统一分区卡片：标题 + 作用域标签 + 说明，点标题行折叠/展开。
 *
 * 折叠后只保留标题行，避免低频设置（拟人化、兼容、维护）把常用项挤到很下面。
 */
@Composable
private fun SettingsSectionCard(
    title: String,
    scope: SettingsScope = SettingsScope.NONE,
    hint: String = "",
    initiallyExpanded: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    // 用标题做 key：不同分区互不影响，重建页面时保持各自的展开状态。
    var expanded by rememberSaveable(title) { mutableStateOf(initiallyExpanded) }
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expanded = !expanded }
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.primary
                )
                if (scope != SettingsScope.NONE) {
                    Text(
                        modifier = Modifier.padding(start = 8.dp),
                        text = scope.label,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (scope == SettingsScope.PRESET)
                            MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(Modifier.weight(1f))
                Icon(
                    imageVector = Icons.Rounded.KeyboardArrowDown,
                    contentDescription = if (expanded) "收起" else "展开",
                    modifier = Modifier.rotate(if (expanded) 180f else 0f)
                )
            }
            if (hint.isNotBlank()) {
                Text(
                    text = hint,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (expanded) {
                Column(
                    modifier = Modifier.padding(top = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    content()
                }
            }
        }
    }
}

@Composable
fun KeyConfigTextField(
    modifier: Modifier = Modifier,
    title: String,
    value: String,
    onKeyEvent: (KeyEvent) -> Boolean
) {
    val focusRequester = remember { FocusRequester() }
    var hasFocus by remember { mutableStateOf(false) }
    Row {
        Text(
            modifier = modifier
                .fillMaxWidth()
                .weight(1f),
            text = title,
            style = MaterialTheme.typography.titleMedium
        )
        OutlinedCard(border = BorderStroke(
            1.dp,
            // Was Color.Cyan: unreadable on a light dynamic-colour surface.
            color = if (hasFocus) MaterialTheme.colorScheme.primary
            else MaterialTheme.colorScheme.outline
        ),
            modifier = Modifier.clickable { focusRequester.requestFocus() }) {
            Text(
                modifier = Modifier
                    .padding(vertical = 8.dp, horizontal = 16.dp)
                    .focusRequester(focusRequester)
                    .onKeyEvent { onKeyEvent(it) }
                    .onFocusChanged { hasFocus = it.isFocused }
                    .focusable(),
                text = value,
                style = TextStyle(color = LocalContentColor.current),
            )
        }
    }
}

/**
 * 按键辅助：这些开关都跟随「当前预设」，与具体按键绑定无关。
 * 改动先写入 [draft]，点设置页右上角保存时才由调用方一次性写回预设，
 * 这样返回或切换预设时「放弃修改」才能真正放弃。
 */
@Composable
private fun ProfileAssistCard(
    profile: Profile?,
    draft: ProfileAssist,
    onDraftChange: (ProfileAssist) -> Unit,
    title: String = "按键辅助",
    sections: Set<AssistSection> = setOf(
        AssistSection.ASSIST,
        AssistSection.MACROS,
    ),
) {
    var showMacros by remember { mutableStateOf(false) }

    SettingsSectionCard(
        title = title,
        scope = SettingsScope.PRESET,
        hint = if (profile == null) "先在「预设」里选择一个预设"
        else "当前预设：${profile.name} · 改动需点右上角保存",
        initiallyExpanded = true,
    ) {
            if (profile == null) {
                Text(
                    "先在「预设」里选择一个预设，这些辅助会跟随该预设保存。",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                return@SettingsSectionCard
            }
            if (AssistSection.ASSIST in sections) {
            AssistSwitchRow(
                title = "R ↔ 右键（X 换位 / 1、2 归位）",
                desc = "按 X 让 R 与鼠标右键按钮交换位置，按 1、2 任意一个各自归位。交换立即生效、不重建触点，" +
                    "所以不会断触或卡刀；3/4 固定用于近战流程，不参与换位；已换位时再按 X 只当普通按键透传。锁存状态随预设保存，重启后保持。",
                checked = draft.quickSwapEnabled,
                onToggle = {
                    onDraftChange(draft.copy(quickSwapEnabled = !draft.quickSwapEnabled))
                }
            )
            HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
            AssistSwitchRow(
                title = "按 3 切近战（2 → 4 → 3）",
                desc = "按 3 时依次点击 2 → 4 → 3。游戏会按携带情况重排格子：单枪时近战在 2、双枪时在 4、" +
                    "双枪+手枪时在 3，三种布局的近战位在这个固定顺序里都只出现一次，所以最终一定停在近战；" +
                    "点空位不会切走，没有副作用。真正的问题是近战位被点第二次——刀已经在手上时再点同一格，" +
                    "会收回刀、切回主武器 1，所以每轮只点一次。另外请关闭游戏内的「快速切枪」，否则会自动切回主武器。" +
                    "连点延迟在下方区间内随机（默认 20–30ms）；2/3/4 缺任意一个按钮时不接管。",
                checked = draft.tapSequence234Enabled,
                onToggle = {
                    onDraftChange(draft.copy(tapSequence234Enabled = !draft.tapSequence234Enabled))
                }
            )
            if (draft.tapSequence234Enabled) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "连点延迟下限",
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Text("${draft.tapSequence234GapMinMs} ms", style = MaterialTheme.typography.bodyMedium)
                }
                Slider(
                    value = draft.tapSequence234GapMinMs.toFloat().coerceIn(5f, 500f),
                    valueRange = 5f..500f,
                    onValueChange = {
                        val min = it.roundToInt()
                        onDraftChange(
                            draft.copy(
                                tapSequence234GapMinMs = min,
                                tapSequence234GapMaxMs = maxOf(min, draft.tapSequence234GapMaxMs),
                            )
                        )
                    }
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "连点延迟上限",
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Text("${draft.tapSequence234GapMaxMs} ms", style = MaterialTheme.typography.bodyMedium)
                }
                Slider(
                    value = draft.tapSequence234GapMaxMs.toFloat().coerceIn(5f, 500f),
                    valueRange = 5f..500f,
                    onValueChange = {
                        val max = it.roundToInt()
                        onDraftChange(
                            draft.copy(
                                tapSequence234GapMaxMs = max.coerceAtLeast(draft.tapSequence234GapMinMs),
                            )
                        )
                    }
                )
            }
            }
            if (AssistSection.MACROS in sections) {
            AssistSwitchRow(
                title = "快速切枪宏（默认 Alt+9 · 涉及换位）",
                desc = "按触发键执行自定义按键序列（默认内置 G502 快速切枪序列）。中间每一步直接注入触点，" +
                    "跑的过程中不参与 R/右键换位；跑完会自动归位（R / 右键回到初始布局）——" +
                    "这是唯一涉及换位的宏，合盾 / 扇贝盾这类宏即使序列里有 X 也不会动布局；" +
                    "最后一步点 1/2 时，会在切枪动画结束后补点一次同一槽位，确保停在主武器上；最多 128 步。",
                checked = draft.keyMacro.enabled,
                onToggle = {
                    onDraftChange(
                        draft.copy(keyMacro = draft.keyMacro.copy(enabled = !draft.keyMacro.enabled))
                    )
                }
            )
            if (draft.keyMacro.enabled) {
                var showTriggerDialog by remember { mutableStateOf(false) }
                var showStepsDialog by remember { mutableStateOf(false) }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("触发键", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            (if (draft.keyMacro.requireAlt) "Alt + " else "") +
                                keyName(draft.keyMacro.triggerKeyCode),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    TextButton(onClick = { showTriggerDialog = true }) { Text("修改") }
                    TextButton(onClick = { showStepsDialog = true }) {
                        Text("编辑序列（${draft.keyMacro.steps.size} 步）")
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "每步按住时长",
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Text("${draft.keyMacro.holdMs} ms", style = MaterialTheme.typography.bodyMedium)
                }
                Slider(
                    value = draft.keyMacro.holdMs.toFloat().coerceIn(5f, 100f),
                    valueRange = 5f..100f,
                    steps = 18,
                    onValueChange = {
                        onDraftChange(
                            draft.copy(keyMacro = draft.keyMacro.copy(holdMs = it.roundToInt()))
                        )
                    }
                )
                if (showTriggerDialog) {
                    var triggerName by remember { mutableStateOf(keyName(draft.keyMacro.triggerKeyCode)) }
                    var triggerAlt by remember { mutableStateOf(draft.keyMacro.requireAlt) }
                    var triggerError by remember { mutableStateOf(false) }
                    AlertDialog(
                        onDismissRequest = { showTriggerDialog = false },
                        title = { Text("快速切枪触发键") },
                        text = {
                            Column {
                                OutlinedTextField(
                                    value = triggerName,
                                    onValueChange = {
                                        triggerName = it
                                        triggerError = false
                                    },
                                    label = { Text("按键名，如 9、F5、X（1–9 指主键盘左侧数字行）") },
                                    singleLine = true,
                                    isError = triggerError
                                )
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text("需要按住 Alt", modifier = Modifier.weight(1f))
                                    Switch(
                                        checked = triggerAlt,
                                        onCheckedChange = { triggerAlt = it }
                                    )
                                }
                                if (triggerError) {
                                    Text(
                                        "无法识别这个键名",
                                        color = MaterialTheme.colorScheme.error,
                                        style = MaterialTheme.typography.labelSmall
                                    )
                                }
                            }
                        },
                        confirmButton = {
                            TextButton(onClick = {
                                val code = keyCodeForName(triggerName)
                                if (code == null) {
                                    triggerError = true
                                } else {
                                    onDraftChange(
                                        draft.copy(
                                            keyMacro = draft.keyMacro.copy(
                                                triggerKeyCode = code,
                                                requireAlt = triggerAlt
                                            )
                                        )
                                    )
                                    showTriggerDialog = false
                                }
                            }) { Text("保存") }
                        },
                        dismissButton = {
                            TextButton(onClick = { showTriggerDialog = false }) { Text("取消") }
                        }
                    )
                }
                if (showStepsDialog) {
                    var seqText by remember {
                        mutableStateOf(keySequenceToText(draft.keyMacro.steps))
                    }
                    var seqError by remember { mutableStateOf<String?>(null) }
                    AlertDialog(
                        onDismissRequest = { showStepsDialog = false },
                        title = { Text("快速切枪序列") },
                        text = {
                            Column {
                                Text(
                                    "每行 D/U/T/W：D 1 50=按下1等50ms，U 1 50=放开1，T 1 50=点击1，W 50=纯等待；RMB 为鼠标右键，# 开头为注释。1–9 指主键盘左侧数字行，小键盘数字不推荐（NumLock 关闭时可能无效）。",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                OutlinedTextField(
                                    value = seqText,
                                    onValueChange = {
                                        seqText = it
                                        seqError = null
                                    },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(200.dp),
                                    textStyle = MaterialTheme.typography.bodySmall
                                )
                                seqError?.let {
                                    Text(
                                        it,
                                        color = MaterialTheme.colorScheme.error,
                                        style = MaterialTheme.typography.labelSmall
                                    )
                                }
                                TextButton(onClick = {
                                    seqText = keySequenceToText(defaultQuickSwapSteps())
                                    seqError = null
                                }) { Text("载入默认序列") }
                            }
                        },
                        confirmButton = {
                            TextButton(onClick = {
                                val steps = parseKeySequence(seqText)
                                if (steps == null) {
                                    seqError = "格式不对：每行 D/U/T/W，最多 128 步，延迟 0–5000"
                                } else {
                                    onDraftChange(
                                        draft.copy(keyMacro = draft.keyMacro.copy(steps = steps))
                                    )
                                    showStepsDialog = false
                                }
                            }) { Text("保存") }
                        },
                        dismissButton = {
                            TextButton(onClick = { showStepsDialog = false }) { Text("取消") }
                        }
                    )
                }
            }
            KeyMacroSection(
                title = "快速合盾（默认 Alt+8）",
                desc = "按住 V 点一下 X 再松开 V，然后按住 G 点一下 X 再松开 G；每步按住默认 10ms，可单独调整。",
                macro = draft.shieldMacro,
                defaultSteps = { defaultShieldSteps() },
                onChange = { onDraftChange(draft.copy(shieldMacro = it)) }
            )
            KeyMacroSection(
                title = "扇贝盾（默认 Alt+7）",
                desc = "按 1 → G → V → X；每步按住默认 10ms，步骤间隔默认 5ms，都可单独调整。",
                macro = draft.scallopMacro,
                defaultSteps = { defaultScallopSteps() },
                onChange = { onDraftChange(draft.copy(scallopMacro = it)) }
            )
            KeyMacroSection(
                title = "扇贝盾冲刺（默认 Alt+6）",
                desc = "按 1 → G → V → X → 鼠标右键；每步按住默认 10ms，步骤间隔默认 5ms。",
                macro = draft.scallopDashMacro,
                defaultSteps = { defaultScallopDashSteps() },
                onChange = { onDraftChange(draft.copy(scallopDashMacro = it)) }
            )
            HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
            QuickMeleeSection(
                macro = draft.quickMeleeMacro,
                onChange = { onDraftChange(draft.copy(quickMeleeMacro = it)) }
            )
            }
            if (AssistSection.MACROS in sections) {
            HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("点击宏（顺序点位）", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "按顺序依次点击屏幕上的点位，与普通键位绑定互不影响；每条宏可单独设置触发键和各点坐标，" +
                            "适合连续开箱、连点确认这类操作。",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                TextButton(onClick = { showMacros = true }) {
                    Text(if (draft.macros.isEmpty()) "添加" else "编辑（${draft.macros.size}）")
                }
            }
            }
    }

    if (profile == null) return
    if (showMacros) {
        ClickMacrosDialog(
            profile = profile.withAssist(draft),
            onDismiss = { showMacros = false },
            onSave = { onDraftChange(draft.copy(macros = it)) }
        )
    }
}

/** 按键辅助里的一行开关：点整行或右侧 Switch 都能切换。 */
@Composable
private fun AssistSwitchRow(
    title: String,
    desc: String,
    checked: Boolean,
    onToggle: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onToggle() }
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(
                desc,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(checked = checked, onCheckedChange = { onToggle() })
    }
}

/**
 * Card for managing multiple keymap profiles. Each row in the list is a
 * radio + name + (rename, delete) actions; a "+ 新建" button lets the user
 * create a fresh empty profile and immediately switch to it.
 */
@Composable
fun ProfileManagerCard(
    profiles: List<Profile>,
    activeProfileId: String?,
    onCreate: (String) -> Unit,
    onExportAllProfiles: () -> String,
    onSwitch: (String) -> Unit,
    onRename: (String, String) -> Unit,
    onDelete: (String) -> Unit,
    onDuplicate: (String) -> Unit,
    onExport: (String) -> String?,
    onImport: (String) -> String?,
) {
    var showNewDialog by remember { mutableStateOf(false) }
    var showImportDialog by remember { mutableStateOf(false) }
    var newName by remember { mutableStateOf("") }
    var renameTarget by remember { mutableStateOf<Profile?>(null) }
    var renameText by remember { mutableStateOf("") }
    var deleteTarget by remember { mutableStateOf<Profile?>(null) }
    var menuProfile by remember { mutableStateOf<Profile?>(null) }
    var exportText by remember { mutableStateOf<String?>(null) }
    var showImportNotice by remember { mutableStateOf(false) }
    var pendingImport by remember { mutableStateOf<(() -> Unit)?>(null) }

    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var fileError by remember { mutableStateOf<String?>(null) }

    // 导出为文件：预设数据在系统文件选择器里落盘，换设备时拷走这个 JSON 即可。
    val exportAllLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri != null) {
            val json = onExportAllProfiles()
            scope.launch {
                val failure = withContext(Dispatchers.IO) {
                    runCatching {
                        context.contentResolver.openOutputStream(uri)?.use { out ->
                            out.write(json.toByteArray(Charsets.UTF_8))
                        } ?: error("无法打开输出文件")
                    }.exceptionOrNull()?.let { "导出失败：${it.message ?: "无法写入所选文件"}" }
                }
                if (failure != null) fileError = failure
            }
        }
    }

    // 从文件导入：读取 KeySync 导出的 JSON，交给与剪贴板导入相同的校验流程。
    val importFromFileLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            scope.launch {
                val text = withContext(Dispatchers.IO) {
                    runCatching {
                        context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                    }.getOrNull()
                }
                fileError = if (text.isNullOrBlank()) {
                    "读取文件失败：请选择 KeySync 导出的 JSON 文件"
                } else {
                    onImport(text)
                }
            }
        }
    }

    if (showImportNotice) {
        AlertDialog(
            onDismissRequest = {
                showImportNotice = false
                pendingImport = null
            },
            title = { Text("导入提示") },
            text = {
                Text(
                    "预设里的按键位置按「悬浮窗可用区域」的比例保存，不是按手机分辨率。" +
                        "换设备或可用区域比例不同时可能错位，导入后请进编辑态核对位置。"
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    showImportNotice = false
                    val action = pendingImport
                    pendingImport = null
                    action?.invoke()
                }) { Text("继续导入") }
            },
            dismissButton = {
                TextButton(onClick = {
                    showImportNotice = false
                    pendingImport = null
                }) { Text(stringResource(R.string.common_cancel)) }
            }
        )
    }

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = stringResource(R.string.profile_manager_title),
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.primary
                )
                FilledTonalButton(onClick = { showNewDialog = true }) {
                    Icon(Icons.Rounded.Add, contentDescription = null)
                    Spacer(Modifier.widthIn(4.dp))
                    Text(stringResource(R.string.profile_manager_new))
                }
            }
            Text(
                text = stringResource(R.string.profile_manager_hint_hotkey),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                TextButton(onClick = {
                    pendingImport = { showImportDialog = true }
                    showImportNotice = true
                }) {
                    Text(stringResource(R.string.profile_import))
                }
                TextButton(onClick = {
                    pendingImport = { importFromFileLauncher.launch(arrayOf("*/*")) }
                    showImportNotice = true
                }) {
                    Text("从文件导入")
                }
                TextButton(onClick = { exportText = onExportAllProfiles() }) { Text("复制全部预设") }
                TextButton(onClick = { exportAllLauncher.launch("keysync-profiles.json") }) {
                    Text("导出到文件")
                }
            }
            HorizontalDivider()
            // LazyColumn, not Column: with a plain Column the rows overflowed
            // the 320dp cap and profiles past the cut-off were neither visible
            // nor reachable (the parent Column has no scroll modifier).
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 320.dp)
            ) {
                items(items = profiles, key = { it.id }) { profile ->
                    ProfileRow(
                        profile = profile,
                        isActive = profile.id == activeProfileId,
                        canDelete = profiles.size > 1,
                        menuExpanded = menuProfile?.id == profile.id,
                        onMenuClick = { menuProfile = profile },
                        onMenuDismiss = { menuProfile = null },
                        onSwitch = onSwitch,
                        onRename = {
                            renameTarget = profile
                            renameText = profile.name
                        },
                        onDuplicate = { onDuplicate(profile.id) },
                        onExport = { exportText = onExport(profile.id) },
                        onDelete = { deleteTarget = profile }
                    )
                }
            }

            HorizontalDivider()
        }
    }


    if (showNewDialog) {
        val trimmedName = newName.trim()
        // Duplicate names are legal but make the profile list and the hotkey
        // target picker unreadable, so block them up front.
        val isDuplicate = trimmedName.isNotBlank() &&
            profiles.any { it.name.equals(trimmedName, ignoreCase = true) }
        AlertDialog(
            onDismissRequest = { showNewDialog = false; newName = "" },
            title = { Text(stringResource(R.string.profile_manager_new)) },
            text = {
                Column {
                    OutlinedTextField(
                        value = newName,
                        onValueChange = { newName = it },
                        label = { Text(stringResource(R.string.profile_new_name_hint)) },
                        singleLine = true,
                        isError = isDuplicate,
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (isDuplicate) {
                        Text(
                            modifier = Modifier.padding(top = 8.dp),
                            text = stringResource(R.string.settings_profile_name_duplicate),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !isDuplicate,
                    onClick = {
                        onCreate(newName)
                        newName = ""
                        showNewDialog = false
                    }
                ) { Text(stringResource(R.string.key_rebind_confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { showNewDialog = false }) {
                    Text(stringResource(R.string.key_rebind_cancel))
                }
            }
        )
    }

    renameTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            title = { Text(stringResource(R.string.profile_manager_rename)) },
            text = {
                OutlinedTextField(
                    value = renameText,
                    onValueChange = { renameText = it },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    onRename(target.id, renameText)
                    renameTarget = null
                }) { Text(stringResource(R.string.key_rebind_confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { renameTarget = null }) {
                    Text(stringResource(R.string.key_rebind_cancel))
                }
            }
        )
    }

    deleteTarget?.let { target ->
        val fallback = profiles.firstOrNull { it.id != target.id }
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text(stringResource(R.string.profile_manager_delete)) },
            text = {
                Column {
                    Text(stringResource(R.string.settings_profile_delete_message, target.name))
                    // Deleting the active profile silently jumps to another
                    // one, so say which before the user commits.
                    if (target.id == activeProfileId && fallback != null) {
                        Text(
                            modifier = Modifier.padding(top = 8.dp),
                            text = stringResource(
                                R.string.settings_profile_delete_active,
                                fallback.name
                            ),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    onDelete(target.id)
                    deleteTarget = null
                }) { Text(stringResource(R.string.key_rebind_confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { deleteTarget = null }) {
                    Text(stringResource(R.string.key_rebind_cancel))
                }
            }
        )
    }

    if (showImportDialog) {
        ProfileImportDialog(
            onDismiss = { showImportDialog = false },
            onImport = onImport
        )
    }

    exportText?.let { json ->
        ProfileExportDialog(json = json, onDismiss = { exportText = null })
    }

    fileError?.let { message ->
        AlertDialog(
            onDismissRequest = { fileError = null },
            title = { Text("预设文件") },
            text = { Text(message) },
            confirmButton = {
                TextButton(onClick = { fileError = null }) {
                    Text(stringResource(R.string.common_dismiss))
                }
            }
        )
    }


}

/**
 * One profile row: radio + name + active badge + overflow menu.
 *
 * Extracted so the list can be a LazyColumn; the menu callbacks are bound per
 * row so the "which row owns the open menu" state stays in the parent.
 */
@Composable
private fun ProfileRow(
    profile: Profile,
    isActive: Boolean,
    canDelete: Boolean,
    menuExpanded: Boolean,
    onMenuClick: () -> Unit,
    onMenuDismiss: () -> Unit,
    onSwitch: (String) -> Unit,
    onRename: () -> Unit,
    onDuplicate: () -> Unit,
    onExport: () -> Unit,
    onDelete: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onSwitch(profile.id) }
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        RadioButton(
            selected = isActive,
            onClick = { onSwitch(profile.id) }
        )
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(start = 4.dp)
        ) {
            Text(
                text = profile.name,
                style = MaterialTheme.typography.titleMedium
            )
        }
        if (isActive) {
            Text(
                text = stringResource(R.string.profile_manager_active),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary
            )
            Spacer(Modifier.widthIn(8.dp))
        }
        Box {
            IconButton(onClick = onMenuClick) {
                Icon(
                    Icons.Rounded.MoreVert,
                    contentDescription = stringResource(R.string.profile_manager_more)
                )
            }
            DropdownMenu(
                expanded = menuExpanded,
                onDismissRequest = onMenuDismiss
            ) {
                if (!isActive) {
                    DropdownMenuItem(
                        text = { Text("切换到此预设") },
                        onClick = {
                            onMenuDismiss()
                            onSwitch(profile.id)
                        }
                    )
                }
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.profile_manager_rename)) },
                    onClick = {
                        onMenuDismiss()
                        onRename()
                    }
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.profile_duplicate)) },
                    onClick = {
                        onMenuDismiss()
                        onDuplicate()
                    }
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.profile_export)) },
                    onClick = {
                        onMenuDismiss()
                        onExport()
                    }
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.profile_manager_delete)) },
                    enabled = canDelete,
                    onClick = {
                        onMenuDismiss()
                        onDelete()
                    }
                )
            }
        }
    }
}







/** Shows a profile as JSON so it can be copied out and shared or backed up. */
@Composable
fun ProfileExportDialog(json: String, onDismiss: () -> Unit) {
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var saveError by remember { mutableStateOf<String?>(null) }
    val saveFileLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri != null) {
            scope.launch {
                saveError = withContext(Dispatchers.IO) {
                    runCatching {
                        context.contentResolver.openOutputStream(uri)?.use { out ->
                            out.write(json.toByteArray(Charsets.UTF_8))
                        } ?: error("无法打开输出文件")
                    }.exceptionOrNull()?.let { "保存失败：${it.message ?: "无法写入所选文件"}" }
                }
            }
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.profile_export_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = stringResource(R.string.profile_export_hint),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = json,
                    onValueChange = {},
                    readOnly = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 260.dp),
                    textStyle = MaterialTheme.typography.bodySmall
                )
                saveError?.let {
                    Text(
                        text = it,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.error
                    )
                }
                Text(
                    text = "保存为 .json 文件后可以拷到其他设备，在「导入」里选择该文件即可加入。",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = {
            TextButton(onClick = {
                clipboard.setText(AnnotatedString(json))
                onDismiss()
            }) { Text(stringResource(R.string.profile_copy_to_clipboard)) }
        },
        dismissButton = {
            Row {
                TextButton(onClick = { saveFileLauncher.launch("keysync-profile.json") }) {
                    Text("保存为文件")
                }
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.key_rebind_cancel)) }
            }
        }
    )
}

/** Pastes a profile exported by [ProfileExportDialog] and adds it as a new one. */
@Composable
fun ProfileImportDialog(
    onDismiss: () -> Unit,
    onImport: (String) -> String?,
) {
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var text by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    val pickFileLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            scope.launch {
                val loaded = withContext(Dispatchers.IO) {
                    runCatching {
                        context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                    }.getOrNull()
                }
                if (loaded.isNullOrBlank()) {
                    error = "读取文件失败：请选择 KeySync 导出的 JSON 文件"
                } else {
                    text = loaded
                    error = null
                }
            }
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.profile_import_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = stringResource(R.string.profile_import_hint),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it; error = null },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 260.dp),
                    textStyle = MaterialTheme.typography.bodySmall
                )
                error?.let {
                    Text(
                        text = it,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val failure = onImport(text)
                if (failure == null) onDismiss() else error = failure
            }) { Text(stringResource(R.string.profile_import)) }
        },
        dismissButton = {
            Row {
                TextButton(onClick = { pickFileLauncher.launch(arrayOf("*/*")) }) {
                    Text("从文件选择")
                }
                TextButton(onClick = {
                    val pasted = clipboard.getText()?.text.orEmpty()
                    if (pasted.isNotBlank()) {
                        text = pasted
                        error = null
                    }
                }) { Text(stringResource(R.string.profile_paste_from_clipboard)) }
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.key_rebind_cancel)) }
            }
        }
    )
}

/** 一个按键序列宏的通用编辑卡：开关、触发键、按住时长、文本序列。 */
@Composable
private fun KeyMacroSection(
    title: String,
    desc: String,
    macro: KeySeqMacro,
    defaultSteps: () -> List<KeySeqStep>,
    onChange: (KeySeqMacro) -> Unit,
) {
    AssistSwitchRow(
        title = title,
        desc = desc,
        checked = macro.enabled,
        onToggle = { onChange(macro.copy(enabled = !macro.enabled)) }
    )
    if (!macro.enabled) return
    var showTriggerDialog by remember { mutableStateOf(false) }
    var showStepsDialog by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("触发键", style = MaterialTheme.typography.bodyMedium)
            Text(
                (if (macro.requireAlt) "Alt + " else "") + keyName(macro.triggerKeyCode),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        TextButton(onClick = { showTriggerDialog = true }) { Text("修改") }
        TextButton(onClick = { showStepsDialog = true }) {
            Text("编辑序列（${macro.steps.size} 步）")
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            "每步按住时长",
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodyMedium
        )
        Text("${macro.holdMs} ms", style = MaterialTheme.typography.bodyMedium)
    }
    Slider(
        value = macro.holdMs.toFloat().coerceIn(5f, 100f),
        valueRange = 5f..100f,
        steps = 18,
        onValueChange = { onChange(macro.copy(holdMs = it.roundToInt())) }
    )
    if (showTriggerDialog) {
        var triggerName by remember { mutableStateOf(keyName(macro.triggerKeyCode)) }
        var triggerAlt by remember { mutableStateOf(macro.requireAlt) }
        var triggerError by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { showTriggerDialog = false },
            title = { Text("$title 触发键") },
            text = {
                Column {
                    OutlinedTextField(
                        value = triggerName,
                        onValueChange = {
                            triggerName = it
                            triggerError = false
                        },
                        label = { Text("按键名，如 9、F5、X（1–9 指主键盘左侧数字行）") },
                        singleLine = true,
                        isError = triggerError
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("需要按住 Alt", modifier = Modifier.weight(1f))
                        Switch(checked = triggerAlt, onCheckedChange = { triggerAlt = it })
                    }
                    if (triggerError) {
                        Text(
                            "无法识别这个键名",
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.labelSmall
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val code = keyCodeForName(triggerName)
                    if (code == null) {
                        triggerError = true
                    } else {
                        onChange(macro.copy(triggerKeyCode = code, requireAlt = triggerAlt))
                        showTriggerDialog = false
                    }
                }) { Text("保存") }
            },
            dismissButton = {
                TextButton(onClick = { showTriggerDialog = false }) { Text("取消") }
            }
        )
    }
    if (showStepsDialog) {
        var seqText by remember { mutableStateOf(keySequenceToText(macro.steps)) }
        var seqError by remember { mutableStateOf<String?>(null) }
        AlertDialog(
            onDismissRequest = { showStepsDialog = false },
            title = { Text(title) },
            text = {
                Column {
                    Text(
                        "每行 D/U/T/W：D 1 50=按下1等50ms，U 1 50=放开1，T 1 50=点击1，W 50=纯等待；RMB 为鼠标右键，# 开头为注释。1–9 指主键盘左侧数字行，小键盘数字不推荐（NumLock 关闭时可能无效）。",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = seqText,
                        onValueChange = {
                            seqText = it
                            seqError = null
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(200.dp),
                        textStyle = MaterialTheme.typography.bodySmall
                    )
                    seqError?.let {
                        Text(
                            it,
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.labelSmall
                        )
                    }
                    TextButton(onClick = {
                        seqText = keySequenceToText(defaultSteps())
                        seqError = null
                    }) { Text("载入默认序列") }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val steps = parseKeySequence(seqText)
                    if (steps == null) {
                        seqError = "格式不对：每行 D/U/T/W，最多 128 步，延迟 0–5000"
                    } else {
                        onChange(macro.copy(steps = steps))
                        showStepsDialog = false
                    }
                }) { Text("保存") }
            },
            dismissButton = {
                TextButton(onClick = { showStepsDialog = false }) { Text("取消") }
            }
        )
    }
}

/** 快速近战：按住触发键循环「近战键 → 延迟 → 1 号键」。 */
@Composable
private fun QuickMeleeSection(
    macro: QuickMeleeMacro,
    onChange: (QuickMeleeMacro) -> Unit,
) {
    AssistSwitchRow(
        title = "快速近战（默认关闭，按住 Alt+0）",
        desc = "默认关闭，需要时在这里打开。按住触发键时循环执行：点一次「快速近战」映射位置 → 等设定延迟 → 点一次 1 号键；" +
            "松开立即停止。键盘长按的重复事件会被吞掉，不会重复启动，也不会额外注册监听。" +
            "需要先在布局里放好快速近战键和 1 号键的映射。",
        checked = macro.enabled,
        onToggle = { onChange(macro.copy(enabled = !macro.enabled)) }
    )
    if (!macro.enabled) return
    var editTrigger by remember { mutableStateOf(false) }
    var editMelee by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("触发键（按住循环）", style = MaterialTheme.typography.bodyMedium)
            Text(
                (if (macro.requireAlt) "Alt + " else "") + keyName(macro.triggerKeyCode),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        TextButton(onClick = { editTrigger = true }) { Text("修改") }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("快速近战键", style = MaterialTheme.typography.bodyMedium)
            Text(
                keyName(macro.meleeKeyCode) + "（点它对应的映射位置）",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        TextButton(onClick = { editMelee = true }) { Text("修改") }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            "近战键与 1 号键之间的延迟",
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodyMedium
        )
        Text("${macro.delayMs} ms", style = MaterialTheme.typography.bodyMedium)
    }
    Slider(
        value = macro.delayMs.toFloat().coerceIn(20f, 1000f),
        valueRange = 20f..1000f,
        steps = 48,
        onValueChange = { onChange(macro.copy(delayMs = it.roundToInt())) }
    )
    if (editTrigger) {
        KeyNameDialog(
            title = "快速近战触发键",
            initialKeyCode = macro.triggerKeyCode,
            onDismiss = { editTrigger = false },
            onConfirm = {
                onChange(macro.copy(triggerKeyCode = it))
                editTrigger = false
            }
        )
    }
    if (editMelee) {
        KeyNameDialog(
            title = "快速近战键",
            initialKeyCode = macro.meleeKeyCode,
            onDismiss = { editMelee = false },
            onConfirm = {
                onChange(macro.copy(meleeKeyCode = it))
                editMelee = false
            }
        )
    }
}

/** 输入一个键名并解析成 KeyCode；无法识别时就地报错。 */
@Composable
private fun KeyNameDialog(
    title: String,
    initialKeyCode: Int,
    onDismiss: () -> Unit,
    onConfirm: (Int) -> Unit,
) {
    var name by remember { mutableStateOf(keyName(initialKeyCode)) }
    var error by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column {
                OutlinedTextField(
                    value = name,
                    onValueChange = {
                        name = it
                        error = false
                    },
                    label = { Text("按键名，如 5、V、NUM0、F5（1–9 指主键盘数字行，NUM0 为右侧小键盘）") },
                    singleLine = true,
                    isError = error
                )
                if (error) {
                    Text(
                        "无法识别这个键名",
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.labelSmall
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val code = keyCodeForName(name)
                if (code == null) error = true else onConfirm(code)
            }) { Text("保存") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        }
    )
}




/** WASD 单方向偏移系数滑杆（0–200%，100% = 与全局乱线幅度一致）。 */
@Composable
private fun SwayScaleSlider(
    label: String,
    value: Float,
    enabled: Boolean,
    onChange: (Float) -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            label,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodyMedium
        )
        Text("${(value.coerceIn(0f, 2f) * 100).roundToInt()} %")
    }
    Slider(
        enabled = enabled,
        value = value.coerceIn(0f, 2f),
        valueRange = 0f..2f,
        steps = 19,
        onValueChange = onChange,
    )
}