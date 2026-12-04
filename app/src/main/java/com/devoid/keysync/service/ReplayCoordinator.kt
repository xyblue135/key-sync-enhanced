package com.devoid.keysync.service

import android.os.SystemClock
import androidx.compose.ui.geometry.Offset
import com.devoid.keysync.domain.TrajectoryRecorder
import com.devoid.keysync.domain.replay.ReplayEventKind
import com.devoid.keysync.domain.replay.ReplayPlan
import com.devoid.keysync.model.EventInjector
import com.devoid.keysync.model.ReplayEntry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * 回放调度：把回放库里的轨迹按原始时间轴重新注入游戏。
 *
 * 生命周期跟 [FloatingBubbleService] 绑定（[attach] / [detach]），因为注入必须复用
 * 同一个 [EventInjector]，否则两套 EventManager 会各自维护触点集合，注入出重复手指。
 *
 * 回放期间强制暂停映射，避免物理键鼠与录制的触点同时往游戏里送；结束后恢复
 * 用户原来的暂停状态。倒计时和进度通过 [state] 暴露给通知栏与悬浮停止按钮。
 */
object ReplayCoordinator {

    enum class Phase { IDLE, COUNTDOWN, PLAYING }

    data class State(
        val phase: Phase = Phase.IDLE,
        val entryName: String = "",
        val countdownLeftMs: Long = 0L,
        val progressMs: Long = 0L,
        val durationMs: Long = 0L,
        /** 倒计时结束后才发现的问题（如方向变化），由悬浮窗 Toast 提示。 */
        val error: String? = null,
    )

    private var injector: EventInjector? = null
    private var stateManager: FloatingWindowStateManager? = null
    private var scope: CoroutineScope? = null
    private var job: Job? = null
    private var restorePaused = false

    private val _state = MutableStateFlow(State())
    val state = _state.asStateFlow()

    fun attach(
        injector: EventInjector,
        stateManager: FloatingWindowStateManager,
        scope: CoroutineScope,
    ) {
        this.injector = injector
        this.stateManager = stateManager
        this.scope = scope
    }

    fun detach() {
        stop()
        injector = null
        stateManager = null
        scope = null
    }

    val isAvailable: Boolean get() = injector != null && scope != null

    /**
     * 开始回放。返回 null 表示已进入倒计时，否则返回给用户看的中文原因。
     *
     * [countdownMs] 给用户留出切回游戏的时间；0 表示立即开始。
     */
    fun start(entry: ReplayEntry, countdownMs: Long): String? {
        val injector = injector ?: return "悬浮窗未运行"
        val scope = scope ?: return "悬浮窗未运行"
        val sm = stateManager ?: return "悬浮窗未运行"
        if (job?.isActive == true) return "正在回放中"
        if (TrajectoryRecorder.isRecording) return "正在录制，请先停止录制"

        val recording = entry.recording
        val events = ReplayPlan.build(recording)
        if (events.isEmpty()) return "这条录制没有触点"

        restorePaused = sm.mappingPaused.value
        sm.setMappingPaused(true)
        val duration = recording.durationMs.coerceAtLeast(events.last().atMs)
        _state.value = State(
            phase = Phase.COUNTDOWN,
            entryName = entry.name,
            countdownLeftMs = countdownMs,
            durationMs = duration,
        )

        job = scope.launch {
            try {
                val countdownEnd = SystemClock.uptimeMillis() + countdownMs.coerceAtLeast(0L)
                while (isActive) {
                    val left = (countdownEnd - SystemClock.uptimeMillis()).coerceAtLeast(0L)
                    _state.value = _state.value.copy(countdownLeftMs = left)
                    if (left <= 0L) break
                    delay(left.coerceAtMost(100L))
                }
                if (!isActive) return@launch

                // 视口校验必须放在倒计时之后：用户是在竖屏的主界面点“回放”，
                // 倒计时期间才切回横屏游戏。在 start() 里比较必然误报
                // “分辨率或方向已变化”。这里再取一次，并按比例映射坐标，
                // 允许系统栏/测量源带来的少量差异。
                val current = sm.viewportForLayout
                val recordedW = recording.viewportWidth
                val recordedH = recording.viewportHeight
                var scaleX = 1f
                var scaleY = 1f
                if (recordedW > 1f && recordedH > 1f) {
                    scaleX = current.x / recordedW
                    scaleY = current.y / recordedH
                    if (abs(scaleX - scaleY) > 0.02f) {
                        _state.value = State(error = "分辨率或方向已变化，无法回放")
                        return@launch
                    }
                }

                _state.value = _state.value.copy(phase = Phase.PLAYING, countdownLeftMs = 0L)
                injector.clear()
                val startAt = SystemClock.uptimeMillis()
                var lastProgress = 0L

                for (event in events) {
                    if (!isActive) break
                    val target = startAt + event.atMs
                    val wait = target - SystemClock.uptimeMillis()
                    if (wait > 0L) delay(wait)
                    val position = Offset(event.x * scaleX, event.y * scaleY)
                    when (event.kind) {
                        ReplayEventKind.DOWN ->
                            injector.injectPointer(event.pointerId, position, scripted = true)
                        ReplayEventKind.MOVE ->
                            injector.transFormGesture(event.pointerId, position)
                        ReplayEventKind.UP ->
                            injector.releasePointer(event.pointerId, scripted = true)
                    }
                    val elapsed = (SystemClock.uptimeMillis() - startAt).coerceAtMost(duration)
                    if (elapsed - lastProgress >= 200L) {
                        lastProgress = elapsed
                        _state.value = _state.value.copy(progressMs = elapsed)
                    }
                }
                _state.value = _state.value.copy(progressMs = duration)
            } finally {
                // 回放被用户打断时也走这里：取消所有触点并恢复暂停状态。
                runCatching { injector.clear() }
                if (!restorePaused) runCatching { sm.setMappingPaused(false) }
                // 保留倒计时结束后校验失败的原因，交给悬浮窗提示一次。
                _state.value = State(error = _state.value.error)
            }
        }
        return null
    }

    /** 停止回放 / 取消倒计时。 */
    fun stop() {
        job?.cancel()
        job = null
    }
}
