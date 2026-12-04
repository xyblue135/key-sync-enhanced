package com.devoid.keysync.ui

import android.graphics.drawable.Drawable
import android.hardware.input.InputManager
import android.provider.Settings
import android.view.InputDevice
import android.view.MotionEvent
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.BottomAppBar
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.devoid.keysync.AppInfo
import com.devoid.keysync.MainActivityViewModel
import com.devoid.keysync.R
import kotlinx.coroutines.launch

@Composable
fun DualTopBar(
    modifier: Modifier = Modifier,
    isPrimaryVisible: Boolean = true,
    isPrimaryExpanded: Boolean = true,
    primaryContent: @Composable () -> Unit,
    primaryExpandedContent: @Composable () -> Unit,
    secondaryContent: @Composable () -> Unit,
    onClick: () -> Unit
) {
    ElevatedCard(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(max = 300.dp),
        colors = CardDefaults.cardColors(contentColor = MaterialTheme.colorScheme.primary),
        elevation = CardDefaults.cardElevation(defaultElevation = 4.dp),
        shape = CircleShape.copy(CornerSize(30.dp))
    )
    {
        AnimatedContent(
            modifier = Modifier
                .clickable(onClick = onClick)
                .heightIn(min = 55.dp)
                .wrapContentHeight(align = Alignment.CenterVertically)
                .padding(horizontal = 16.dp, vertical = 8.dp),
            targetState = isPrimaryVisible
        ) {
            if (it) {
                Column {
                    primaryContent()
                    AnimatedVisibility(isPrimaryExpanded) {
                        primaryExpandedContent()
                    }
                }
            } else {
                secondaryContent()
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun SelectableAppIcon(
    modifier: Modifier = Modifier,
    icon: Drawable?,
    selected: Boolean = false,
    borderColor: Color = MaterialTheme.colorScheme.primary,
    onLongClick: () -> Unit,
    onClick: () -> Unit
) {
    Box(
        modifier
            .clip(CircleShape.copy(CornerSize(20)))
            .wrapContentSize()
            .border(
                width = if (selected) 3.dp else (-1).dp,
                color = borderColor,
                CircleShape.copy(CornerSize(20))
            )
            .combinedClickable(
                interactionSource = null,
                indication = null,
                onLongClick = onLongClick,
                onClick = onClick
            )
    ) {
        AsyncImage(
            icon,
            contentDescription = null,
            colorFilter = if (selected) ColorFilter.tint(
                borderColor.copy(alpha = 0.2f),
                blendMode = BlendMode.Overlay
            ) else null,
        )
    }
}

/**
 * Grid of app icons.
 *
 * Takes [AppInfo] (package + pre-resolved label) instead of bare package names
 * so the label is not looked up from PackageManager on every recomposition —
 * the add-game sheet re-renders on each keystroke of its search field.
 */
@Composable
fun PackagesLayout(
    modifier: Modifier = Modifier,
    viewModel: MainActivityViewModel,
    apps: List<AppInfo>,
    selected: Set<String> = emptySet(),
    onClick: (AppInfo) -> Unit,
    onLongClick: (AppInfo) -> Unit = {}
) {
    LazyVerticalGrid(
        modifier = modifier,
        columns = GridCells.Adaptive(minSize = 76.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        items(
            items = apps,
            key = { it.packageName }
        ) { app ->
            val icon by produceState<Drawable?>(initialValue = null, key1 = app.packageName) {
                value = viewModel.getPackageIcon(app.packageName)
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                SelectableAppIcon(
                    modifier = Modifier.size(60.dp),
                    icon = icon,
                    selected = app.packageName in selected,
                    onLongClick = { onLongClick(app) },
                    onClick = { onClick(app) }
                )
                Text(
                    app.label,
                    maxLines = 2,
                    textAlign = TextAlign.Center,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(
    modifier: Modifier = Modifier,
    appName: String,
    viewModel: MainActivityViewModel,
    snackbarHostState: SnackbarHostState,
    onNavigateToSettings: () -> Unit,
    onNavigateToReplay: () -> Unit = {},
    onPackageIconClick: (String) -> Unit,
    onApplyPreset: (String, String) -> Unit = { _, _ -> }
) {
    val packages by viewModel.addedPackages.collectAsState()
    val appConfig by viewModel.appConfig.collectAsState()
    val connectedDevices by viewModel.connectedDevices.collectAsState()
    val presets by viewModel.presets.collectAsState()
    // Resolution / dpi, plus the overlay viewport and the active profile's
    // baseline. The last two are what explain a layout that "moved by itself".
    val overlayViewport by viewModel.overlayViewport.collectAsState()
    val layoutBaseline by viewModel.activeLayoutBaseline.collectAsState()
    val uinputEnabled by viewModel.uinputSetting.collectAsState()
    val uinputActive by viewModel.uinputActive.collectAsState()
    val uinputError by viewModel.uinputError.collectAsState()
    val uinputNoFallback by viewModel.uinputNoFallback.collectAsState()
    val shizukuState by viewModel.shizukuState.collectAsState()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    // Selection is keyed by package name. It used to be keyed by list index,
    // which pointed at the wrong app as soon as the list changed.
    var selectedPackages by remember { mutableStateOf<Set<String>>(emptySet()) }
    var isAddSheetVisible by remember { mutableStateOf(false) }
    var devicesExpanded by remember { mutableStateOf(false) }
    var pendingRemoval by remember { mutableStateOf<Set<String>?>(null) }
    var presetTarget by remember { mutableStateOf<String?>(null) }

    val inSelectionMode = selectedPackages.isNotEmpty()

    // Back used to do nothing while items were selected, leaving the user
    // stuck in selection mode with no visible way out.
    BackHandler(enabled = inSelectionMode) {
        selectedPackages = emptySet()
    }

    val apps = remember(packages) {
        packages.map { AppInfo(it, viewModel.getPackageLabel(it)) }
    }

    Scaffold(
        snackbarHost = {
            SnackbarHost(hostState = snackbarHostState)
        },
        topBar = {
            val animatedRotation by animateFloatAsState(
                targetValue = if (devicesExpanded) -90f else 0f,
                label = "rotation"
            )
            DualTopBar(
                modifier = Modifier
                    .windowInsetsPadding(TopAppBarDefaults.windowInsets)
                    .padding(16.dp),
                isPrimaryVisible = !inSelectionMode,
                isPrimaryExpanded = devicesExpanded,
                primaryContent = {
                    Row {
                        Text(
                            stringResource(R.string.main_connected_devices),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.secondary
                        )
                        Spacer(
                            Modifier
                                .fillMaxWidth()
                                .weight(1f)
                        )
                        Text(
                            modifier = Modifier.padding(end = 16.dp),
                            text = stringResource(
                                R.string.main_devices_count,
                                connectedDevices.size
                            ),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.secondary.copy(alpha = 0.5f)
                        )
                        Icon(
                            Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                            modifier = Modifier.rotate(animatedRotation),
                            contentDescription = null
                        )
                    }
                },
                primaryExpandedContent = {
                    if (connectedDevices.isEmpty()) {
                        Text(
                            modifier = Modifier.padding(top = 8.dp, bottom = 8.dp),
                            text = stringResource(R.string.main_no_devices),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        LazyColumn(Modifier.padding(top = 8.dp)) {
                            connectedDevices.forEach { (key, value) ->
                                item(key = key) {
                                    HorizontalDivider()
                                    Row(Modifier.padding(8.dp)) {
                                        Text("•", fontSize = 20.sp, color = Color(0xFF4CAF50))
                                        Text(
                                            value,
                                            Modifier.padding(start = 16.dp),
                                            style = MaterialTheme.typography.bodyLarge,
                                            fontWeight = FontWeight.Medium,
                                            maxLines = 2
                                        )
                                    }
                                }
                            }
                        }
                    }
                },
                secondaryContent = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = { selectedPackages = emptySet() }) {
                            Icon(
                                Icons.Rounded.Close,
                                contentDescription = stringResource(R.string.main_clear_selection)
                            )
                        }
                        Text(
                            stringResource(R.string.main_selected_count, selectedPackages.size),
                            style = MaterialTheme.typography.titleMedium
                        )
                        Spacer(
                            Modifier
                                .fillMaxWidth()
                                .weight(1f)
                        )

                        if (selectedPackages.size == 1) {
                            IconButton(onClick = { presetTarget = selectedPackages.first() }) {
                                Icon(
                                    Icons.Rounded.Settings,
                                    contentDescription = stringResource(R.string.cd_apply_preset),
                                    tint = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                        IconButton(onClick = { pendingRemoval = selectedPackages }) {
                            Icon(
                                Icons.Rounded.Delete,
                                contentDescription = stringResource(R.string.cd_delete_selected),
                                tint = MaterialTheme.colorScheme.error
                            )
                        }
                    }
                }) {
                if (inSelectionMode) {
                    selectedPackages = emptySet()
                } else {
                    devicesExpanded = !devicesExpanded
                }
            }
        },
        bottomBar = {
            BottomAppBar(
                actions = {
                    Text(
                        modifier = Modifier.padding(start = 16.dp),
                        text = appName,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Medium
                    )
                    Spacer(
                        Modifier
                            .fillMaxWidth()
                            .weight(1f)
                    )
                    IconButton(onClick = onNavigateToReplay) {
                        Icon(
                            Icons.Rounded.PlayArrow,
                            contentDescription = stringResource(R.string.replay_open_library)
                        )
                    }
                    IconButton(onClick = onNavigateToSettings) {
                        Icon(
                            Icons.Rounded.Settings,
                            contentDescription = stringResource(R.string.cd_advanced_setting)
                        )
                    }

                    Spacer(Modifier.width(32.dp))
                }, floatingActionButton = {
                    FloatingActionButton(onClick = {
                        isAddSheetVisible = true
                    }) {
                        Icon(
                            Icons.Rounded.Add,
                            contentDescription = stringResource(R.string.cd_add_app)
                        )
                    }
                })
        }
    ) { contentPadding ->
        Column(
            modifier = modifier
                .fillMaxSize()
                .padding(contentPadding)
                .consumeWindowInsets(contentPadding)
        ) {
            DeviceInfoCard(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                viewport = overlayViewport,
                baseline = layoutBaseline,
                onCopied = {
                    scope.launch {
                        snackbarHostState.showSnackbar(
                            context.getString(R.string.device_info_copied)
                        )
                    }
                }
            )
            InjectionFallbackBanner(
                uinputEnabled = uinputEnabled,
                uinputActive = uinputActive,
                uinputError = uinputError,
                uinputNoFallback = uinputNoFallback,
                serviceRunning = overlayViewport != null,
            )
            EnvironmentCheckCard(
                shizukuRunning = shizukuState is MainActivityViewModel.UiState.ShizukuRunning,
                overlayRunning = overlayViewport != null,
                uinputEnabled = uinputEnabled,
                uinputActive = uinputActive,
                uinputError = uinputError,
                uinputNoFallback = uinputNoFallback,
            )
            if (apps.isEmpty()) {
                EmptyGamesHint(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 32.dp)
                )
            } else {
                PackagesLayout(
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp),
                    viewModel = viewModel,
                    apps = apps,
                    selected = selectedPackages,
                    onLongClick = { selectedPackages = selectedPackages + it.packageName },
                    onClick = { app ->
                        if (inSelectionMode) {
                            selectedPackages = if (app.packageName in selectedPackages) {
                                selectedPackages - app.packageName
                            } else {
                                selectedPackages + app.packageName
                            }
                        } else {
                            onPackageIconClick(app.packageName)
                        }
                    })
            }
        }
    }

    if (isAddSheetVisible) {
        AddGameSheet(
            viewModel = viewModel,
            alreadyAdded = packages.toSet(),
            onDismiss = { isAddSheetVisible = false },
            onPick = { app ->
                isAddSheetVisible = false
                val added = viewModel.addPackage(app.packageName)
                val message = if (added) {
                    context.getString(R.string.main_added, app.label)
                } else {
                    context.getString(R.string.main_already_added, app.label)
                }
                scope.launch { snackbarHostState.showSnackbar(message) }
            }
        )
    }

    pendingRemoval?.let { targets ->
        RemoveGamesDialog(
            count = targets.size,
            deletesKeymap = appConfig.deleteDataOnRemove,
            onDismiss = { pendingRemoval = null },
            onConfirm = {
                viewModel.removePackages(targets)
                selectedPackages = emptySet()
                pendingRemoval = null
            }
        )
    }

    presetTarget?.let { packageName ->
        PresetDialog(
            title = stringResource(
                R.string.main_preset_for,
                viewModel.getPackageLabel(packageName)
            ),
            presets = presets,
            onDismiss = { presetTarget = null },
            onApply = { preset ->
                presetTarget = null
                selectedPackages = emptySet()
                onApplyPreset(packageName, preset.id)
            }
        )
    }
}

@Composable
private fun EmptyGamesHint(modifier: Modifier = Modifier) {
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = stringResource(R.string.main_empty_title),
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onSurface
        )
        Text(
            modifier = Modifier.padding(top = 8.dp),
            text = stringResource(R.string.main_empty_hint),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
    }
}

@Composable
private fun RemoveGamesDialog(
    count: Int,
    deletesKeymap: Boolean,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.main_remove_title)) },
        text = {
            Text(
                if (deletesKeymap) {
                    stringResource(R.string.main_remove_message_with_data, count)
                } else {
                    stringResource(R.string.main_remove_message, count)
                }
            )
        },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(stringResource(R.string.common_delete), color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) }
        }
    )
}

/**
 * Full-height sheet listing launchable apps that are not in the launcher yet.
 *
 * The scan runs once in [LaunchedEffect] on a background dispatcher. The old
 * version polled the bottom sheet's settle state and then slept 500 ms before
 * showing anything, which made the sheet feel broken on slower devices.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AddGameSheet(
    viewModel: MainActivityViewModel,
    alreadyAdded: Set<String>,
    onDismiss: () -> Unit,
    onPick: (AppInfo) -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var query by remember { mutableStateOf("") }
    var allApps by remember { mutableStateOf<List<AppInfo>?>(null) }

    LaunchedEffect(Unit) {
        allApps = runCatching { viewModel.loadInstalledApps(alreadyAdded) }
            .getOrDefault(emptyList())
    }

    val filtered = remember(allApps, query) {
        val list = allApps ?: return@remember null
        val needle = query.trim()
        if (needle.isEmpty()) list
        else list.filter {
            it.label.contains(needle, ignoreCase = true) ||
                it.packageName.contains(needle, ignoreCase = true)
        }
    }

    ModalBottomSheet(
        modifier = Modifier.fillMaxHeight(0.92f),
        onDismissRequest = onDismiss,
        sheetState = sheetState
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp)
        ) {
            Text(
                text = stringResource(R.string.main_add_games),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Medium
            )
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 12.dp),
                placeholder = { Text(stringResource(R.string.main_search_hint)) },
                singleLine = true
            )
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(top = 8.dp)
            ) {
                when {
                    filtered == null -> {
                        Column(
                            modifier = Modifier.align(Alignment.Center),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            CircularProgressIndicator()
                            Text(
                                modifier = Modifier.padding(top = 12.dp),
                                text = stringResource(R.string.overlay_loading_apps),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    filtered!!.isEmpty() -> {
                        Text(
                            modifier = Modifier.align(Alignment.Center),
                            text = stringResource(R.string.main_search_no_match),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    else -> {
                        PackagesLayout(
                            viewModel = viewModel,
                            apps = filtered!!,
                            onLongClick = {},
                            onClick = onPick
                        )
                    }
                }
            }
        }
    }
}

/**
 * 注入模式警示：内核 uinput 没起来时，所有输入都会退回 injectInputEvent
 * （deviceId 对不上任何真实设备），检测风险显著升高，必须在首页直接看见。
 */
@Composable
private fun InjectionFallbackBanner(
    uinputEnabled: Boolean,
    uinputActive: Boolean,
    uinputError: String?,
    uinputNoFallback: Boolean,
    serviceRunning: Boolean,
) {
    // 服务没跑起来时 uinput 状态还不可信（可能就是还没初始化），此时不要报“回退”。
    if (!serviceRunning) return
    val requestedButDown = uinputEnabled && !uinputActive
    val fellBack = requestedButDown && !uinputNoFallback
    val blocked = requestedButDown && uinputNoFallback
    val neverEnabled = !uinputEnabled
    if (!fellBack && !blocked && !neverEnabled) return
    val color = if (requestedButDown) Color(0xFFD32F2F) else Color(0xFFEF6C00)
    ElevatedCard(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp),
        colors = CardDefaults.elevatedCardColors(
            containerColor = color.copy(alpha = 0.14f)
        )
    ) {
        Column(Modifier.padding(12.dp)) {
            Text(
                text = when {
                    blocked -> "内核注入不可用 — 已阻止自动回退"
                    fellBack -> "内核注入已回退 — 当前不是真实设备"
                    else -> "内核注入未开启 — 当前走回退路径"
                },
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = color
            )
            Text(
                modifier = Modifier.padding(top = 4.dp),
                text = when {
                    blocked -> "输入已被丢弃，不会退回 injectInputEvent。${uinputError ?: "uinput 建立失败"}。" +
                        "请检查 Shizuku 授权后重新开启，或手动关闭内核注入改走系统注入接口。"
                    fellBack -> "${uinputError ?: "uinput 建立失败"}。现在所有输入都走 injectInputEvent，" +
                        "deviceId 对不上任何真实设备；请检查 Shizuku 授权后重新开启内核级注入。"
                    else -> "现在所有输入都走 injectInputEvent，不是真实设备。建议到设置里开启「内核级注入（uinput）」，" +
                        "并确认 Shizuku 已授权。"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

private data class TouchDeviceInfo(
    val name: String,
    val hasPressure: Boolean,
    val hasSize: Boolean,
)

/**
 * 首页环境检查：点一下向下展开。
 *
 * 只读、无副作用；设备信息在进入页面时枚举一次。
 */
@Composable
private fun EnvironmentCheckCard(
    shizukuRunning: Boolean,
    overlayRunning: Boolean,
    uinputEnabled: Boolean,
    uinputActive: Boolean,
    uinputError: String?,
    uinputNoFallback: Boolean,
) {
    val context = LocalContext.current
    val overlayPermission = remember { Settings.canDrawOverlays(context) }
    // null = 还没扫描过。App 刚打开、悬浮窗服务还没起来时，不能急着下“内核不可用”的结论。
    var devices by remember { mutableStateOf<List<TouchDeviceInfo>?>(null) }

    fun scanDevices() {
        val manager: InputManager? = context.getSystemService(InputManager::class.java)
        devices = if (manager == null) emptyList() else
            manager.inputDeviceIds.toList()
                .mapNotNull { id -> manager.getInputDevice(id) }
                .filter { it.sources and InputDevice.SOURCE_TOUCHSCREEN != 0 }
                .map { device ->
                    TouchDeviceInfo(
                        name = device.name,
                        hasPressure = device.getMotionRange(MotionEvent.AXIS_PRESSURE) != null,
                        hasSize = device.getMotionRange(MotionEvent.AXIS_SIZE) != null,
                    )
                }
    }

    // 服务真正跑起来之后再自动检查一次；未运行时保持“未扫描”，避免误报。
    LaunchedEffect(overlayRunning) {
        if (overlayRunning && devices == null) scanDevices()
    }

    val scanned = devices
    val deviceList = scanned ?: emptyList()
    val duplicateGroups = deviceList.groupBy { it.name }.count { it.value.size > 1 }
    val withPressure = deviceList.count { it.hasPressure }
    val withSize = deviceList.count { it.hasSize }
    val (injectText, injectOk) = when {
        scanned == null && !overlayRunning -> "未扫描" to null
        !uinputEnabled -> "injectInputEvent（未开启内核注入）" to false
        uinputActive -> "内核 uinput（真实设备）" to true
        else -> "已回退 injectInputEvent（高风险）" to false
    }
    var expanded by remember { mutableStateOf(false) }
    val summary = when {
        scanned == null && !overlayRunning -> "未扫描"
        injectOk == false -> "有风险"
        !shizukuRunning -> "Shizuku 未运行"
        else -> "正常"
    }
    ElevatedCard(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp)
    ) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expanded = !expanded }
                    .padding(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "环境检查",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Medium
                )
                Spacer(Modifier.weight(1f))
                Text(
                    text = summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = when (summary) {
                        "正常" -> Color(0xFF2E7D32)
                        "未扫描" -> Color(0xFF9E9E9E)
                        else -> Color(0xFFC62828)
                    }
                )
                Icon(
                    Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                    contentDescription = null,
                    modifier = Modifier
                        .padding(start = 6.dp)
                        .rotate(if (expanded) 90f else 0f)
                )
            }
            AnimatedVisibility(visible = expanded) {
                Column(Modifier.padding(start = 12.dp, end = 12.dp, bottom = 12.dp)) {
                    HorizontalDivider()
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "只读检查，不改变任何配置",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.weight(1f))
                        TextButton(onClick = { scanDevices() }) { Text("重新检查") }
                    }
                    EnvRow("Shizuku", if (shizukuRunning) "运行中" else "未运行", shizukuRunning)
                    EnvRow("悬浮窗权限", if (overlayPermission) "已授权" else "未授权", overlayPermission)
                    EnvRow("悬浮窗服务", if (overlayRunning) "运行中" else "未运行", overlayRunning)
                    EnvRow("注入模式", injectText, injectOk)
                    EnvRow(
                        "uinput 自启",
                        if (uinputEnabled) "已开启（服务启动时自动拉起）" else "未开启",
                        uinputEnabled
                    )
                    EnvRow(
                        "回退策略",
                        if (uinputNoFallback) "禁止自动回退（失败即丢弃）" else "允许自动回退",
                        uinputNoFallback
                    )
                    EnvRow(
                        "触摸屏设备",
                        when {
                            scanned == null -> "未扫描"
                            deviceList.isEmpty() -> "未枚举到"
                            else -> "${deviceList.size} 台" +
                                if (duplicateGroups > 0) "，$duplicateGroups 组同名" else ""
                        },
                        if (scanned == null) null
                        else deviceList.isNotEmpty() && duplicateGroups == 0
                    )
                    EnvRow(
                        "压力/面积上报",
                        when {
                            scanned == null -> "未扫描"
                            deviceList.isEmpty() -> "—"
                            else -> "$withPressure/${deviceList.size} 台有压力，" +
                                "$withSize/${deviceList.size} 台有面积" +
                                if (withPressure == deviceList.size) "" else
                                    "（本机真实面板同样不上报时属正常，不要补齐）"
                        },
                        null
                    )
                    if (uinputError != null && !uinputActive) {
                        Text(
                            modifier = Modifier.padding(top = 4.dp),
                            text = "uinput 错误：$uinputError",
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFFC62828)
                        )
                    }
                    Text(
                        modifier = Modifier.padding(top = 10.dp),
                        text = "检测风险说明",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Medium
                    )
                    EnvNote(
                        "同名设备：虚拟屏与真实屏同名时，游戏用 InputDevice 枚举就能看到两台。" +
                            "纯键鼠全程不碰屏幕时影响小；但同一局里用手点过屏幕，就会同时出现真实 deviceId " +
                            "和虚拟 deviceId 的触摸序列——这是确定性证据，风险最高。"
                    )
                    EnvNote(
                        "能力集：缺少压力/面积上报，部分游戏会比对 getMotionRanges()。" +
                            "不过低端真实屏也可能不上报，单凭这条容易误判，属于中等风险。"
                    )
                    EnvNote(
                        "phys 为空：公开 API 拿不到 phys，基本只有 shell/系统进程能看，" +
                            "且真实设备的 phys 也可能为空或是杂格式，误判风险很高。"
                    )
                    EnvNote(
                        "扩展坞：建议先插好扩展坞和键盘，再打开本软件。反过来的话，插入瞬间可能切换输入设备、" +
                            "抢走悬浮窗焦点，按键会短暂失效；插拔时还不要同时切换 HDMI 输出或分辨率，否则触点会错位。"
                    )
                    if (!deviceList.isEmpty()) {
                        Text(
                            modifier = Modifier.padding(top = 8.dp),
                            text = "触摸设备：" + deviceList.joinToString("；") { it.name },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun EnvRow(label: String, value: String, ok: Boolean?) {
    val dot = when (ok) {
        true -> Color(0xFF2E7D32)
        false -> Color(0xFFC62828)
        null -> Color(0xFF9E9E9E)
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 6.dp),
        verticalAlignment = Alignment.Top
    ) {
        Box(
            Modifier
                .padding(top = 5.dp)
                .size(7.dp)
                .clip(CircleShape)
                .background(dot)
        )
        Text(
            text = label,
            modifier = Modifier
                .padding(start = 8.dp)
                .weight(1f),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.Medium
        )
    }
}

@Composable
private fun EnvNote(text: String) {
    Text(
        modifier = Modifier.padding(top = 6.dp),
        text = "• $text",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}
