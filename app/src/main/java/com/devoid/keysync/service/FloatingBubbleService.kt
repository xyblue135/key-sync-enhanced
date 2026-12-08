@file:OptIn(kotlinx.coroutines.FlowPreview::class)

package com.devoid.keysync.service

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.ContentValues
import android.content.res.Configuration
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.hardware.input.InputManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.MediaStore
import android.util.Log
import android.widget.Toast
import android.view.MotionEvent
import android.view.InputDevice
import android.view.Gravity
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.constraintlayout.compose.ConstraintLayout
import androidx.constraintlayout.compose.Dimension
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.devoid.keysync.MainActivity
import com.devoid.keysync.R
import com.devoid.keysync.data.local.ReplayStore
import com.devoid.keysync.domain.TrajectoryItemKind
import com.devoid.keysync.domain.TrajectoryItemSnapshot
import com.devoid.keysync.domain.TrajectoryRecorder
import com.devoid.keysync.domain.TrajectoryRecording
import com.devoid.keysync.model.DraggableItem
import com.devoid.keysync.model.ReplayEntry
import com.devoid.keysync.util.keyCodeToString
import com.devoid.keysync.model.DraggableItemType
import com.devoid.keysync.model.TouchMode
import com.devoid.keysync.ui.overlay.KeyVisuals
import com.devoid.keysync.ui.overlay.MacroPointsOverlay
import com.devoid.keysync.ui.overlay.EditToolbar
import com.devoid.keysync.ui.overlay.ItemsContainer
import com.devoid.keysync.ui.overlay.ServiceLifecycleOwner
import com.devoid.keysync.ui.theme.KeySyncTheme
import dagger.Lazy
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.sample
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject
import kotlin.math.roundToInt


@AndroidEntryPoint
class FloatingBubbleService : Service() {
    private val TAG = "FloatingBubbleService"

    @Inject
    lateinit var stateManager: Lazy<FloatingWindowStateManager>

    companion object {
        /**
         * `TOUCH_OCCLUSION_NONE`。AOSP 里为 0；Android 17 的 LayoutParams 已不再
         * 公开声明该常量，只能写字面值。
         */
        private const val TOUCH_OCCLUSION_NONE = 0

        /**
         * 播放态窗口不透明度。必须是极小但**非零**的值：0 会让窗口变成
         * `NOT_VISIBLE` 并失去输入派发能力（实测 ANR）。
         */
        private const val HIDDEN_ALPHA = 0.01f

        /**
         * 播放态把悬浮窗缩到按键包围盒。
         *
         * 遮挡标记只由「窗口可见且与触摸点重叠」决定，与 alpha 无关；缩窗是
         * Android 17 上唯一还能消除 `FLAG_WINDOW_IS_OBSCURED` 的手段。
         * 设为 false 可退回全屏窗口（保光标、但触摸会带遮挡标记）。
         */
        /**
         * 播放态把悬浮窗缩到一个小矩形。
         *
         * **当前停用**：实测缩窗后整个 Compose 内容被塞进几十像素的盒子里，
         * WASD 摇杆的 w/a/s/d 落点由 Compose 实测得出，在这样的小窗口里测出来的
         * 几何全错——按 W 会注入到窗口附近，实际表现是拉出状态栏/导航栏。
         * 要恢复这个功能，必须先把「摇杆几何测量」与「窗口尺寸」解耦。
         */
        private const val COMPACT_WINDOW_IN_PLAY = false

        val INTENT_EXTRA_PACAKAGE = "launchedPackageName"

        /** 前台通知 id 与频道。频道沿用旧的 "channel1"，只更新对外显示名。 */
        private const val NOTIFICATION_ID = 1
        const val CHANNEL_ID = "channel1"

        /** 通知栏 action：全部回投到本 Service，由 onStartCommand 分发。 */
        private const val ACTION_TOGGLE_EDIT = "com.mori.screenhelper.action.TOGGLE_EDIT"
        private const val ACTION_TOGGLE_KEYS = "com.mori.screenhelper.action.TOGGLE_KEYS"
        private const val ACTION_TOGGLE_PAUSE = "com.mori.screenhelper.action.TOGGLE_PAUSE"

    /**
     * 丢失焦点后的重试时刻（ms）。
     *
     * 用手指点一下游戏画面，输入焦点会从悬浮窗转给游戏窗口；不抢回来就会表现为
     * 「触摸一次屏幕之后键鼠全部失效」。系统重新分配焦点有延迟，所以分几次重试。
     */
    private val FOCUS_RECOVERY_DELAYS_MS = longArrayOf(200L, 600L, 1500L)
    /** 瞬时失焦保留状态的时长；超过这个时间仍没焦点才彻底清空输入。 */
    private const val FOCUS_LOSS_CLEAR_DELAY_MS = 1000L
    private const val CAPTURE_WATCHDOG_INTERVAL_MS = 500L
        /** 关闭悬浮窗：与设置页「恢复默认」上方的「关闭悬浮窗」同一行为。 */
        private const val ACTION_CLOSE_OVERLAY = "com.mori.screenhelper.action.CLOSE_OVERLAY"
        private const val ACTION_TOGGLE_TRAJECTORY = "com.mori.screenhelper.action.TOGGLE_TRAJECTORY"
        private const val ACTION_STOP_REPLAY = "com.mori.screenhelper.action.STOP_REPLAY"

        /** 回放库保存/打开通知：与悬浮窗常驻通知分开，避免互相覆盖。 */
        private const val TRAJECTORY_NOTIFICATION_ID = 2
        private const val TRAJECTORY_CHANNEL_ID = "trajectory_replay"

        private val _isRunning = MutableStateFlow(false)
        val isRunning = _isRunning.asStateFlow()
    }

    private val lifecycleOwner = ServiceLifecycleOwner()

    // SupervisorJob: the notification-label observer and the edit-mode observer
    // are siblings. Without it one failing child cancels the other and the
    // notification actions silently stop reflecting the current state.
    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private var containerView: ComposeView? = null
    private var overlayInitialized = false
    private var focusLossClearJob: Job? = null
    private var captureWatchdogView: ComposeView? = null
    private var inputManager: InputManager? = null
    private var inputDeviceListenerRegistered = false
    private val knownInputDevices = HashMap<Int, Int>()
    // 通知刷新监听只允许挂一次：每个通知 action 都会重入 onStartCommand。
    private var notificationObserverStarted = false
    private var trajectoryAutoStopJob: Job? = null
    private val replayStore by lazy { ReplayStore(File(filesDir, "replays")) }
    private val replayPill by lazy { ReplayStopPill(this) { ReplayCoordinator.stop() } }

    /**
     * 播放态每 500ms 检查一次：窗口有焦点但鼠标捕获丢了就主动补。
     * 失焦触发的 200/600/1500ms 重试只覆盖“焦点回来”的瞬间；如果焦点一直在，
     * 但捕获被系统悄悄释放，就会一直收不到鼠标移动。
     */
    private val captureWatchdog = object : Runnable {
        override fun run() {
            val view = captureWatchdogView ?: return
            val sm = stateManager.get()
            if (!sm.isEditMode.value && !sm.mappingPaused.value &&
                view.isAttachedToWindow && view.hasWindowFocus() && !view.hasPointerCapture()
            ) {
                view.requestFocus()
                runCatching { view.requestPointerCapture() }
            }
            if (captureWatchdogView === view) {
                view.postDelayed(this, CAPTURE_WATCHDOG_INTERVAL_MS)
            }
        }
    }

