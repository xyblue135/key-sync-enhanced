package com.devoid.keysync

import android.Manifest
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.Log
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.EaseIn
import androidx.compose.animation.core.EaseOut
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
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
import androidx.compose.ui.res.stringResource
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.devoid.keysync.MainActivityViewModel.UiState
import com.devoid.keysync.model.UpdateState
import com.devoid.keysync.service.FloatingBubbleService
import com.devoid.keysync.ui.AboutScreen
import com.devoid.keysync.ui.MainScreen
import com.devoid.keysync.ui.ReplayLibraryScreen
import com.devoid.keysync.ui.SettingsScreen
import com.devoid.keysync.ui.theme.KeySyncTheme
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuProvider

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    companion object {
        val INTENT_ACTION_SETTINGS = "navigateToSettings"

        /** 通知栏「打开回放库」：直接落到回放库页面。 */
        const val EXTRA_OPEN_REPLAY = "openReplay"

        /** Package of the Shizuku app: the only place its permission can be granted. */
        const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"
    }

    private val TAG = this::class.simpleName
    private val viewModel: MainActivityViewModel by viewModels()
    private val navigateTo = mutableStateOf<Any?>(null)
    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        intent.action?.let {
            if (it == INTENT_ACTION_SETTINGS) {
                navigateTo.value = SettingsScreen
            }
        }
        if (intent.getBooleanExtra(EXTRA_OPEN_REPLAY, false)) {
            navigateTo.value = ReplayLibraryScreen
        }
        setContent {
            val uiState by viewModel.shizukuState.collectAsStateWithLifecycle()
            val isServiceRunning by FloatingBubbleService.isRunning.collectAsStateWithLifecycle()
            val appConfig by viewModel.appConfig.collectAsStateWithLifecycle()
            val snackbarHostState = remember { SnackbarHostState() }
            val navController = rememberNavController()
            // Stored profiles existed but could not be decoded. Say so instead of
            // silently presenting an empty layout.
            val profilesLoadError by viewModel.profilesLoadError.collectAsStateWithLifecycle()
            LaunchedEffect(profilesLoadError) {
                profilesLoadError?.let {
                    snackbarHostState.showSnackbar(it, duration = SnackbarDuration.Long)
                    viewModel.consumeProfilesLoadError()
                }
            }
            // The overlay is a foreground service; on Android 13+ its
            // notification (the only remaining control surface) stays hidden
            // until POST_NOTIFICATIONS is granted, so ask before starting it.
            var pendingLaunch by remember { mutableStateOf<(() -> Unit)?>(null) }

            // 启动时静默检查一次 GitHub Release；只有发现新版本才弹窗，不打扰。
            val updateState by viewModel.updateState.collectAsStateWithLifecycle()
            var updateDialogDismissed by rememberSaveable { mutableStateOf(false) }
            LaunchedEffect(Unit) { viewModel.checkForUpdates() }
            val notificationPermissionLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.RequestPermission()
            ) { granted ->
                val launch = pendingLaunch
                pendingLaunch = null
                if (granted) launch?.invoke() else showNotificationSettings(snackbarHostState)
            }
            val startPackage: (String) -> Unit = { packageName ->
                // Check again after the permission dialog: the channel may still be blocked.
                val notifications = getSystemService(NotificationManager::class.java)
                val channel = notifications.getNotificationChannel(FloatingBubbleService.CHANNEL_ID)
                if (!NotificationManagerCompat.from(this@MainActivity).areNotificationsEnabled() ||
                    channel?.importance == NotificationManager.IMPORTANCE_NONE) {
                    showNotificationSettings(snackbarHostState)
                } else {
                    val started = viewModel.launchPackage(packageName, packageManager, isServiceRunning)
                    // getLaunchIntentForPackage() returns null for a disabled /
                    // uninstalled app, which used to fail silently with no feedback.
                    if (!started) {
                        viewModel.viewModelScope.launch {
                            snackbarHostState.showSnackbar(
                                getString(
                                    R.string.main_launch_failed,
                                    viewModel.getPackageLabel(packageName)
                                )
                            )
                        }
                    }
                }
            }
            KeySyncTheme {
                NavHost(navController = navController, startDestination = MainScreen,
                    enterTransition = {
                        fadeIn(
                            animationSpec = tween(
                                300, easing = LinearEasing
                            )
                        ) + slideIntoContainer(
                            animationSpec = tween(300, easing = EaseIn),
                            towards = AnimatedContentTransitionScope.SlideDirection.Start
                        )
                    },
                    popExitTransition = {
                        fadeOut(
                            animationSpec = tween(
                                300, easing = LinearEasing
                            )
                        ) + slideOutOfContainer(
                            animationSpec = tween(300, easing = EaseOut),
                            towards = AnimatedContentTransitionScope.SlideDirection.End
                        )
                    }) {
                    composable<MainScreen>(
                        enterTransition = { EnterTransition.None },
                        exitTransition = { ExitTransition.None }) {
                        MainScreen(
                            viewModel = viewModel,
                            snackbarHostState = snackbarHostState,
                            appName = getString(R.string.app_name),
                            onNavigateToSettings = {
                                navController.navigate(route = SettingsScreen)
                            },
                            onNavigateToReplay = {
                                navController.navigate(route = ReplayLibraryScreen)
                            },
                            onPackageIconClick = { packageName ->
                                if (checkUiState(
                                        uiState,
                                        viewModel.viewModelScope,
                                        snackbarHostState
                                    )
                                ) {
                                    val needsNotificationPermission =
                                        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                                            ContextCompat.checkSelfPermission(
                                                this@MainActivity,
                                                Manifest.permission.POST_NOTIFICATIONS
                                            ) != PackageManager.PERMISSION_GRANTED
                                    if (needsNotificationPermission) {
                                        pendingLaunch = { startPackage(packageName) }
                                        notificationPermissionLauncher.launch(
                                            Manifest.permission.POST_NOTIFICATIONS
                                        )
                                    } else {
                                        startPackage(packageName)
                                    }
                                }
                            },
                            onApplyPreset = { packageName, presetId ->
                                val error = viewModel.applyPreset(packageName, presetId)
                                viewModel.viewModelScope.launch {
                                    snackbarHostState.showSnackbar(
                                        error ?: getString(R.string.main_preset_applied)
                                    )
                                }
                            }
                        )
                    }
                    composable<SettingsScreen>(
                        popEnterTransition = { EnterTransition.None }) {
                        val profiles by viewModel.profiles.collectAsStateWithLifecycle()
                        val activeProfileId by viewModel.activeProfileId.collectAsStateWithLifecycle()
                        val wasdHumanization by viewModel.wasdHumanization.collectAsStateWithLifecycle()
                        val keyHumanization by viewModel.keyHumanization.collectAsStateWithLifecycle()
                        val humanizationStrength by viewModel.humanizationStrength.collectAsStateWithLifecycle()
                        val humanizationInterval by viewModel.humanizationInterval.collectAsStateWithLifecycle()
                        val wasdJitterRandomEnabled by viewModel.wasdJitterRandomEnabled.collectAsStateWithLifecycle()
                        val wasdJitterMinMs by viewModel.wasdJitterMinMs.collectAsStateWithLifecycle()
                        val wasdJitterMaxMs by viewModel.wasdJitterMaxMs.collectAsStateWithLifecycle()
                        val wasdSway by viewModel.wasdSway.collectAsStateWithLifecycle()
                        val inputReportHz by viewModel.inputReportHz.collectAsStateWithLifecycle()
                        val blockWasdInCursor by viewModel.blockWasdInCursor.collectAsStateWithLifecycle()
                        val keyShapeRound by viewModel.keyShapeRound.collectAsStateWithLifecycle()
                        val wasdSwayW by viewModel.wasdSwayW.collectAsStateWithLifecycle()
                        val wasdSwayA by viewModel.wasdSwayA.collectAsStateWithLifecycle()
                        val wasdSwayS by viewModel.wasdSwayS.collectAsStateWithLifecycle()
                        val wasdSwayD by viewModel.wasdSwayD.collectAsStateWithLifecycle()
                        val wasdSwayDiagonal by viewModel.wasdSwayDiagonal.collectAsStateWithLifecycle()
                        val wasdTransition by viewModel.wasdTransition.collectAsStateWithLifecycle()
                        val wasdTransitionMs by viewModel.wasdTransitionMs.collectAsStateWithLifecycle()
                        val wasdTransitTremor by viewModel.wasdTransitTremor.collectAsStateWithLifecycle()
                        val wasdHoldTremor by viewModel.wasdHoldTremor.collectAsStateWithLifecycle()
                        val wasdHoldSettleMs by viewModel.wasdHoldSettleMs.collectAsStateWithLifecycle()
                        val wasdCenterJitterPx by viewModel.wasdCenterJitterPx.collectAsStateWithLifecycle()
                        val aimRecenterIntervalMs by viewModel.aimRecenterIntervalMs.collectAsStateWithLifecycle()
                        val aimIdleReanchorMs by viewModel.aimIdleReanchorMs.collectAsStateWithLifecycle()
                        val fireFreeAim by viewModel.fireFreeAim.collectAsStateWithLifecycle()
                        val overlayOpacity by viewModel.overlayOpacity.collectAsStateWithLifecycle()
                        val cursorRenderHz by viewModel.cursorRenderHz.collectAsStateWithLifecycle()
                    val overlaySinkCorner by viewModel.overlaySinkCorner.collectAsStateWithLifecycle()
                    val overlaySinkWidthDp by viewModel.overlaySinkWidthDp.collectAsStateWithLifecycle()
                    val overlaySinkHeightDp by viewModel.overlaySinkHeightDp.collectAsStateWithLifecycle()
                    val uinputEnabled by viewModel.uinputSetting.collectAsStateWithLifecycle()
                    val uinputActive by viewModel.uinputActive.collectAsStateWithLifecycle()
                    val uinputError by viewModel.uinputError.collectAsStateWithLifecycle()
                    val uinputNoFallback by viewModel.uinputNoFallback.collectAsStateWithLifecycle()
                        val statusBarVisible by viewModel.statusBarVisible.collectAsStateWithLifecycle()
                        val mouseJumpThresholdPx by viewModel.mouseJumpThresholdPx.collectAsStateWithLifecycle()
                        val mouseModeLatch by viewModel.mouseModeLatch.collectAsStateWithLifecycle()
                        val screenSizeCacheEnabled by viewModel.screenSizeCacheEnabled.collectAsStateWithLifecycle()
                        val mouseGuardEnabled by viewModel.mouseGuardEnabled.collectAsStateWithLifecycle()
                        val discardDragEnabled by viewModel.discardDragEnabled.collectAsStateWithLifecycle()
                        val discardDragSpeed by viewModel.discardDragSpeed.collectAsStateWithLifecycle()
                        val discardPressHoldMs by viewModel.discardPressHoldMs.collectAsStateWithLifecycle()
                        val mapMouseToggleEnabled by viewModel.mapMouseToggleEnabled.collectAsStateWithLifecycle()
                        val fCursorClickEnabled by viewModel.fCursorClickEnabled.collectAsStateWithLifecycle()
                        val fCursorClickWindowMs by viewModel.fCursorClickWindowMs.collectAsStateWithLifecycle()
                        val tabEscAimEnabled by viewModel.tabEscAimEnabled.collectAsStateWithLifecycle()
                        val tabEscAimDelayMs by viewModel.tabEscAimDelayMs.collectAsStateWithLifecycle()
                        val escAfterTapEnabled by viewModel.escAfterTapEnabled.collectAsStateWithLifecycle()
                        val escAfterTapDelayMs by viewModel.escAfterTapDelayMs.collectAsStateWithLifecycle()
                        val escAfterTapIntervalMs by viewModel.escAfterTapIntervalMs.collectAsStateWithLifecycle()
                        val fScrollControlEnabled by viewModel.fScrollControlEnabled.collectAsStateWithLifecycle()
                        val fScrollSwipePx by viewModel.fScrollSwipePx.collectAsStateWithLifecycle()
                        val fScrollInvert by viewModel.fScrollInvert.collectAsStateWithLifecycle()
                        val fScrollStepDelayMs by viewModel.fScrollStepDelayMs.collectAsStateWithLifecycle()
                        val fScrollUpKeyCode by viewModel.fScrollUpKeyCode.collectAsStateWithLifecycle()
                        val fScrollDownKeyCode by viewModel.fScrollDownKeyCode.collectAsStateWithLifecycle()
                        val playModes by viewModel.playModes.collectAsStateWithLifecycle()
                        val currentPlayModeIndex by viewModel.currentPlayModeIndex.collectAsStateWithLifecycle()
                        // Collected so a change applied outside the save button
                        // (the profile-switch master switch) is reflected
                        // instead of being overwritten by a stale newConfig.
                        val appConfig by viewModel.appConfig.collectAsStateWithLifecycle()
                        SettingsScreen(
                            appConfig = appConfig,
                            profiles = profiles,
                            activeProfileId = activeProfileId,
                            onNavigateBack = navController::popBackStack,
                            onNavigateAbout = { navController.navigate(route = AboutScreen) },
                            onCreateProfile = { viewModel.createProfile(it) },
                            onExportAllProfiles = { viewModel.exportAllProfilesJson() },
                            onSwitchProfile = { viewModel.switchProfile(it) },
                            onRenameProfile = { id, name -> viewModel.renameProfile(id, name) },
                            onDeleteProfile = { viewModel.deleteProfile(it) },
                            onDuplicateProfile = { viewModel.duplicateProfile(it) },
                            onExportProfile = { viewModel.exportProfileJson(it) },
                            onImportProfile = { viewModel.importProfileJson(it) },
                            onSaveProfileAssist = viewModel::saveProfileAssist,
                            wasdHumanization = wasdHumanization,
                            keyHumanization = keyHumanization,
                            humanizationStrength = humanizationStrength,
                            humanizationInterval = humanizationInterval,
                            wasdJitterRandomEnabled = wasdJitterRandomEnabled,
                            wasdJitterMinMs = wasdJitterMinMs,
                            wasdJitterMaxMs = wasdJitterMaxMs,
                            wasdSway = wasdSway,
                            inputReportHz = inputReportHz,
                            blockWasdInCursor = blockWasdInCursor,
                            keyShapeRound = keyShapeRound,
                            onSetInputReportHz = viewModel::setInputReportHz,
                            onSetBlockWasdInCursor = viewModel::setBlockWasdInCursor,
                            onSetKeyShapeRound = viewModel::setKeyShapeRound,
                            wasdSwayW = wasdSwayW,
                            wasdSwayA = wasdSwayA,
                            wasdSwayS = wasdSwayS,
                            wasdSwayD = wasdSwayD,
                            wasdSwayDiagonal = wasdSwayDiagonal,
                            onSetWasdHumanization = viewModel::setWasdHumanization,
                            onSetKeyHumanization = viewModel::setKeyHumanization,
                            onSetHumanizationStrength = viewModel::setHumanizationStrength,
                            onSetHumanizationInterval = viewModel::setHumanizationInterval,
                            onSetWasdJitterRandomEnabled = viewModel::setWasdJitterRandomEnabled,
                            onSetWasdJitterRange = viewModel::setWasdJitterRange,
                            onSetWasdSway = viewModel::setWasdSway,
                            onSetWasdSwayScales = viewModel::setWasdSwayScales,
                            wasdTransition = wasdTransition,
                            wasdTransitionMs = wasdTransitionMs,
                            onSetWasdTransition = viewModel::setWasdTransition,
                            onSetWasdTransitionMs = viewModel::setWasdTransitionMs,
                            wasdTransitTremor = wasdTransitTremor,
                            wasdHoldTremor = wasdHoldTremor,
                            wasdHoldSettleMs = wasdHoldSettleMs,
                            wasdCenterJitterPx = wasdCenterJitterPx,
                            aimRecenterIntervalMs = aimRecenterIntervalMs,
                            aimIdleReanchorMs = aimIdleReanchorMs,
                            fireFreeAim = fireFreeAim,
                            onSetWasdTransitTremor = viewModel::setWasdTransitTremor,
                            onSetWasdHoldTremor = viewModel::setWasdHoldTremor,
                            onSetWasdHoldSettleMs = viewModel::setWasdHoldSettleMs,
                            onSetWasdCenterJitterPx = viewModel::setWasdCenterJitterPx,
                            onSetAimRecenterIntervalMs = viewModel::setAimRecenterIntervalMs,
                            onSetAimIdleReanchorMs = viewModel::setAimIdleReanchorMs,
                            onSetFireFreeAim = viewModel::setFireFreeAim,
                            overlayOpacity = overlayOpacity,
                            onSetOverlayOpacity = viewModel::setOverlayOpacity,
                            cursorRenderHz = cursorRenderHz,
                            onSetCursorRenderHz = viewModel::setCursorRenderHz,
                            overlaySinkCorner = overlaySinkCorner,
                            onSetOverlaySinkCorner = viewModel::setOverlaySinkCorner,
                            overlaySinkWidthDp = overlaySinkWidthDp,
                            overlaySinkHeightDp = overlaySinkHeightDp,
                            onSetOverlaySinkSize = viewModel::setOverlaySinkSize,
                            uinputEnabled = uinputEnabled,
                            uinputActive = uinputActive,
                            uinputError = uinputError,
                            uinputNoFallback = uinputNoFallback,
                            onSetUinputEnabled = viewModel::setUinputEnabled,
                            onSetUinputNoFallback = viewModel::setUinputNoFallback,
                            statusBarVisible = statusBarVisible,
                            onSetStatusBarVisible = viewModel::setStatusBarVisible,
                            mouseJumpThresholdPx = mouseJumpThresholdPx,
                            onSetMouseJumpThreshold = viewModel::setMouseJumpThreshold,
                            mouseModeLatch = mouseModeLatch,
                            onSetMouseModeLatch = viewModel::setMouseModeLatch,
                            screenSizeCacheEnabled = screenSizeCacheEnabled,
                            onSetScreenSizeCache = viewModel::setScreenSizeCache,
                            mouseGuardEnabled = mouseGuardEnabled,
                            onSetMouseGuardEnabled = viewModel::setMouseGuardEnabled,
                            discardDragEnabled = discardDragEnabled,
                            onSetDiscardDragEnabled = viewModel::setDiscardDragEnabled,
                            discardDragSpeed = discardDragSpeed,
                            onSetDiscardDragSpeed = viewModel::setDiscardDragSpeed,
                            discardPressHoldMs = discardPressHoldMs,
                            onSetDiscardPressHoldMs = viewModel::setDiscardPressHoldMs,
                            mapMouseToggleEnabled = mapMouseToggleEnabled,
                            onSetMapMouseToggleEnabled = viewModel::setMapMouseToggleEnabled,
                            fCursorClickEnabled = fCursorClickEnabled,
                            onSetFCursorClickEnabled = viewModel::setFCursorClickEnabled,
                            fCursorClickWindowMs = fCursorClickWindowMs,
                            onSetFCursorClickWindowMs = viewModel::setFCursorClickWindowMs,
                            tabEscAimEnabled = tabEscAimEnabled,
                            onSetTabEscAimEnabled = viewModel::setTabEscAimEnabled,
                            tabEscAimDelayMs = tabEscAimDelayMs,
                            onSetTabEscAimDelayMs = viewModel::setTabEscAimDelayMs,
                            escAfterTapEnabled = escAfterTapEnabled,
                            onSetEscAfterTapEnabled = viewModel::setEscAfterTapEnabled,
                            escAfterTapDelayMs = escAfterTapDelayMs,
                            onSetEscAfterTapDelayMs = viewModel::setEscAfterTapDelayMs,
                            escAfterTapIntervalMs = escAfterTapIntervalMs,
                            onSetEscAfterTapIntervalMs = viewModel::setEscAfterTapIntervalMs,
                            fScrollControlEnabled = fScrollControlEnabled,
                            onSetFScrollControlEnabled = viewModel::setFScrollControlEnabled,
                            fScrollSwipePx = fScrollSwipePx,
                            onSetFScrollSwipePx = viewModel::setFScrollSwipePx,
                            fScrollInvert = fScrollInvert,
                            onSetFScrollInvert = viewModel::setFScrollInvert,
                            fScrollStepDelayMs = fScrollStepDelayMs,
                            onSetFScrollStepDelayMs = viewModel::setFScrollStepDelayMs,
                            fScrollUpKeyCode = fScrollUpKeyCode,
                            fScrollDownKeyCode = fScrollDownKeyCode,
                            onSetFScrollTriggerKeys = viewModel::setFScrollTriggerKeys,
                            playModes = playModes,
                            currentPlayModeIndex = currentPlayModeIndex,
                            onSetCurrentPlayMode = viewModel::setCurrentPlayMode,
                            onUpdatePlayMode = viewModel::updatePlayMode,
                            onAddPlayMode = viewModel::addPlayMode,
                            onStopOverlay = {
                                stopService(
                                    Intent(
                                        this@MainActivity,
                                        FloatingBubbleService::class.java
                                    )
                                )
                            },
                            onSave = {
                                viewModel.saveKeyConfig(it)
                                Toast.makeText(
                                    this@MainActivity,
                                    getString(if (viewModel.canSaveProfiles) R.string.settings_saved
                                        else R.string.profiles_temporary_changes),
                                    Toast.LENGTH_SHORT
                                ).show()
                                // popBackStack, not navigate(MainScreen):
                                // navigating pushed another MainScreen on top,
                                // so the stack grew Main → Settings → Main →
                                // 保存本身不导航：设置页的「保存」按钮保存后自行返回，
                                // 而「保存并切换预设」需要留在设置页继续操作。
                            })
                    }
                    composable<ReplayLibraryScreen> {
                        ReplayLibraryScreen(onNavigateBack = navController::popBackStack)
                    }
                    composable<AboutScreen> {
                        val updateState by viewModel.updateState.collectAsStateWithLifecycle()
                        AboutScreen(
                            onNavigateBack = navController::popBackStack,
                            onOpenGithub = viewModel::openGithub,
                            updateState = updateState,
                            onCheckUpdate = viewModel::checkForUpdates,
                            onOpenRelease = viewModel::openUrl,
                            onInstall = viewModel::downloadAndInstall,
                        )
                    }
                }
                // Ran inside a LaunchedEffect instead of the composition body:
                // a plain `if` re-navigated on every recomposition, stacking a
                // fresh Settings screen each time the overlay sent the intent.
                LaunchedEffect(navigateTo.value) {
                    val target = navigateTo.value ?: return@LaunchedEffect
                    navController.navigate(route = target)
                    navigateTo.value = null
                }

                // 发现新版本时弹窗提示；下载中状态会切换到 Downloading，弹窗自动消失。
                (updateState as? UpdateState.Available)
                    ?.takeIf { !updateDialogDismissed }
                    ?.let { info ->
                        UpdateAvailableDialog(
                            info = info,
                            onInstall = { viewModel.downloadAndInstall() },
                            onDismiss = { updateDialogDismissed = true },
                        )
                    }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.action?.let {
            if (it == INTENT_ACTION_SETTINGS) {
                navigateTo.value = SettingsScreen
            }
        }
        if (intent.getBooleanExtra(EXTRA_OPEN_REPLAY, false)) {
            navigateTo.value = ReplayLibraryScreen
        }
    }

    @Composable
    private fun UpdateAvailableDialog(
        info: UpdateState.Available,
        onInstall: () -> Unit,
        onDismiss: () -> Unit,
    ) {
        AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text("发现新版本 ${info.latest}") },
            text = {
                Text(
                    info.notes.take(700).ifBlank { "此版本没有填写更新说明。" }
                )
            },
            confirmButton = {
                TextButton(onClick = onInstall) { Text("下载并安装") }
            },
            dismissButton = {
                TextButton(onClick = onDismiss) { Text("稍后") }
            },
        )
    }

    private fun showNotificationSettings(snackbarHostState: SnackbarHostState) {
        viewModel.viewModelScope.launch {
            val result = snackbarHostState.showSnackbar(
                getString(R.string.notification_controls_required),
                actionLabel = getString(R.string.permission_action_settings),
                duration = SnackbarDuration.Long,
            )
            if (result == SnackbarResult.ActionPerformed) {
                val channel = getSystemService(NotificationManager::class.java)
                    .getNotificationChannel(FloatingBubbleService.CHANNEL_ID)
                val action = if (channel?.importance == NotificationManager.IMPORTANCE_NONE)
                    Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS else Settings.ACTION_APP_NOTIFICATION_SETTINGS
                startActivity(Intent(action).apply {
                    putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
                    putExtra(Settings.EXTRA_CHANNEL_ID, FloatingBubbleService.CHANNEL_ID)
                })
            }
        }
    }

    private fun checkShizukuPermission(): Boolean {
        val isGranted = if (Shizuku.isPreV11() || Shizuku.getVersion() < 11) {
            ContextCompat.checkSelfPermission(
                this,
                ShizukuProvider.PERMISSION
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        }
        return isGranted
    }

    private fun checkOverlayPermission(): Boolean {
        return Settings.canDrawOverlays(this)
    }

    /**
     * Opens the Shizuku app so the user can actually grant the permission.
     *
     * Shizuku grants its permission from inside its own app (or over ADB), never
     * from another app's "App info" screen. Sending the user to KeySync's own
     * application details — as this used to — is a dead end where the problem
     * cannot be fixed.
     */
    private fun openShizukuApp() {
        val launch = packageManager.getLaunchIntentForPackage(SHIZUKU_PACKAGE)
            ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (launch != null) {
            runCatching { startActivity(launch) }
                .onFailure { Log.w("MainActivity", "could not launch the Shizuku app", it) }
            return
        }
        val details = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
            .setData(Uri.fromParts("package", SHIZUKU_PACKAGE, null))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { startActivity(details) }
            .onFailure { Log.w("MainActivity", "could not open Shizuku app details", it) }
    }

    private fun checkUiState(
        uiState: UiState,
        scope: CoroutineScope,
        snackbarHostState: SnackbarHostState
    ): Boolean {
        when (uiState) {
            UiState.ShizukuNotRunning -> {
                scope.launch {
                    val result = snackbarHostState.showSnackbar(
                        message = getString(R.string.shizuku_not_running),
                        actionLabel = getString(R.string.permission_action_open_shizuku),
                        duration = SnackbarDuration.Long
                    )
                    if (result == SnackbarResult.ActionPerformed) openShizukuApp()
                }
                return false
            }

            is UiState.ShizukuRunning -> {
                if (!checkOverlayPermission()) {
                    scope.launch {
                        val result = snackbarHostState
                            .showSnackbar(
                                message = getString(R.string.permission_needed),
                                actionLabel = getString(R.string.permission_action_settings),
                                duration = SnackbarDuration.Short
                            )
                        if (result == SnackbarResult.ActionPerformed) {
                            val settingIntent =
                                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION)
                            val uri =
                                Uri.fromParts("package", packageName, null)
                            settingIntent.setData(uri)
                            startActivity(settingIntent)
                        }
                    }
                    return false
                }
                if (!checkShizukuPermission()) {
                    if (viewModel.requestShizukuPermission()) {
                        return false
                    }
                    scope.launch {
                        val result = snackbarHostState
                            .showSnackbar(
                                message = getString(R.string.permission_needed),
                                actionLabel = getString(R.string.permission_action_settings),
                                duration = SnackbarDuration.Short
                            )
                        when (result) {
                            SnackbarResult.ActionPerformed -> openShizukuApp()
                            else -> {}
                        }
                    }
                    return false
                }

                return true
            }
        }
    }
}

@Serializable
object MainScreen

@Serializable
object SettingsScreen

@Serializable
object AboutScreen

@Serializable
object ReplayLibraryScreen