    /**
     * 键鼠热插拔监听：
     * - 键盘被重新枚举时只释放该设备按下的键，避免 W/Shift 卡住；
     * - 鼠标被重新枚举时重置位移基准，避免重连第一帧用旧坐标甩视角；
     * - 不重建 uinput，也不清空另一类设备的状态。
     */
    private val inputDeviceListener = object : InputManager.InputDeviceListener {
        override fun onInputDeviceAdded(deviceId: Int) {
            val device = InputDevice.getDevice(deviceId) ?: return
            knownInputDevices[deviceId] = device.sources
        }

        override fun onInputDeviceRemoved(deviceId: Int) {
            val sources = knownInputDevices.remove(deviceId) ?: return
            val keyboard = sources and InputDevice.SOURCE_KEYBOARD != 0
            val mouse = sources and (
                InputDevice.SOURCE_MOUSE or InputDevice.SOURCE_MOUSE_RELATIVE or
                    InputDevice.SOURCE_TOUCHPAD
                ) != 0
            if (!keyboard && !mouse) return
            if (keyboard) {
                stateManager.get().onKeyboardDeviceRemoved(deviceId)
            }
            if (mouse) {
                stateManager.get().onMouseDeviceRemoved()
            }
            val message = when {
                keyboard && mouse -> R.string.input_keyboard_mouse_lost
                keyboard -> R.string.input_keyboard_lost
                else -> R.string.input_mouse_lost
            }
            Toast.makeText(this@FloatingBubbleService, message, Toast.LENGTH_SHORT).show()
        }

        override fun onInputDeviceChanged(deviceId: Int) {
            val device = InputDevice.getDevice(deviceId) ?: return
            knownInputDevices[deviceId] = device.sources
        }
    }

    private fun registerInputDeviceListener() {
        if (inputDeviceListenerRegistered) return
        val manager = getSystemService(InputManager::class.java) ?: return
        inputManager = manager
        knownInputDevices.clear()
        InputDevice.getDeviceIds().forEach { id ->
            InputDevice.getDevice(id)?.let { knownInputDevices[id] = it.sources }
        }
        manager.registerInputDeviceListener(inputDeviceListener, Handler(Looper.getMainLooper()))
        inputDeviceListenerRegistered = true
    }


    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // 屏幕上的气泡已删除，编辑态 / 按键显隐改由通知栏 action 驱动。
        // 先落状态再建通知，让这一次 startForeground 就带上正确的 action 标签。
        when (intent?.action) {
            ACTION_TOGGLE_EDIT -> stateManager.get().toggleEditMode()
            ACTION_TOGGLE_KEYS -> stateManager.get().toggleKeysVisible()
            ACTION_TOGGLE_PAUSE -> stateManager.get().toggleMappingPaused()
            ACTION_CLOSE_OVERLAY -> {
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_TOGGLE_TRAJECTORY -> toggleTrajectoryRecording()
            ACTION_STOP_REPLAY -> ReplayCoordinator.stop()
        }

        _isRunning.value = true
        val launchedPackageName = intent?.getStringExtra(INTENT_EXTRA_PACAKAGE)
        launchedPackageName?.let {
            stateManager.get().loadButtonsConfig(it)
        }
        val notificationManager = getSystemService(NotificationManager::class.java)
        notificationManager.createNotificationChannel(notificationChannel())
        startForeground(
            NOTIFICATION_ID,
            buildNotification(),
            if (android.os.Build.VERSION.SDK_INT >= 34)
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        )
        observeNotificationState()

        if (lifecycleOwner.lifecycle.currentState == Lifecycle.State.INITIALIZED) {
            lifecycleOwner.performRestore(null)
        }
        lifecycleOwner.handleLifecycleEvent(Lifecycle.Event.ON_START)
        if (!overlayInitialized) {
            overlayInitialized = true
            init()
        }
        return START_NOT_STICKY
    }

    /* ---------- 通知栏（唯一的常驻控制面） ---------- */

    private fun notificationChannel() = NotificationChannel(
        CHANNEL_ID,
        getString(R.string.notification_channel_overlay),
        NotificationManager.IMPORTANCE_LOW
    ).apply {
        description = getString(R.string.notification_channel_overlay_desc)
        setShowBadge(false)
    }

    private fun buildNotification(): Notification {
        val sm = stateManager.get()
        val editLabel = getString(
            if (sm.isEditMode.value) R.string.notification_action_exit_edit
            else R.string.notification_action_edit
        )
        val keysLabel = getString(
            if (sm.keysVisible.value) R.string.notification_action_hide_keys
            else R.string.notification_action_show_keys
        )
        val exitLabel = getString(R.string.notification_action_close)
        val replayState = ReplayCoordinator.state.value
        val replaying = replayState.phase != ReplayCoordinator.Phase.IDLE
        return NotificationCompat.Builder(this, CHANNEL_ID).apply {
            setSmallIcon(R.drawable.ic_launcher_foreground)
            setContentTitle(getString(R.string.app_name))
            setContentText(
                when {
                    replayState.phase == ReplayCoordinator.Phase.COUNTDOWN -> getString(
                        R.string.replay_countdown_notification,
                        ((replayState.countdownLeftMs + 999L) / 1000L).toInt(),
                    )
                    replayState.phase == ReplayCoordinator.Phase.PLAYING -> getString(
                        R.string.replay_progress_notification,
                        formatClock(replayState.progressMs),
                        formatClock(replayState.durationMs),
                    )
                    sm.mappingPaused.value -> getString(R.string.notification_text_paused)
                    else -> getString(R.string.notification_text_overlay_running)
                }
            )
            // HyperOS 上 action 多一个就会把文字压成「关…」甚至空白，所以固定 4 个、
            // 每个标签最多 2 个字：隐藏 / 编辑 / 录制（回放中为停止）/ 退出。
            // 「退出」= 停止前台服务并移除悬浮窗，下次从应用重新启动。
            // 回放库入口只在主界面播放图标和「轨迹已保存」通知里，不放进常驻通知。
            setStyle(NotificationCompat.BigTextStyle())
            setContentIntent(settingsPendingIntent())
            setOngoing(true)
            setSilent(true)
            setOnlyAlertOnce(true)
            setPriority(NotificationCompat.PRIORITY_LOW)
            addAction(0, keysLabel, servicePendingIntent(ACTION_TOGGLE_KEYS, 102))
            addAction(0, editLabel, servicePendingIntent(ACTION_TOGGLE_EDIT, 101))
            if (replaying) {
                addAction(
                    0,
                    getString(R.string.notification_action_stop),
                    servicePendingIntent(ACTION_STOP_REPLAY, 108)
                )
            } else {
                addAction(
                    0,
                    getString(
                        if (TrajectoryRecorder.isRecording) R.string.notification_action_stop
                        else R.string.notification_action_start_trajectory
                    ),
                    servicePendingIntent(ACTION_TOGGLE_TRAJECTORY, 107)
                )
            }
            addAction(0, exitLabel, servicePendingIntent(ACTION_CLOSE_OVERLAY, 106))
        }.build()
    }

    private fun formatClock(ms: Long): String {
        val total = (ms / 1000L).coerceAtLeast(0L)
        return "%d:%02d".format(total / 60L, total % 60L)
    }

    /**
     * 通知栏「录制 / 停止并保存」。
     *
     * 录制会收下所有实际注入的触点（普通按键、WASD、准心、宏、连点、F 滑动等）
     * 以及所有按下的物理键；停止后把整条轨迹写进回放库，不再合成视频。
     */
    private fun toggleTrajectoryRecording() {
        if (TrajectoryRecorder.isRecording) {
            finishTrajectoryRecording()
            return
        }
        if (!TrajectoryRecorder.start()) return
        Toast.makeText(this, R.string.trajectory_started, Toast.LENGTH_SHORT).show()
        refreshOverlayNotification()
        trajectoryAutoStopJob?.cancel()
        trajectoryAutoStopJob = scope.launch {
            delay(TrajectoryRecorder.MAX_DURATION_MS)
            if (TrajectoryRecorder.isRecording) finishTrajectoryRecording()
        }
    }

    private fun finishTrajectoryRecording() {
        trajectoryAutoStopJob?.cancel()
        trajectoryAutoStopJob = null
        val sm = stateManager.get()
        val viewport = sm.viewportForLayout
        val recording = TrajectoryRecorder.stop(viewport.x, viewport.y)
        refreshOverlayNotification()
        if (recording == null || recording.isEmpty) {
            Toast.makeText(this, R.string.trajectory_empty, Toast.LENGTH_SHORT).show()
            return
        }
        val presetName = sm.profiles.value
            .firstOrNull { it.id == sm.activeProfileId.value }
            ?.name
            .orEmpty()
        val now = System.currentTimeMillis()
        val entry = ReplayEntry(
            id = now.toString(),
            name = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(now)),
            createdAt = now,
            presetName = presetName,
            recording = recording,
            items = snapshotTrajectoryLayout(),
        )
        // 落盘在 IO 线程；完成后给一条可点开回放库的通知。
        scope.launch(Dispatchers.IO) {
            val meta = runCatching { replayStore.save(entry) }.getOrNull()
            withContext(Dispatchers.Main) {
                if (meta == null) {
                    Toast.makeText(this@FloatingBubbleService, R.string.replay_save_failed, Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this@FloatingBubbleService, R.string.replay_saved, Toast.LENGTH_SHORT).show()
                    showReplaySavedNotification(meta.name)
                }
            }
        }
    }

    /**
     * 把当前悬浮层布局压成回放用的几何快照。
     *
     * 只读一次 [FloatingWindowStateManager.containerItems]，之后即使退出编辑态或换预设，
     * 后台渲染拿到的仍是录制结束那一刻的按钮位置与大小。
     */
    private fun snapshotTrajectoryLayout(): List<TrajectoryItemSnapshot> {
        val sm = stateManager.get()
        val density = resources.displayMetrics.density
        return sm.containerItems.value.mapNotNull { item ->
            when (item) {
                is DraggableItem.WASDGroup -> TrajectoryItemSnapshot(
                    kind = TrajectoryItemKind.WASD,
                    label = "WASD",
                    centerX = item.center.x,
                    centerY = item.center.y,
                    radiusX = ((item.d.x - item.a.x) / 2f).coerceAtLeast(20f),
                    radiusY = ((item.s.y - item.w.y) / 2f).coerceAtLeast(20f),
                )

                is DraggableItem.VariableKey -> {
                    val size = item.size.takeIf { it > 0 }?.toFloat()
                        ?: (item.customSizeDp * density)
                    val center = item.touchCenter
                        ?: (item.position + Offset(size / 2f, size / 2f))
                    TrajectoryItemSnapshot(
                        kind = TrajectoryItemKind.BUTTON,
                        label = item.keyCode?.keyCodeToString()?.removePrefix("KEYCODE_") ?: "+",
                        centerX = center.x,
                        centerY = center.y,
                        radiusX = size / 2f,
                        radiusY = size / 2f,
                    )
                }

                is DraggableItem.FixedKey -> {
                    val size = item.size.takeIf { it > 0 }?.toFloat()
                        ?: (item.customSizeDp * density)
                    val center = item.touchCenter
                        ?: (item.position + Offset(size / 2f, size / 2f))
                    TrajectoryItemSnapshot(
                        kind = TrajectoryItemKind.BUTTON,
                        label = item.keyCode.keyCodeToString().removePrefix("KEYCODE_"),
                        centerX = center.x,
                        centerY = center.y,
                        radiusX = size / 2f,
                        radiusY = size / 2f,
                    )
                }

                is DraggableItem.CancelableKey -> {
                    val size = item.size.takeIf { it > 0 }?.toFloat()
                        ?: (item.customSizeDp * density)
                    val center = item.cancelTouchCenter
                        ?: (item.position + Offset(size / 2f, size / 2f))
                    TrajectoryItemSnapshot(
                        kind = TrajectoryItemKind.BUTTON,
                        label = item.keyCode?.keyCodeToString()?.removePrefix("KEYCODE_") ?: "?",
                        centerX = center.x,
                        centerY = center.y,
                        radiusX = size / 2f,
                        radiusY = size / 2f,
                    )
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun refreshOverlayNotification() {
        if (!overlayInitialized) return
        if (!canPostNotifications()) return
        runCatching {
            NotificationManagerCompat.from(this).notify(NOTIFICATION_ID, buildNotification())
        }
    }

    /** 录制保存完成后的通知：点一下直接打开回放库。 */
    @SuppressLint("MissingPermission")
    private fun showReplaySavedNotification(name: String) {
        if (!canPostNotifications()) return
        createTrajectoryChannel()
        val pending = replayLibraryPendingIntent()
        val notification = NotificationCompat.Builder(this, TRAJECTORY_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(getString(R.string.replay_saved_title))
            .setContentText(getString(R.string.replay_saved_text, name))
            .setContentIntent(pending)
            .addAction(0, getString(R.string.replay_open_library), pending)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
        runCatching {
            NotificationManagerCompat.from(this).notify(TRAJECTORY_NOTIFICATION_ID, notification)
        }
    }

    /** 打开回放库（MainActivity 里的独立页面）。 */
    private fun replayLibraryPendingIntent(): PendingIntent {
        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(MainActivity.EXTRA_OPEN_REPLAY, true)
        }
        return PendingIntent.getActivity(
            this,
            120,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }

    private fun createTrajectoryChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(TRAJECTORY_CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            TRAJECTORY_CHANNEL_ID,
            getString(R.string.replay_channel_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.replay_channel_desc)
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun canPostNotifications(): Boolean =
        Build.VERSION.SDK_INT < 33 ||
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED

    /**
     * 点击通知正文 → App 设置页。
     *
     * 必须用 getActivity：Android 12+ 的 notification trampoline 限制禁止
     * contentIntent 先跳 Service/Receiver 再 startActivity，那样点击不会拉起界面。
     */
    private fun settingsPendingIntent(): PendingIntent {
        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            action = MainActivity.INTENT_ACTION_SETTINGS
        }
        return PendingIntent.getActivity(
            this,
            100,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
    }

    /**
     * 用 getService（startService 语义）而非 getForegroundService：前者不引入
     * 「5 秒内必须 startForeground」的义务，避免被系统判定超时崩溃。
     */
    private fun servicePendingIntent(action: String, requestCode: Int): PendingIntent {
        val intent = Intent(this, FloatingBubbleService::class.java).apply { this.action = action }
        return PendingIntent.getService(
            this,
            requestCode,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
    }

    /** 编辑态 / 按键显隐 / 提示条显隐变化时刷新通知，让 action 标签与实际状态保持一致。 */
    private fun observeNotificationState() {
        if (notificationObserverStarted) return
        notificationObserverStarted = true
        scope.launch {
            combine(
                stateManager.get().isEditMode,
                stateManager.get().keysVisible,
                stateManager.get().statusBarVisible,
                stateManager.get().mappingPaused
            ) { _, _, _, _ -> Unit }.collect {
                // startForeground 跑过之后才投递，避免「先 notify 后 startForeground」。
                if (!overlayInitialized) return@collect
                if (android.os.Build.VERSION.SDK_INT >= 33 &&
                    checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) !=
                    android.content.pm.PackageManager.PERMISSION_GRANTED) return@collect
                runCatching {
                    NotificationManagerCompat.from(this@FloatingBubbleService)
                        .notify(NOTIFICATION_ID, buildNotification())
                }
            }
        }
    }

    /**
     * 回放状态 → 顶部小按钮 + 常驻通知。
     *
     * 主窗口在播放态是 NOT_TOUCHABLE，所以停止按钮只能放在独立的 overlay 小窗里。
     */
    /** 上一次已提示过的回放错误，避免 collect 重复弹同一个 Toast。 */
    private var lastReplayError: String? = null

    private fun observeReplayState() {
        scope.launch {
            ReplayCoordinator.state.collect { st ->
                // 倒计时结束后才发现的问题（例如方向已变化）：这时用户已经在游戏里，
                // 回放库页面的 Snackbar 看不到，只能靠悬浮窗 Toast 告知。
                st.error?.let { msg ->
                    if (msg != lastReplayError) {
                        lastReplayError = msg
                        Toast.makeText(this@FloatingBubbleService, msg, Toast.LENGTH_LONG).show()
                    }
                }
                if (st.error == null && st.phase != ReplayCoordinator.Phase.IDLE) {
                    lastReplayError = null
                }
                when (st.phase) {
                    ReplayCoordinator.Phase.IDLE -> replayPill.hide()
                    ReplayCoordinator.Phase.COUNTDOWN -> replayPill.show(
                        getString(
                            R.string.replay_pill_countdown,
                            ((st.countdownLeftMs + 999L) / 1000L).toInt(),
                        )
                    )
                    ReplayCoordinator.Phase.PLAYING -> replayPill.show(
                        getString(
                            R.string.replay_pill_playing,
                            formatClock(st.progressMs),
                            formatClock(st.durationMs),
                        )
                    )
                }
                if (overlayInitialized) refreshOverlayNotification()
            }
        }
    }

    /**
     * 声明本窗口不遮挡下层触摸（`TOUCH_OCCLUSION_NONE`）。
     *
     * 实测（Redmi M098FE / Android 17）：全屏悬浮窗存在时，下层窗口收到的每个触摸
     * 事件都带 `FLAG_WINDOW_IS_OBSCURED`（`obs=true`）；窗口不运行时同一面板是
     * `obs=false`。游戏据此就能判定"屏幕上有别的应用在绘制"。
     *
     * 另一条路是把窗口 alpha 置 0，实测确实能消除该标记，但窗口会被标成
     * `NOT_VISIBLE`、不再参与输入派发，系统往它派键盘事件时直接 ANR——映射功能
     * 整个失效。所以改用遮挡模式：窗口照常可见、照常接收键鼠，只是不计入遮挡。
     *
     * `TOUCH_OCCLUSION_NONE` 与 `setTouchOcclusionMode` 都是 `@hide`，
     * 只能反射调用；失败时保持系统默认行为，不影响功能。
     */
    private fun applyTouchOcclusionNone(lp: WindowManager.LayoutParams) {
        val cls = WindowManager.LayoutParams::class.java
        // AOSP 里 TOUCH_OCCLUSION_NONE = 0，但 Android 17 上按常量名反射会抛
        // NoSuchFieldException（该常量已不在 LayoutParams 里公开声明），因此直接传字面值。
        runCatching {
            cls.getDeclaredMethod("setTouchOcclusionMode", Int::class.javaPrimitiveType)
                .apply { isAccessible = true }
                .invoke(lp, TOUCH_OCCLUSION_NONE)
        }.recoverCatching {
            // setter 也不可用时退回直接写私有字段，再不行就放弃（保持系统默认）。
            cls.getDeclaredField("mTouchOcclusionMode").apply { isAccessible = true }
                .setInt(lp, TOUCH_OCCLUSION_NONE)
        }.onFailure {
            Log.w(TAG, "touch occlusion mode unavailable on this build; overlay will occlude touches", it)
        }
    }

    private fun init() {

        // 回放复用正常映射的注入器；服务销毁时 detach，避免留下还在跑的任务。
        ReplayCoordinator.attach(
            injector = stateManager.get().replayInjector,
            stateManager = stateManager.get(),
            scope = scope,
        )
        observeReplayState()

        // 屏幕上只保留按键容器这一个窗口（气泡已删除，控制入口收进通知栏）。
        // FLAG_LAYOUT_NO_LIMITS let this window be laid out larger than, or
        // offset from, the visible screen. The Compose tree then measured
        // whatever rectangle it was handed and every button coordinate was
        // expressed against that phantom space -- in landscape the left strip
        // fell outside it, so anything dragged there was drawn clipped. The
        // window is MATCH_PARENT, so the flag bought nothing and only broke the
        // coordinate space.
        val baseLP = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        )
        baseLP.gravity = Gravity.START or Gravity.TOP
        // 悬浮窗的 title 会出现在 dumpsys window 与无障碍窗口列表里。默认值是该
        // 进程的包名/类名，等于把身份直接写进窗口属性；这里换成中性的描述。
        runCatching { baseLP.title = getString(R.string.overlay_window_title) }
        applyTouchOcclusionNone(baseLP)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            // Without this the window is inset around a display cutout, which
            // reintroduces the same unreachable strip on the cutout side.
            baseLP.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            // 明确不拟合任何系统栏 inset。否则窗口在某些启动时序下（例如刚装完更新、
            // 状态栏还显示时创建）会被整体下移一个状态栏高度，看起来就是「布局往下偏」；
            // 重启后状态栏已隐藏、窗口从 0 开始，所以重启又能恢复。
            baseLP.fitInsetsTypes = 0
            baseLP.fitInsetsSides = 0
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            baseLP.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }

        val itemsContainerLP = WindowManager.LayoutParams()
        itemsContainerLP.copyFrom(baseLP)
        // MIUI 等系统即使关闭 inset 拟合，也可能把 MATCH_PARENT 悬浮窗整体下移几像素；
        // 直接用物理屏幕像素铺满，避免映射按键整体被顶下来。
        applyWindowRect(itemsContainerLP, targetWindowRect())

        val sm = stateManager.get()
        containerView =
            getItemsContainerView(
                onRemove = { id ->
                    sm.removeItem(id)
                },
                onUpdateKeyCode = { id, newKeyCode, touchMode ->
                    sm.updateFixedKeyCode(id, newKeyCode, touchMode)
                },
                onUpdateVariableKeyCode = { id, newKeyCode, touchMode ->
                    sm.updateVariableKeyCode(id, newKeyCode, touchMode)
                },
                onUpdateItemSize = { id, sizeDp ->
                    sm.updateItemSize(id, sizeDp)
                },
            )

        scope.launch {
            combine(
                stateManager.get().isEditMode,
                stateManager.get().mappingPaused,
                stateManager.get().hideOverlayInPlay,
            ) { edit, paused, hide -> Triple(edit, paused, hide) }
                .collect { (expanded, paused, hide) ->
                itemsContainerLP.apply {
                    applyWindowRect(this, targetWindowRect())
                    // 窗口 alpha 固定 1.0。
                    //
                    // 之前尝试用它压到 0.01 来降低遮挡，但实测 alpha 对
                    // FLAG_WINDOW_IS_OBSCURED 没有任何影响（0.8 / 0.01 都是 true，
                    // 只有压到 0 变 NOT_VISIBLE 才消掉，代价是失去输入派发并 ANR），
                    // 反而把光标圆圈和按键一起变得看不见。
                    alpha = 1f
                }
                when {
                    // 暂停映射：窗口完全不可触摸、也不可聚焦，触控与键盘都穿透到当前应用。
                    // 必须连 FLAG_NOT_FOCUSABLE 一起加：只加 NOT_TOUCHABLE 时窗口仍持有
                    // 输入焦点，物理键盘的按键照样被本窗口吃掉——这就是「用键盘时手机
                    // 剪切板（Ctrl+C/V）用不了」的原因，暂停期间要能正常打字/粘贴。
                    // 同时释放指针捕获，否则鼠标事件仍会被本窗口截走。
                    paused -> {
                        itemsContainerLP.flags =
                            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        stateManager.get().windowManager.updateViewLayout(
                            containerView,
                            itemsContainerLP
                        )
                        containerView?.clearFocus()
                        containerView?.releasePointerCapture()
                    }
                    expanded -> {
                        itemsContainerLP.flags =
                            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        stateManager.get().windowManager.updateViewLayout(
                            containerView,
                            itemsContainerLP
                        )
                        // 展开（编辑态）：先释放指针捕获（编辑态要能触摸拖动按钮），再等
                        // updateViewLayout 生效后重新请求键盘焦点。顺序不能反——先
                        // requestFocus 再 releasePointerCapture 会把刚请求到的焦点冲掉，
                        // 导致 View 层 setOnKeyListener 收不到按键（按钮绑定一直是「+」）。
                        // requestFocus 用 post 延后到 layout 更新之后，再补一次兜底。
                        containerView?.releasePointerCapture()
                        stateManager.get().clearActivePointers()
                        containerView?.post { containerView?.requestFocus() }
                        containerView?.postDelayed({ containerView?.requestFocus() }, 150)
                        // 从通知栏进编辑态时通知栏正在收起，可能还要再抢一次焦点。
                        containerView?.postDelayed({ containerView?.requestFocus() }, 500)
                    }
                    else -> {
                        itemsContainerLP.flags =
                            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        stateManager.get().windowManager.updateViewLayout(
                            containerView,
                            itemsContainerLP
                        )
                        containerView?.requestFocus()
                        containerView?.requestPointerCapture()
                    }
                }
            }
        }
        stateManager.get().windowManager.addView(containerView, itemsContainerLP)
        // 若用户此前启用了内核级注入，服务重启后自动重建虚拟输入设备。
        // UI_DEV_CREATE 之后约 1 秒 InputReader 才会枚举到，这段空窗期内事件会被丢弃，
        // 因此放在后台线程启动，不阻塞悬浮层创建。
        if (stateManager.get().uinputSetting.value) {
            Thread({
                runCatching { stateManager.get().startUinput() }
            }, "uinput-boot").apply { isDaemon = true }.start()
        }
        // 输入接收窗的停靠角/尺寸改动后立刻重排（只在播放态生效，编辑态保持全屏）。
        scope.launch {
            combine(
                stateManager.get().overlaySinkCorner,
                stateManager.get().overlaySinkWidthDp,
                stateManager.get().overlaySinkHeightDp,
            ) { corner, w, h -> Triple(corner, w, h) }.collect {
                if (stateManager.get().isEditMode.value) return@collect
                itemsContainerLP.apply { applyWindowRect(this, targetWindowRect()) }
                runCatching {
                    stateManager.get().windowManager.updateViewLayout(
                        containerView,
                        itemsContainerLP,
                    )
                }
            }
        }
        // 窗口 alpha 固定 1.0：实测 alpha 对 FLAG_WINDOW_IS_OBSCURED 无影响
        // （0.8 与 0.01 都是 true，只有 0 会消掉但窗口变 NOT_VISIBLE 并失去输入派发），
        // 压低 alpha 只是让光标圆圈和按键一起看不见。
        itemsContainerLP.alpha = 1f
        containerView?.postDelayed({
            containerView?.requestFocus()
            if (!stateManager.get().isEditMode.value) {
                containerView?.requestPointerCapture()
            }
        }, 1000)
    }


    /** 用物理屏幕像素铺满悬浮窗，绕过 OEM 对系统栏 inset 的额外下移。 */
    private fun fillPhysicalDisplay(lp: WindowManager.LayoutParams) {
        applyWindowRect(lp, physicalScreenRect())
    }

    /** 物理屏幕矩形（含旋转后的宽高），坐标原点为屏幕左上角。 */
    private fun physicalScreenRect(): android.graphics.Rect {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds
            android.graphics.Rect(bounds)
        } else {
            @Suppress("DEPRECATION")
            val metrics = resources.displayMetrics
            android.graphics.Rect(0, 0, metrics.widthPixels, metrics.heightPixels)
        }
    }

    private fun applyWindowRect(lp: WindowManager.LayoutParams, rect: android.graphics.Rect) {
        lp.width = rect.width()
        lp.height = rect.height()
        lp.x = rect.left
        lp.y = rect.top
    }

    /**
     * 播放态窗口应占据的矩形。
     *
     * 实测（Redmi M098FE / Android 17）：**只要悬浮窗是"可见"且与触摸点重叠**，
     * 下层窗口的每个触摸事件就会带 `FLAG_WINDOW_IS_OBSCURED`；alpha 从 0.8 改到
     * 0.01 都不影响，改成 0 虽然消掉标记，但窗口会变 `NOT_VISIBLE` 并失去输入
     * 派发能力（实测 ANR）。Android 17 又移除了 `TOUCH_OCCLUSION_NONE`，无法
     * 显式声明不遮挡。
     *
     * 因此唯一有效的杠杆是几何：播放态把窗口缩到「所有按键的包围盒 + 内边距」，
     * 让窗口不与屏幕其它位置的触摸点重叠。编辑态仍然铺满全屏（要能拖到任意位置）。
     *
     * 代价：光标圆圈画在同一个窗口里，跟到包围盒外会被裁掉。
     */
    private fun targetWindowRect(): android.graphics.Rect {
        val screen = physicalScreenRect()
        if (!COMPACT_WINDOW_IN_PLAY) return screen
        // 编辑态必须全屏：按钮要能拖到任意位置。
        if (stateManager.get().isEditMode.value) return screen

        val sm = stateManager.get()
        val density = resources.displayMetrics.density
        val w = (sm.overlaySinkWidthDp.value * density).toInt().coerceIn(1, screen.width())
        val h = (sm.overlaySinkHeightDp.value * density).toInt().coerceIn(1, screen.height())
        val corner = sm.overlaySinkCorner.value
        val left = if (corner == 0 || corner == 2) screen.left else screen.right - w
        val top = if (corner == 0 || corner == 1) screen.top else screen.bottom - h
        return android.graphics.Rect(left, top, left + w, top + h)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun getItemsContainerView(
        onRemove: (Int) -> Unit,
        onUpdateKeyCode: (Int, Int, TouchMode?) -> Unit,
        onUpdateVariableKeyCode: (Int, Int, TouchMode?) -> Unit,
        onUpdateItemSize: (Int, Float) -> Unit,
    ): ComposeView {
        val composeView = ComposeView(this)
        // Measure the actual overlay viewport, including changes from rotation/insets.
        composeView.addOnLayoutChangeListener { view, _, _, _, _, _, _, _, _ ->
            view.post {
                if (!view.isAttachedToWindow) return@post
                val wm = getSystemService(WindowManager::class.java)
                // 预期矩形：播放态是按键包围盒，编辑态/关闭缩窗时是全屏。
                val target = targetWindowRect()

                // 只在「宽高和原点都已经稳定」之后才把视口交给 StateManager。
                // updateViewLayout 只是请求系统重排，同一帧读到的仍是旧值；
                // 旧值会让上边缘按钮按缩小后的视口被投影压平，进而写进预设。
                fun publishWhenStable(attempt: Int) {
                    if (!view.isAttachedToWindow) return
                    val origin = IntArray(2)
                    view.getLocationOnScreen(origin)
                    val stable = view.width == target.width() &&
                        view.height == target.height() &&
                        origin[0] == target.left && origin[1] == target.top
                    // 6 次 × 50ms 还没稳定就按实际值兜底，避免完全不更新。
                    if (stable || attempt >= 6) {
                        // 视口始终按物理屏幕上报：播放态窗口可能只是按键包围盒，
                        // 但坐标与鼠标活动范围都以整屏为基准，缩了视口会把
                        // 活动范围/落点一起压小。只有原点是窗口真实的左上角。
                        val screen = physicalScreenRect()
                        stateManager.get().onOverlayFrame(
                            screen.width(),
                            screen.height(),
                            androidx.compose.ui.geometry.Offset(
                                origin[0].toFloat(), origin[1].toFloat()
                            ),
                        )
                    } else {
                        view.postDelayed({ publishWhenStable(attempt + 1) }, 50L)
                    }
                }

                val origin = IntArray(2)
                view.getLocationOnScreen(origin)
                val needsHeal = view.width != target.width() || view.height != target.height() ||
                    origin[0] != target.left || origin[1] != target.top
                if (needsHeal) {
                    // 自愈：旋转、OEM inset 或按键布局变化导致窗口与预期矩形不符时重排。
                    val lp = containerView?.layoutParams as? WindowManager.LayoutParams
                    if (lp != null) {
                        applyWindowRect(lp, targetWindowRect())
                        wm.updateViewLayout(containerView, lp)
                    }
                }
                publishWhenStable(0)
            }
        }
        composeView.layoutParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        )
        composeView.setContent {
            KeySyncTheme {
                val draggableItems by stateManager.get().containerItems.collectAsState()
                val itemsContainerOpacity by stateManager.get().overlayOpacity.collectAsState()
                val isEditMode by stateManager.get().isEditMode.collectAsState()
                val normalTouchMode by stateManager.get().normalTouchMode.collectAsState()
                val cancelableTouchMode by stateManager.get().cancelableTouchMode.collectAsState()
                val isShootingMode by stateManager.get().isShootingMode.collectAsState()
                val cursorRenderHz by stateManager.get().cursorRenderHz.collectAsState()
                // 光标显示按自定义刷新率采样，逻辑坐标仍全速更新，避免每个鼠标事件都重绘全屏层。
                val pointerOffsetFlow = stateManager.get().pointerOffset
                val pointerOffset by remember(pointerOffsetFlow, cursorRenderHz) {
                    pointerOffsetFlow.sample(1000L / cursorRenderHz.coerceIn(15, 240))
                }.collectAsState(initial = stateManager.get().currentPointerOffset())
                val keysConfig by stateManager.get().keysConfig.collectAsState()
                val keysVisible by stateManager.get().keysVisible.collectAsState()
                val advancedVisible by stateManager.get().advancedVisible.collectAsState()
                val mappingPaused by stateManager.get().mappingPaused.collectAsState()
                // 按键遮罩形状是全局持久化设置，但绘制在 Compose 里：这里订阅一次，
                // 让 KeyVisuals 的圆形/方形开关跟着设置变。
                KeyVisuals.round = stateManager.get().keyShapeRound.collectAsState().value
                val statusBarVisible by stateManager.get().statusBarVisible.collectAsState()
                val pendingBindId by stateManager.get().pendingVariableKeyBind.collectAsState()
                val pressedKeys by stateManager.get().pressedKeys.collectAsState()
                val wheelCursor by stateManager.get().wheelCursor.collectAsState()
                val lastInput by stateManager.get().lastInputLabel.collectAsState()
                val profiles by stateManager.get().profiles.collectAsState()
                val activeId by stateManager.get().activeProfileId.collectAsState()
                val mouseAreaCenter by stateManager.get().mouseAreaCenter.collectAsState()
                val mouseAreaHalf by stateManager.get().mouseAreaHalf.collectAsState()
                val landingAreaCenter by stateManager.get().landingAreaCenter.collectAsState()
                val landingAreaHalf by stateManager.get().landingAreaHalf.collectAsState()
                val aimIdleReanchorMs by stateManager.get().aimIdleReanchorMs.collectAsState()
                val aimRecenterMode by stateManager.get().aimRecenterMode.collectAsState()
                val wasdCenterJitterPx by stateManager.get().wasdCenterJitterPx.collectAsState()
                val overlayOrigin by stateManager.get().overlayOriginFlow.collectAsState()
                val shootingAreaDraft by stateManager.get().shootingAreaDraft.collectAsState()
                val areaDraft by stateManager.get().areaDraft.collectAsState()
                val areaDraftTarget by stateManager.get().areaDraftTarget.collectAsState()
                Box {
                    // 光标：用半透明触摸指示圈代替箭头，视觉上更接近"手指触点"。
                    if (!isEditMode && !mappingPaused && !isShootingMode && wheelCursor == null) {
                        val diameter = 26.dp
                        val radiusPx = with(LocalDensity.current) { (diameter / 2).toPx() }
                        Box(
                            modifier = Modifier
                                .offset {
                                    IntOffset(
                                        (pointerOffset.x - radiusPx).toInt(),
                                        (pointerOffset.y - radiusPx).toInt()
                                    )
                                }
                                .size(diameter)
                                .background(Color.White.copy(alpha = 0.16f), CircleShape)
                                .border(1.5.dp, Color.White.copy(alpha = 0.85f), CircleShape)
                        )
                    }
                    if (!isEditMode && itemsContainerOpacity == 0f)
                        return@Box//do not compose if user set overlay opacity to 0
                    val keysLayerVisible = isEditMode || keysVisible
                    val advancedLayerVisible = isEditMode || advancedVisible
                    if ((keysLayerVisible || advancedLayerVisible) && !mappingPaused) {
                        val activeProfile = profiles.firstOrNull { it.id == activeId }
                        val hasShootingToggle = draggableItems.any {
                            it is DraggableItem.FixedKey && it.type == DraggableItemType.SHOOTING_MODE
                        }
                        ItemsContainer(
                            Modifier.alpha(if (isEditMode) 1f else itemsContainerOpacity),
                            appConfig = keysConfig,
                            editing = isEditMode,
                            onItemMeasured = { stateManager.get().updateMeasuredPosition(it) },
                            containerItems = draggableItems,
                            onRemove = onRemove,
                            onUpdateKeyCode = onUpdateKeyCode,
                            onUpdateVariableKeyCode = onUpdateVariableKeyCode,
                            onUpdateCancelableKeyCode = { id, newKeyCode, touchMode ->
                                stateManager.get().updateCancelableKeyCode(id, newKeyCode, touchMode)
                            },
                            onUpdateItemSize = onUpdateItemSize,
                            pendingBindId = pendingBindId,
                            onBindConsumed = { stateManager.get().consumePendingVariableKeyBind() },
                            onKeyCaptureChanged = { listener ->
                                stateManager.get().keyCaptureListener = listener
                            },
                            pressedKeys = pressedKeys,
                            onRequestFocus = { composeView.post { composeView.requestFocus() } },
                            extraTapPoints = profiles.firstOrNull { it.id == activeId }
                                ?.extraTapPoints.orEmpty(),
                            onAddExtraTapPoint = { stateManager.get().addExtraTapPoint(it) },
                            onMoveExtraTapPoint = { keyCode, index, point ->
                                stateManager.get().moveExtraTapPoint(keyCode, index, point)
                            },
                            onRemoveExtraTapPoint = { keyCode, index ->
                                stateManager.get().removeExtraTapPoint(keyCode, index)
                            },
                            onClearExtraTapPoints = { stateManager.get().clearExtraTapPoints(it) },
                            discardPoint = profiles.firstOrNull { it.id == activeId }?.let { p ->
                                val x = p.discardX
                                val y = p.discardY
                                if (x != null && y != null) androidx.compose.ui.geometry.Offset(x, y) else null
                            },
                            onMoveDiscardPoint = { stateManager.get().moveDiscardPoint(it) },
                            // 没有 ` 按钮时不再显示「光标落点」圆圈：空预设里这只是一个
                            // 无法对应任何功能的悬浮标记。
                            cursorSpawn = if (hasShootingToggle || activeProfile?.cursorSpawnX != null)
                                stateManager.get().cursorSpawnPoint() else null,
                            onMoveCursorSpawn = { stateManager.get().moveCursorSpawn(it) },
                            onResetCursorSpawn = { stateManager.get().resetCursorSpawn() },
                            mouseMoveAreaCenter = if (hasShootingToggle && mouseAreaHalf > 0f)
                                mouseAreaCenter - overlayOrigin else null,
                            mouseMoveAreaHalf = mouseAreaHalf,
                            landingAreaCenter = if (hasShootingToggle && landingAreaHalf > 0f)
                                landingAreaCenter - overlayOrigin else null,
                            landingAreaHalf = landingAreaHalf,
                            mouseAreaPolygon = activeProfile?.mouseAreaPoints.orEmpty(),
                            landingAreaPolygon = activeProfile?.landingAreaPoints.orEmpty(),
                            onMouseAreaChange = { center, half ->
                                stateManager.get().setMouseArea(center + overlayOrigin, half)
                            },
                            onLandingAreaChange = { center, half ->
                                stateManager.get().setLandingArea(center + overlayOrigin, half)
                            },
                            areaDraft = areaDraft,
                            areaDraftTarget = areaDraftTarget,
                            onAreaDraftTap = { stateManager.get().addAreaDraftPoint(it) },
                            onUndoAreaPoint = { stateManager.get().undoAreaDraftPoint() },
                            onClearAreaDraft = { stateManager.get().clearAreaDraft() },
                            onFinishAreaDrawing = { stateManager.get().finishAreaDrawing() },
                            onCancelAreaDrawing = { stateManager.get().cancelAreaDrawing() },
                            onStartAreaDrawing = { stateManager.get().beginAreaDrawing(it) },
                            onClearArea = { stateManager.get().clearArea(it) },
                            aimIdleReanchorMs = aimIdleReanchorMs,
                            onAimIdleReanchorMsChange = { ms ->
                                stateManager.get().setAimIdleReanchorMs(ms)
                            },
                            aimRecenterMode = aimRecenterMode,
                            onAimRecenterModeChange = { mode ->
                                stateManager.get().setAimRecenterMode(mode)
                            },
                            wasdCenterJitterPx = wasdCenterJitterPx,
                            shootingArea = profiles.firstOrNull { it.id == activeId }
                                ?.shootingAreaPoints.orEmpty(),
                            shootingAreaDraft = shootingAreaDraft,
                            onStartShootingAreaDrawing = {
                                stateManager.get().beginShootingAreaDrawing()
                            },
                            onShootingAreaTap = { stateManager.get().addShootingAreaDraftPoint(it) },
                            onUndoShootingAreaPoint = {
                                stateManager.get().undoShootingAreaDraftPoint()
                            },
                            onClearShootingAreaDraft = { stateManager.get().clearShootingAreaDraft() },
                            onFinishShootingArea = { stateManager.get().finishShootingAreaDrawing() },
                            onCancelShootingArea = { stateManager.get().cancelShootingAreaDrawing() },
                            onClearShootingArea = { stateManager.get().clearShootingArea() },
                            normalTouchMode = normalTouchMode,
                            cancelableTouchMode = cancelableTouchMode,
                            // 滚轮操控已改为「光标位置全屏生效」，不再使用左右锚点。
                            showKeys = keysLayerVisible,
                            showAdvancedMarkers = advancedLayerVisible,
                        )
                        // 顶部状态提示条：预设名 · 模式 · 最近输入。
                        // 通知栏的「隐藏提示」action 只关这一行，不影响按键容器。
                        if (!isEditMode && statusBarVisible) {
                            val toggle = draggableItems.filterIsInstance<DraggableItem.FixedKey>()
                                .firstOrNull { it.type == DraggableItemType.SHOOTING_MODE }
                            val mode = if (isShootingMode) "射击模式" else if (toggle == null)
                                "光标模式 · 请添加视角按钮" else
                                "光标模式 · 按 ${toggle.keyCode.keyCodeToString()} 开启射击"
                            val activeName = profiles.firstOrNull { it.id == activeId }?.name.orEmpty()
                            Text("$activeName · $mode · $lastInput", color = Color.White, fontSize = 12.sp,
                                modifier = Modifier.align(Alignment.TopCenter)
                                    .background(Color.Black.copy(alpha = 0.65f)))
                        }
                    }
                    // 编辑态操作条。非编辑态完全不渲染 —— 游戏时屏幕上不会有任何常驻控件。
                    if (isEditMode) {
                        MacroPointsOverlay(
                            macros = profiles.firstOrNull { it.id == activeId }?.macros.orEmpty(),
                            onMove = { macro, step, x, y -> stateManager.get().updateMacroPoint(macro, step, x, y) },
                            onDragFinished = { stateManager.get().saveMacroPoints() },
                        )
                        EditToolbar(
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .padding(8.dp),
                            keysVisible = keysVisible,
                            statusBarVisible = statusBarVisible,
                            onToggleKeysVisible = { stateManager.get().toggleKeysVisible() },
                            onToggleStatusBarVisible = { stateManager.get().toggleStatusBarVisible() },
                            onToggleEditMode = { stateManager.get().toggleEditMode() },
                            onCancelEdits = { stateManager.get().cancelEditMode() },
                            onAddItem = { stateManager.get().addNewItem(it) },
                            onAddDiscardPoint = { stateManager.get().addDiscardPoint() },
                        )
                    }
                }
            }
        }
        composeView.setViewTreeLifecycleOwner(lifecycleOwner)
        composeView.setViewTreeSavedStateRegistryOwner(lifecycleOwner)
        composeView.isFocusable = true
        composeView.isClickable = true
        composeView.isFocusableInTouchMode = true
        composeView.post {
            composeView.setOnCapturedPointerListener { _, motionEvent ->
                stateManager.get().onMouseEvent(motionEvent)
            }
        }
        composeView.setOnGenericMotionListener { _, event ->
            if (event.isFromSource(InputDevice.SOURCE_MOUSE) ||
                event.isFromSource(InputDevice.SOURCE_MOUSE_RELATIVE)) {
                stateManager.get().onMouseEvent(event)
            } else false
        }
        fun recoverPointerCapture() {
            composeView.post {
                if (composeView.isAttachedToWindow && composeView.hasWindowFocus() &&
                    !stateManager.get().isEditMode.value && !composeView.hasPointerCapture()) {
                    composeView.requestFocus()
                    composeView.requestPointerCapture()
                }
            }
        }
        /**
         * 焦点被抢走后主动抢回来。
         *
         * 用手指点一下游戏画面，输入焦点会从悬浮窗转到游戏窗口——之后 View 层的
         * `setOnKeyListener` 收不到任何按键，表现就是「触摸一次屏幕，键鼠就失灵」。
         * 编辑态/暂停态不做这件事（那时本来就该让出焦点）。
         *
         * 重试 3 次（200/600/1500ms）：系统在触摸后重新分配焦点有延迟，只抢一次往往
         * 抢不过。窗口是 NOT_TOUCHABLE，抢焦点不会吞掉游戏需要的触摸。
         */
        fun scheduleFocusRecovery() {
            FOCUS_RECOVERY_DELAYS_MS.forEach { delayMs ->
                composeView.postDelayed({
                    val sm = stateManager.get()
                    if (!sm.isEditMode.value && !sm.mappingPaused.value &&
                        composeView.isAttachedToWindow && !composeView.hasWindowFocus()
                    ) {
                        composeView.requestFocus()
                        runCatching { composeView.requestPointerCapture() }
                    }
                }, delayMs)
            }
        }
        composeView.viewTreeObserver.addOnWindowFocusChangeListener { focused ->
            if (!focused) {
                // Tab/ESC 打开游戏 UI 时焦点可能短暂切走。先保留按键和射击状态，
                // 1s 后仍没焦点才清空；否则 clearActivePointers 会把刚恢复的射击
                // 模式又关掉，表现成“人能跑、鼠标不能转视角”。
                composeView.releasePointerCapture()
                scheduleFocusRecovery()
                focusLossClearJob?.cancel()
                focusLossClearJob = scope.launch {
                    delay(FOCUS_LOSS_CLEAR_DELAY_MS)
                    if (!composeView.hasWindowFocus()) {
                        stateManager.get().clearActivePointers()
                    }
                }
            } else {
                focusLossClearJob?.cancel()
                focusLossClearJob = null
                if (stateManager.get().isEditMode.value) {
                    // 从通知栏进编辑态时，通知栏收起的过程中可能抢走焦点。编辑态
                    // 一旦丢焦点，View 层 setOnKeyListener 就收不到按键（按钮一直显示
                    // ＋）；而 recoverPointerCapture 只在非编辑态恢复，所以这里补一次。
                    composeView.requestFocus()
                    composeView.releasePointerCapture()
                    stateManager.get().clearActivePointers()
                } else {
                    recoverPointerCapture()
                }
            }
        }
        composeView.setOnKeyListener { _, _, event ->
            val handled = stateManager.get().onKeyEvent(event)
            if (event.action == android.view.KeyEvent.ACTION_DOWN && event.repeatCount == 0)
                recoverPointerCapture()
            handled
        }
        // Catch touch events injected by screen-mirror / keymapper apps
        // (e.g. 熊猫映射 / Scrcpy / GameKeyboard) so a PC mouse forwarded
        // through them can still drive the game. Only active when the user
        // has opted in via Settings -> "Screen Mirror Compat Mode".
        composeView.setOnTouchListener { _, motionEvent ->
            // Editing must receive the entire gesture, even when a drag leaves
            // the button hit area or screen-mirror compatibility is enabled.
            if (stateManager.get().isEditMode.value) {
                val sm = stateManager.get()
                if (sm.keyCaptureListener != null && motionEvent.isFromSource(InputDevice.SOURCE_MOUSE) &&
                    motionEvent.actionMasked == MotionEvent.ACTION_DOWN &&
                    motionEvent.buttonState and (MotionEvent.BUTTON_TERTIARY or MotionEvent.BUTTON_BACK or MotionEvent.BUTTON_FORWARD) != 0) {
                    return@setOnTouchListener sm.onMouseEvent(motionEvent)
                }
                return@setOnTouchListener false
            }
            if (motionEvent.isFromSource(InputDevice.SOURCE_MOUSE) ||
                motionEvent.isFromSource(InputDevice.SOURCE_MOUSE_RELATIVE)) {
                return@setOnTouchListener stateManager.get().onMouseEvent(motionEvent)
            }
            false
        }
        captureWatchdogView = composeView
        composeView.postDelayed(captureWatchdog, CAPTURE_WATCHDOG_INTERVAL_MS)
        registerInputDeviceListener()
        return composeView
    }

    override fun onBind(p0: Intent?): IBinder? {
        return null
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // 旋转/分屏会改变屏幕尺寸，丢掉鼠标路径缓存的尺寸，下次事件重新测量。
        stateManager.get().invalidateScreenSizeCache()
    }

    override fun onDestroy() {
        _isRunning.value = false
        overlayInitialized = false
        focusLossClearJob?.cancel()
        captureWatchdogView?.removeCallbacks(captureWatchdog)
        captureWatchdogView = null
        if (inputDeviceListenerRegistered) {
            inputManager?.unregisterInputDeviceListener(inputDeviceListener)
            inputDeviceListenerRegistered = false
        }
        trajectoryAutoStopJob?.cancel()
        ReplayCoordinator.detach()
        replayPill.hide()
        if (TrajectoryRecorder.isRecording) TrajectoryRecorder.stop(0f, 0f)
        removeAllViews()
        stateManager.get().onDestroy()
        lifecycleOwner.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
        scope.cancel()
        super.onDestroy()
    }

    private fun removeAllViews() {
        containerView?.let {
            stateManager.get().windowManager.removeViewImmediate(it)
        }
    }

}