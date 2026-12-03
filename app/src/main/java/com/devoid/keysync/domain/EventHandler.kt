package com.devoid.keysync.domain

import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.nativeKeyCode
import com.devoid.keysync.domain.injection.InputCadence
import com.devoid.keysync.domain.injection.IntervalSampler
import com.devoid.keysync.domain.injection.LandingAnchor
import com.devoid.keysync.domain.injection.WheelOrbit
import com.devoid.keysync.model.AreaMath
import com.devoid.keysync.model.ClickMacro
import com.devoid.keysync.model.AppConfig
import com.devoid.keysync.model.DraggableItem
import com.devoid.keysync.model.DraggableItemType
import com.devoid.keysync.model.EventInjector
import com.devoid.keysync.model.KeyMap
import com.devoid.keysync.model.KeymapType
import com.devoid.keysync.model.MultiModeTouchHandler
import com.devoid.keysync.data.mapping.MappingConflictDetector
import com.devoid.keysync.model.TouchMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random
import java.util.concurrent.Executors

/** WASD 过渡/抖动专用单线程，避免和历史 Main 调度抢帧。 */
private val motionDispatcher = Executors
    .newSingleThreadExecutor { runnable ->
        Thread(runnable, "KeySyncMotion").apply { isDaemon = true }
    }
    .asCoroutineDispatcher()


private const val MASK_W = 1 shl 0
private const val MASK_A = 1 shl 1
private const val MASK_S = 1 shl 2
private const val MASK_D = 1 shl 3
// 疾跑修饰位（Shift）。与 W/A/S/D 方向位一起组成 wasdMask 的键，
// 例如 MASK_W or MASK_SPRINT 表示“向左前方疾跑”。
private const val MASK_SPRINT = 1 shl 9

// Internal bindings must never live in Android's KeyEvent namespace.  The old
// values (32/64/128/256) are all valid Android key codes, so a real keyboard
// key could silently alias a joystick/mouse binding.  Use a negative namespace
// for virtual devices instead.  Stored legacy mouse codes are migrated by
// FloatingWindowStateManager.
const val KEYCODE_WASD = -10_001
const val KEYCODE_LMC = -10_002
const val KEYCODE_RMC = -10_003
const val KEYCODE_MMC = -10_004


private fun keyToWasdMask(keyCode: Int): Int = when (keyCode) {
    Key.W.nativeKeyCode -> MASK_W
    Key.A.nativeKeyCode -> MASK_A
    Key.S.nativeKeyCode -> MASK_S
    Key.D.nativeKeyCode -> MASK_D
    else -> 0
}

private fun keyToSprintMask(keyCode: Int): Int = when (keyCode) {
    KeyEvent.KEYCODE_SHIFT_LEFT, KeyEvent.KEYCODE_SHIFT_RIGHT -> MASK_SPRINT
    else -> 0
}

class EventHandler(
    private val eventInjector: EventInjector
) {

    // Macro touches use a separate logical id and never recursively synthesize keyboard events.
    private val macroPointerId = 1_000_000
    /** 点击宏在独立线程上调度，避免大量步骤和主线程的悬浮层重绘抢帧。 */
    private val macroThread = HandlerThread("key-sync-macro").apply { start() }
    private val macroHandler = Handler(macroThread.looper)
    private val macroRunner = ClickMacroRunner(
        schedule = { delay, action -> macroHandler.postDelayed(action, delay.coerceAtLeast(0L)) },
        down = { position -> eventInjector.injectPointer(macroPointerId, scriptedLanding(position), scripted = true) },
        up = { eventInjector.releasePointer(macroPointerId, scripted = true) },
    )
    private var macros = emptyList<ClickMacro>()
    private var macroViewport = Offset.Zero
    private var macroOrigin = Offset.Zero
    private val scrollPulse = TapPulse(schedule = { delay, action -> mainHandler.postDelayed({ action() }, delay) })

    // 连按落点使用独立触点号段：不与宏、普通按键、摇杆的 pointer id 冲突。
    private val extraTapPointerBase = 1_200_000
    private var extraTapCursor = 0
    private val extraTapPulse = TapPulse(schedule = { delay, action -> mainHandler.postDelayed({ action() }, delay) })
    private var extraTapSequenceJob: Job? = null
    /** 序列当前按下、尚未抬起的触点；取消时要显式释放，避免留下幽灵手指。 */
    private var extraTapInFlightPointer: Int? = null

    /** 取消 ESC 批量落点序列（关闭功能或重建映射时）。 */
    fun cancelExtraTapSequence() {
        extraTapSequenceJob?.cancel()
        extraTapSequenceJob = null
        // 协程的 finally 可能在稍后才执行；这里先同步释放，避免新序列复用同一号段时
        // 出现「上一条的按下还没抬起、下一条又按下」的错乱。
        extraTapInFlightPointer?.let { eventInjector.releasePointer(it, scripted = true) }
        extraTapInFlightPointer = null
    }

    /**
     * 按键松开后的批量落点：先等 [initialDelayMs]，再依次点击 [points]，
     * 每次按下保持 45–95ms，间隔 [intervalMs]。本体按键映射不受影响。
     *
     * [onFinished] 只在全部落点正常跑完时回调；序列被取消（快速连按、切预设、
     * 关功能）时不回调，由新的调用方自己负责后续动作。
     */
    fun tapExtraPointsSequential(
        points: List<Offset>,
        initialDelayMs: Long,
        intervalMs: Long,
        onFinished: (() -> Unit)? = null,
    ) {
        cancelExtraTapSequence()
        if (points.isEmpty()) return
        extraTapSequenceJob = humanizeScope.launch {
            try {
                delay(initialDelayMs.coerceAtLeast(0L))
                for ((index, position) in points.withIndex()) {
                    if (!isActive) return@launch
                    val pointer = extraTapPointerBase + (extraTapCursor++ % 8)
                    extraTapInFlightPointer = pointer
                    // 每个落点单独采样：连按多个落点时不会每次都落在同一像素。
                    eventInjector.injectPointer(pointer, scriptedLanding(position), scripted = true)
                    delay(sampleMacroHoldDuration().coerceIn(30L, 200L))
                    if (extraTapInFlightPointer == pointer) {
                        eventInjector.releasePointer(pointer, scripted = true)
                        extraTapInFlightPointer = null
                    }
                    if (index != points.lastIndex) delay(intervalMs.coerceAtLeast(0L))
                }
                onFinished?.invoke()
            } finally {
                // 被取消时也要抬起当前触点，否则它会一直按在屏幕上。
                extraTapInFlightPointer?.let {
                    eventInjector.releasePointer(it, scripted = true)
                    extraTapInFlightPointer = null
                }
            }
        }
    }

    /** 在指定屏幕坐标补一次点击（连按落点）。不阻塞按键路径，抬起时刻由 TapPulse 采样。 */
    fun tapExtraPoint(position: Offset) {
        val pointer = extraTapPointerBase + (extraTapCursor++ % 8)
        extraTapPulse.tap(
            pointer,
            down = { eventInjector.injectPointer(pointer, scriptedLanding(position), scripted = true) },
            up = { eventInjector.releasePointer(pointer, scripted = true) },
        )
    }

    /**
     * 在指定屏幕坐标快速点两下（光标模式下 F 键）。
     *
     * 复用同一个 pointer：第二下调用 tap() 会先抬起上一段未结束的触点，
     * 再重新按下，保证「抬起 → 短间隔 → 按下」的顺序，不会变成双指同时按。
     */
    fun doubleTapExtraPoint(position: Offset, gapMs: Long = 90L) {
        val pointer = extraTapPointerBase + (extraTapCursor++ % 8)
        val tapOnce = {
            // 两下各自采样：真人双击的两下落点本来就不在同一像素。
            val landing = scriptedLanding(position)
            extraTapPulse.tap(
                pointer,
                down = { eventInjector.injectPointer(pointer, landing, scripted = true) },
                up = { eventInjector.releasePointer(pointer, scripted = true) },
            )
        }
        tapOnce()
        mainHandler.postDelayed({ tapOnce() }, gapMs)
    }

    // 拖拽丢弃使用独立触点号段，避免和摇杆/宏/按键触点互相覆盖。
    private val dragPointerBase = 1_300_000
    private var dragPointerCursor = 0

    fun allocateDragPointer(): Int = dragPointerBase + (dragPointerCursor++ % 4)

    /** 已按下、尚未松开的触点，保证重复调用释放是幂等的。 */
    private val activeDragPointers = HashSet<Int>(8)

    /** 拖拽起点：按住左键（在游戏里表现为按下不放）。 */
    fun beginCursorDrag(pointerId: Int, position: Offset) {
        activeDragPointers.add(pointerId)
        eventInjector.injectPointer(pointerId, position)
    }

    /** 拖拽中途：绝对定位到新位置，保持按下状态。 */
    fun moveCursorDrag(pointerId: Int, position: Offset) {
        eventInjector.transFormGesture(pointerId, position)
    }

    /** 松开左键；取消/异常路径也必须调用，重复调用不会再次释放。 */
    fun endCursorDrag(pointerId: Int) {
        if (activeDragPointers.remove(pointerId)) eventInjector.releasePointer(pointerId)
    }

    // 快速切枪宏使用独立触点号段，和拖拽/按键触点错开。
    private val seqPointerBase = 1_400_000
    private var seqPointerCursor = 0

    fun allocateSeqPointer(): Int = seqPointerBase + (seqPointerCursor++ % 8)

    /** 宏触点是否仍在按下；防止 UP 步骤与 finally 重复释放同一个触点。 */
    private val activeSeqPointers = HashSet<Int>(16)

    /** 宏的一步：在指定位置按下，不经过任何按键模式/换位逻辑。 */
    fun pressSeqPointer(pointerId: Int, position: Offset) {
        activeSeqPointers.add(pointerId)
        eventInjector.injectPointer(pointerId, scriptedLanding(position), scripted = true)
    }

    fun releaseSeqPointer(pointerId: Int) {
        if (activeSeqPointers.remove(pointerId)) {
            eventInjector.releasePointer(pointerId, scripted = true)
        }
    }

    fun setMacros(value: List<ClickMacro>, viewport: Offset, origin: Offset) {
        macroRunner.cancel()
        macros = value
        macroViewport = viewport
        macroOrigin = origin
    }

    /** 模式切换时停掉正在跑的点击宏。 */
    fun cancelClickMacros() {
        macroRunner.cancel()
    }

    fun isMacroTrigger(key: Int): Boolean =
        macrosAllowed && macros.any { it.enabled && it.triggerKeyCode == key }

    private fun macroEdge(key: Int, pressed: Boolean, repeat: Boolean = false): Boolean =
        macrosAllowed && macroRunner.handle(key, pressed, repeat, macros, macroViewport, macroOrigin)

    /** A wheel direction is a tap, regardless of a button's hold/toggle mode. */
    fun handleScrollBinding(key: Int): Boolean {
        if (macroEdge(key, true)) { macroEdge(key, false); return true }
        if (key == shootingModeKeyCode) { toggleShootingMode(); return true }
        val mapping = keyMap[key] ?: return false
        val pointer = pointerIds[key] ?: return false
        // 滚轮方向是一次完整的点按，落点要走和普通按键同一条拟人化路径：
        // 旧实现在这里直接注入 mapping.position，滚轮每转一格都精确落在按钮中心。
        val landing = humanizedMap(mapping).position
        scrollPulse.tap(pointer,
            down = { eventInjector.injectPointer(pointer, landing) },
            up = { eventInjector.releasePointer(pointer) })
        return true
    }

    /* ---------- state ---------- */

    // WASD masks (1,2,4,8 and their combinations) and real Android key codes
    // used to share one HashMap. They overlap — KEYCODE_BACK is 4 (= MASK_S) and
    // KEYCODE_1 is 8 (= MASK_D) — so a weapon-1 button silently overwrote a
    // joystick direction and vice versa. Keeping the two key spaces apart is
    // what lets the joystick and the action keys stay down at the same time.
    private val wasdMap = HashMap<Int, KeyMap>(16)
    private val keyMap = HashMap<Int, KeyMap>(64)
    private val cancelKeyMap = HashMap<Int, KeyMap>(32)

    // Do not assume Android key codes fit a fixed array. External keyboards and
    // vendor-specific keys can legally use values outside the old 338-entry range.
    private val pressedKeyCodes = HashSet<Int>(64)
    private val shootingPress = TogglePress()
    private val heldMouseButtons = mutableSetOf<Int>()
    private var mouseHoldKeys: Set<Int> = emptySet()
    private val releaseSwitch = ReleaseSwitch(
        now = { SystemClock.uptimeMillis() },
        schedule = { delay, action -> mainHandler.postDelayed({ action() }, delay) },
    )

    /** 鼠标活动范围（大方形，屏幕坐标）：中心 + 半边长；half <= 0 表示沿用整屏。 */
    @Volatile
    var mouseAreaCenter: Offset = Offset.Zero
    @Volatile
    var mouseAreaHalfSize: Float = 0f

    /** 射击模式每次回中/重新按下时的随机落点范围（小方形，屏幕坐标）。 */
    @Volatile
    var landingAreaCenter: Offset = Offset.Zero
    @Volatile
    var landingAreaHalfSize: Float = 0f

    /**
     * 手绘鼠标活动范围（屏幕坐标多边形）。至少 3 个点时优先于默认轮廓：
     * 瞄准触点越界时投影到多边形最近的边上。
     */
    @Volatile
    var mouseAreaPolygon: List<Offset> = emptyList()

    /** 手绘回中随机落点范围（屏幕坐标多边形）；至少 3 个点时在其中随机取点。 */
    @Volatile
    var landingAreaPolygon: List<Offset> = emptyList()

    /** 进入光标模式时光标的落点（悬浮层坐标）；null = 回退到准心按钮位置。 */
    var cursorSpawnPosition: Offset? = null


    private val mappingPressed = HashMap<Int, Boolean>(64)
    private val cancelToggle = HashMap<Int, Boolean>(32)
    private val pointerIds = HashMap<Int, Int>(64)

    private val sprintGate = SprintGate()
    private var wasdMask = 0
    /** WASD 方向键按下顺序（位掩码），用于 A+D / W+S 同时按住时让最后按下的方向生效。 */
    private val wasdDirectionOrder = ArrayDeque<Int>()
    private val joystickMotion = JoystickMotion(
        MASK_SPRINT,
        release = { eventInjector.releaseGesture(it) },
        start = { id, center, target -> eventInjector.injectGesture(id, center, target) },
        move = { id, target -> eventInjector.transFormGesture(id, target, wasdGeneration) },
    )

    private val keyIdMap = HashMap<Int, Int>(64)
    private var nextKeyId = 0


    /* ---------- 按键拟人化（随机偏移） ---------- */
    // 全局生效、不按预设存储。仅对注入位置加随机抖动，绝不加延迟、不阻塞，
    // 用于对抗把「死板的 8 向摇杆 / 机械重复点按」识别成脚本的风控。
    @Volatile
    var wasdHumanization = false
    @Volatile
    var keyHumanization = false

    /** 偏移强度，1–100（100 = 最大值）。内部统一用 [strengthFactor] 换算成 0–1。 */
    @Volatile
    var humanizationStrength = 50f

    /** WASD 按住期间的乱线幅度，1–100；100 ≈ 摇杆半径的 ±0.55。 */
    @Volatile
    var wasdSwayStrength = 50f

    /** 玩法模式门控：简易模式关闭点击宏。 */
    @Volatile
    var macrosAllowed = true

    /** 玩法模式门控：简易模式关闭拟人化抖动。 */
    @Volatile
    var humanizationAllowed = true

    private val strengthFactor: Float
        get() = if (!humanizationAllowed) 0f else (humanizationStrength / 100f).coerceIn(0f, 1f)

    private val swayFactor: Float
        get() = if (!humanizationAllowed) 0f else (wasdSwayStrength / 100f).coerceIn(0f, 1f)

    /* ---------- WASD 每方向偏移系数 ---------- */

    /**
     * 每个方向（以及斜向）的偏移系数，与全局「方向晃动」滑杆相乘。
     *
     * 八个方向共用一个强度时，W 最吃亏：它是最主要的移动方向，乱线幅度稍大就表现为
     * 「推着不动 / 起步一顿」；而 A/D 的横向偏移对移动距离不敏感，可以保留大一些。
     * 因此 W 默认只有 45%，A/S/D 与斜向默认 100%。0 = 该方向完全不偏。
     */
    @Volatile
    var wasdSwayW = DEFAULT_SWAY_SCALE_W

    @Volatile
    var wasdSwayA = 1f

    @Volatile
    var wasdSwayS = 1f

    @Volatile
    var wasdSwayD = 1f

    @Volatile
    var wasdSwayDiagonal = 1f

    fun setWasdSwayScales(w: Float, a: Float, s: Float, d: Float, diagonal: Float) {
        wasdSwayW = w.coerceIn(0f, 2f)
        wasdSwayA = a.coerceIn(0f, 2f)
        wasdSwayS = s.coerceIn(0f, 2f)
        wasdSwayD = d.coerceIn(0f, 2f)
        wasdSwayDiagonal = diagonal.coerceIn(0f, 2f)
    }

    /** 本次按下的时刻，用来让晃动随按住时长衰减到停止。 */
    @Volatile
    private var wasdSwayStartedAt = 0L

    private fun noteWasdSwayAnchor() {
        wasdSwayStartedAt = SystemClock.uptimeMillis()
    }

    /**
     * 晃动随按住时长指数衰减。
     *
     * 真人拇指推住摇杆后，前一两秒有比较明显的角度/幅度游走，指腹压稳之后就不动了。
     * 旧实现是无限匀速循环：按住十秒还在画同样的乱线，既是一条行为特征，也确实
     * 影响移动——乱线会把推动方向整体带偏，W 尤其明显。
     *
     * 换向或重新按下时重置计时，所以连续操作时每一段都是「先动后静」。
     */
    private fun swayEnvelope(): Float {
        val startedAt = wasdSwayStartedAt
        if (startedAt <= 0L) return 0f
        val elapsed = SystemClock.uptimeMillis() - startedAt
        if (elapsed <= 0L) return 1f
        if (elapsed >= SWAY_DECAY_CUT_MS) return 0f
        return exp(-elapsed / SWAY_DECAY_TAU_MS)
    }

    /** 当前方向、当前时刻的实际晃动强度（0..1）。 */
    private fun swayFor(mask: Int): Float {
        val base = swayFactor
        if (base <= 0.001f) return 0f
        return (base * wasdSwayScaleFor(mask) * swayEnvelope()).coerceIn(0f, 1f)
    }

    /** 该方向组合的偏移系数；对向同按（W+S / A+D）取两者较大的那个。 */
    private fun wasdSwayScaleFor(mask: Int): Float {
        val directions = mask and 0xF
        return when (directions) {
            0 -> 1f
            MASK_W -> wasdSwayW
            MASK_A -> wasdSwayA
            MASK_S -> wasdSwayS
            MASK_D -> wasdSwayD
            MASK_W or MASK_A,
            MASK_W or MASK_D,
            MASK_S or MASK_A,
            MASK_S or MASK_D,
            -> wasdSwayDiagonal

            else -> maxOf(
                if (directions and MASK_W != 0) wasdSwayW else 0f,
                if (directions and MASK_A != 0) wasdSwayA else 0f,
                if (directions and MASK_S != 0) wasdSwayS else 0f,
                if (directions and MASK_D != 0) wasdSwayD else 0f,
            )
        }
    }

    /**
     * 抖动间隔（ms）。以前固定 100–220ms，几乎每帧都在动，实际用起来会干扰瞄准；
     * 现在改为可配置，默认 1000ms（约每秒一次），只在按住期间偶尔扰动一次。
     */
    @Volatile
    var humanizationIntervalMs = DEFAULT_HUMANIZATION_INTERVAL_MS

    /** 换向时沿圆弧补中间点，避免 8 向摇杆瞬移。全局设置，默认开启。 */
    @Volatile
    var wasdTransitionEnabled = true

    /** 换向过渡时长（ms），默认 80。 */
    @Volatile
    var wasdTransitionMs = DEFAULT_WASD_TRANSITION_MS

    fun setWasdTransition(enabled: Boolean, durationMs: Int) {
        wasdTransitionEnabled = enabled
        wasdTransitionMs = durationMs.coerceIn(MIN_WASD_TRANSITION_MS, MAX_WASD_TRANSITION_MS)
        if (!enabled) stopWasdTransition()
    }

    fun setHumanization(wasd: Boolean, keys: Boolean, strength: Float, sway: Float = wasdSwayStrength) {
        wasdHumanization = wasd
        keyHumanization = keys
        humanizationStrength = strength.coerceIn(1f, 100f)
        wasdSwayStrength = sway.coerceIn(1f, 100f)
        // 触点压力/接触面积与位置抖动同源：任一路开启即让触点参数不再是固定值。
        eventInjector.setHumanizeContact(wasd || keys)
        if (!keys) stopAllKeyJitter()
    }

    fun setHumanizationInterval(intervalMs: Long) {
        humanizationIntervalMs = intervalMs.coerceIn(MIN_HUMANIZATION_INTERVAL_MS, MAX_HUMANIZATION_INTERVAL_MS)
    }

    /** WASD 抖动间隔随机波动（默认开启，200–300ms）；关闭时回落到 [humanizationIntervalMs] ±20%。 */
    @Volatile
    var wasdJitterRandomEnabled = true

    @Volatile
    var wasdJitterMinMs = 200

    @Volatile
    var wasdJitterMaxMs = 300

    fun setWasdJitterInterval(enabled: Boolean, minMs: Int, maxMs: Int) {
        wasdJitterRandomEnabled = enabled
        wasdJitterMinMs = minMs.coerceIn(50, 5000)
        wasdJitterMaxMs = maxMs.coerceIn(wasdJitterMinMs, 5000)
    }

    // 持键期间低频率重掷抖动。间隔可配置（默认 1s），并带 ±20% 随机，
    // 避免固定周期本身成为可提取的规律。
    private val humanizeScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    /**
     * 轨迹/抖动计时专用线程。
     *
     * 放在 Main 上会和 Compose 抢帧：6ms 的步进经常被拖到 16ms 以后，
     * 表现为换向时快时慢。这里用独立单线程跑 WASD 过渡与驻留抖动，
     * 只做时间调度和「计算落点 → 入注入队列」，不碰 UI。
     */
    private val motionScope = CoroutineScope(SupervisorJob() + motionDispatcher)

    /** 每次摇杆换向递增；用于让旧代已入队的 MOVE 失效。 */
    @Volatile
    private var wasdGeneration = 0L
    private var transitionPointerId = -1
    private var wasdJitterMask = 0
    private var wasdJitterPointerId = -1

    /** 过渡段叠加的极小毛刺（px），只影响外观，不改变时长与落点。 */
    @Volatile
    var wasdTransitTremorPx = DEFAULT_WASD_TRANSIT_TREMOR_PX

    /** 到位驻留后的抖动幅度（px）。 */
    @Volatile
    var wasdHoldTremorPx = DEFAULT_WASD_HOLD_TREMOR_PX

    /** 到位后先静默多久再开始驻留抖动（ms），避免「还没停稳就抖」。 */
    @Volatile
    var wasdHoldSettleMs = DEFAULT_WASD_HOLD_SETTLE_MS

    /**
     * 回中落点的随机圆半径（px）。
     *
     * 真人每次把手指收回摇杆中心都不会落在同一个像素上，而是一个小圆范围。
     * 0 表示严格回到几何中心（旧行为）。
     */
    @Volatile
    var wasdCenterJitterPx = DEFAULT_WASD_CENTER_JITTER_PX

    /** 摇杆范围倍数：触点推出的距离乘上它（按钮设置里可配，1f = 与布局一致）。 */
    @Volatile
    var wasdRangeScale = 1f

    /**
     * 方向随机偏移（度）：在 8 向目标角度上再随机偏这么多。
     *
     * 摇杆只有 8 个方向点，无论怎么抖动，落点都围绕这 8 个角度；真人是连续角度。
     * 加一个可调偏移就能把 8 向抹成连续方向，但幅度太大会让「按 W 斜着走」，
     * 所以放在齿轮里 0–20° 可调，默认 4°。
     */
    @Volatile
    var wasdAngleJitterDeg = 4f

    /**
     * 起按点朝**反方向**偏移的距离（px），由 WASD 齿轮里的百分比 × 摇杆半径算出。
     *
     * 按 A 时起点偏向 D 侧、按 W 时偏向 S 侧，然后朝目标推过去。这样起点与落点
     * 连成的线段必然穿过摇杆中心附近——只按圆内随机取点时，中心那一圈反而是空的。
     */
    @Volatile
    var wasdStartBiasPx = 0f

    /**
     * 疾跑松手回中后是否补按一次 S。
     *
     * 旧实现是在回中圆内补一次「空点」（只按一下屏幕、不带方向），目的是解除某些
     * 游戏残留的奔跑状态。现在改为真的按一下 S：从回中落点按下，再沿 S 方向推出
     * 一小段后抬起，游戏读到的是「后退一步」而不是一次无意义的触摸。
     */
    @Volatile
    var wasdReleaseSTap = true

    /**
     * Shift 比方向键先松开时记下的时刻（ms）。
     *
     * 疾跑结束有两种松手顺序：先松方向再松 Shift、先松 Shift 再松方向。只认
     * activeMask 的话第二种永远拿不到「疾跑松手」，补按 S 就会有时有时没有。
     */
    private var sprintReleaseAtMs = 0L

    /** 按键遮罩是否为圆形（默认）。圆形按内切圆取落点，方形按整块取落点。 */
    @Volatile
    var keyShapeRound = true

    /**
     * 光标模式下是否屏蔽 WASD / Shift。
     *
     * 唤起鼠标通常是为了点界面；此时手还放在键盘上，误触摇杆会让角色乱跑。
     * 默认开启，可在设置里关闭。
     */
    @Volatile
    var blockWasdInCursorMode = true

    /** 本次按压段的方向偏移（弧度），换向时重新采样一次，按住期间稳定。 */
    private var pressAngleJitter = 0f

    /**
     * 注入采样间隔（ms），由当前显示刷新率决定（见 [InputCadence]）。
     *
     * 摇杆按住、静止段噪声、换向过渡的步进都用它——它们必须和真机面板的上报节奏
     * 一致，否则轨迹在时间轴上的密度与真实手指不同。
     */
    @Volatile
    var inputSampleStepMs = 8L
        private set

    /** 由状态管理器按当前刷新率调用。 */
    fun updateInputCadence(hz: Int) {
        inputSampleStepMs = InputCadence.stepMs(hz)
    }
    private var wasdJitterJob: Job? = null
    private var wasdTransitionJob: Job? = null
    /** 松开全部方向键后的回中协程；新方向按下时会取消它，直接接弧。 */
    private var wasdReturnJob: Job? = null
    /** 疾跑松手补按 S 的协程；新的补按会取消上一段，避免两个 S 触点叠加。 */
    private var sprintSTapJob: Job? = null
    /** 最近一次 WASD 使用的摇杆中心，回中时用它。 */
    private var lastWasdCenter = Offset.Zero
    /** 本次按压段使用的推力倍率；换向或重新按下时重采样。 */
    private var pressVariationMask = 0
    private var pressVariation = 1f
    /** 本次落点的额外随机：向外延伸的半径比例与方向偏移（弧度）。 */
    private var pressLandingScale = 1f
    private var pressLandingAngle = 0f
    /** WASD 按住期间的连续摆动状态（角度/半径都做指数平滑，避免逐次跳变）。 */
    private var swayPhase = 0f
    private var swayPhaseTarget = 0f
    private var swayRadius = 1f
    private var swayRadiusTarget = 1f
    private val keyJitterJobs = HashMap<Int, Job>(16)

    /**
     * 按键落点锚点。
     *
     * 同一个按钮的多次按压不再各自独立撒点，而是围绕一个"手感锚点"聚集，锚点
     * 本身随按压次数缓慢游走。真人重复按同一个按钮时落点方差很小，旧实现每次
     * 重新采样二维高斯，帧间方差反而比真人大的多——统计上更像机器。
     */
    private val landingAnchor = LandingAnchor()

    /**
     * 拟人化抖动偏移（px）。
     *
     * 范围按按钮自身尺寸限制：最多偏到直径的 18%（半径的 36%），保证落点仍在
     * 按钮判定区内，不会因为全局调大而「按空」。
     *
     * 分布为「稳定锚点 + Rayleigh 抖动」：多数落点贴近锚点，锚点每次按压最多
     * 游走安全半径的 18%，整体不超出安全半径。
     */
    private fun jitterOffset(map: KeyMap): Offset {
        val maxRadius = keyJitterMaxRadius(map)
        if (maxRadius <= 0f) return Offset.Zero
        // 圆形遮罩按内切圆取点，方形遮罩按整个方块取点——否则圆按钮的角落会出现落点。
        return landingAnchor.offset(anchorKey(map), maxRadius, square = !keyShapeRound)
    }

    /**
     * 脚本触点的落点（宏步骤、连按落点、序列步骤）。
     *
     * 这些路径拿到的是「配置好的精确像素」，旧实现每一步都在同一个坐标按下，
     * 于是 σ_x = σ_y = 0：跑到第几百次点击时，落在完全相同的一像素上。真人指腹
     * 每次落点有 1–2px 散布，并且围绕一个稳定的手感锚点——所以这里复用按钮落点
     * 的那套锚点模型，只是半径按「无名按钮」的保守值取。
     *
     * 开关跟随「其他按键拟人化」，强度跟随全局滑杆；关掉时行为与旧版完全一致。
     */
    private fun scriptedLanding(position: Offset): Offset {
        if (!keyHumanization || strengthFactor <= 0.001f) return clampToScreen(position)
        val radius = SCRIPTED_LANDING_MAX_RADIUS_PX * strengthFactor
        return clampToScreen(position + landingAnchor.offset(scriptedAnchorKey(position), radius))
    }

    /** 脚本触点的手感锚点身份键：同一个目标像素永远映射到同一个锚点。 */
    private fun scriptedAnchorKey(position: Offset): Int {
        var hash = 0x5A17
        hash = hash * 31 + position.x.roundToInt()
        hash = hash * 31 + position.y.roundToInt()
        return hash
    }

    /** 按钮身份键：位置在布局内稳定，用它区分不同按钮的手感锚点。 */
    private fun anchorKey(map: KeyMap): Int {
        var hash = map.type.ordinal * 31
        hash = hash * 31 + map.position.x.roundToInt()
        hash = hash * 31 + map.position.y.roundToInt()
        hash = hash * 31 + (map.end?.x?.roundToInt() ?: 0)
        hash = hash * 31 + (map.end?.y?.roundToInt() ?: 0)
        return hash
    }

    /** 按钮允许的最大随机半径：优先按实际像素尺寸，未知时退回 8px。 */
    /**
     * 按钮允许的最大随机半径 = **按钮自身尺寸**（不是它的一小部分）。
     *
     * 旧实现是 `hitSizePx * 0.18f * 强度`：按钮 120px、强度 50 时只有 10.8px 的半径，
     * 也就是按钮中心 18% 见方的一小块——轨迹回放里永远是一个「子区域」。
     * 现在直接按按钮遮罩算：半边长留 8% 内边距（避免按到判定区外），其余全部可用。
     * 强度滑杆不再缩小覆盖范围（它只影响触点几何与持键微抖）。
     */
    private fun keyJitterMaxRadius(map: KeyMap): Float {
        if (!keyHumanization || strengthFactor <= 0.001f) return 0f
        val size = if (map.hitSizePx > 1f) map.hitSizePx else KEY_JITTER_FALLBACK_PX * 2f
        return size * 0.5f * KEY_JITTER_SAFE_FRACTION
    }

    /** 抖动周期可配置，并在 ±20% 内随机，避免固定间隔形成周期性信号。 */
    private fun nextJitterDelay(): Long {
        val base = humanizationIntervalMs
            .coerceIn(MIN_HUMANIZATION_INTERVAL_MS, MAX_HUMANIZATION_INTERVAL_MS)
        return (base * (0.8f + Random.nextFloat() * 0.4f)).toLong().coerceAtLeast(50L)
    }

    /** WASD 专用间隔：开关打开时在自定义区间内均匀采样，否则沿用通用间隔。 */
    private fun nextWasdJitterDelay(): Long {
        if (!wasdJitterRandomEnabled) return nextJitterDelay()
        val lo = wasdJitterMinMs.coerceIn(50, 5000)
        val hi = wasdJitterMaxMs.coerceIn(lo, 5000)
        return if (hi == lo) lo.toLong()
        else Random.nextLong(lo.toLong(), hi.toLong() + 1)
    }

    /**
     * WASD 抖动的目标点。
     *
     * 摇杆方向点是「从中心向外推动的位移」。如果按各向同性随机偏移，强度一高就会
     * 把触点拉回摇杆死区，游戏判定为没有推动 —— 表现为「强度往上调就完全不动」。
     * 因此这里只旋转一个极小角度，并允许半径 ±2%~±8% 的变化，且绝不低于原距离的
     * 97%，保证方向与推动量始终有效。
     *
     * 角度/半径用 [swayPhase] / [swayRadius] 的慢速漂移，而不是每次重新随机，
     * 这样按住时是连续的轻微摆动，不会每 200ms 跳一下。
     */
    private fun jitterTarget(center: Offset, target: Offset): Offset {
        // WASD 晃动只看独立的「方向晃动」参数，不再跟着整体偏移强度放大，
        // 这样前进时可以只留很小幅度的摆头。
        val sway = swayFactor
        if (sway <= 0.001f) return target
        val delta = target - center
        if (delta.getDistance() <= 0.5f) return target
        val cosA = cos(swayPhase)
        val sinA = sin(swayPhase)
        val scale = swayRadius.coerceAtLeast(0.99f)
        val rotated = Offset(delta.x * cosA - delta.y * sinA, delta.x * sinA + delta.y * cosA)
        return center + rotated * scale
    }

    /**
     * 推进一次低频漂移：角度朝一个新的随机目标缓慢靠近（指数平滑），
     * 而不是直接跳到随机值；半径同理。
     */
    private fun advanceSway() {
        val sway = swayFactor
        if (sway <= 0.001f) return
        val maxAngle = (2.5f * sway) * (Math.PI.toFloat() / 180f)
        swayPhase += (swayPhaseTarget - swayPhase) * 0.35f
        if (abs(swayPhaseTarget - swayPhase) < maxAngle * 0.2f) {
            swayPhaseTarget = (Random.nextFloat() * 2f - 1f) * maxAngle
        }
        swayRadius += (swayRadiusTarget - swayRadius) * 0.3f
        if (abs(swayRadiusTarget - swayRadius) < 0.0015f) {
            swayRadiusTarget = 1f - Random.nextFloat() * 0.006f * sway
        }
    }

    private fun stopWasdJitter() {
        wasdJitterJob?.cancel()
        wasdJitterJob = null
        wasdJitterMask = 0
        wasdJitterPointerId = -1
    }

    private fun stopWasdTransition() {
        wasdTransitionJob?.cancel()
        wasdTransitionJob = null
    }

    /**
     * 把触点从 [start] 平滑移到 [end]。
     *
     * 真人换向时拇指是贴着摇杆外圈划过去，所以有半径的换向用**圆弧**，
     * 而不是可能横穿中心的直线/浅弧；Shift 推杆（同方向加半径）与从中心
     * 起按则用轻微侧弯的二次贝塞尔。首尾点严格落在 [start] / [end]。
     *
     * 中间点按路程长度采样（不是固定步数），大角度换向会补更多点；
     * 时间轴上再用 smoothstep 缓动，避免匀速机械感。
     */
    private fun startWasdTransition(
        pointerId: Int,
        mask: Int,
        center: Offset,
        start: Offset,
        end: Offset,
        starting: Boolean = false,
    ) {
        stopWasdTransition()
        val baseDuration = wasdTransitionMs.coerceIn(MIN_WASD_TRANSITION_MS, MAX_WASD_TRANSITION_MS)
        val chord = end - start
        val chordLength = chord.getDistance()
        if (chordLength < 1f) {
            joystickMotion.finishMove(pointerId, mask, end)
            return
        }
        val turn = directionTurn(center, start, end)
        val startRadius = (start - center).getDistance()
        val endRadius = (end - center).getDistance()
        val hasRadius = startRadius > 1f && endRadius > 1f
        // A↔D / W↔S 这类接近 180° 的反向切换。
        //
        // 旧实现**只会**走一种走法：穿过中心附近、侧弯 5%–9% 的浅弧，侧弯方向随机。
        // 于是反复来回切之后，同一对手指痕迹永远重叠在同一条（镜像的）弧上——
        // 水平一对 + 垂直一对叠起来，就是一眼能认出来的「圆弧环 + 四芒星」。
        //
        // 现在三种走法随机选，比例大致 3:4:3：
        // - LIFT  抬指重按：真人快速反向最常见的方式，轨迹直接断开，最不像机器；
        // - RIM   贴着外圈从上方/下方绕过去：保持推力的真实行为；
        // - CROSS 穿心浅弧：深度在 3%–22% 弦长之间随机，不再是一条固定的弧。
        val opposite = turn >= OPPOSITE_TURN_RAD
        val route = if (opposite) pickOppositeRoute() else OppositeRoute.CROSS
        if (opposite && route == OppositeRoute.LIFT) {
            startWasdLiftTransition(pointerId, mask, center, end)
            return
        }
        // 有半径且不是同向推杆时才贴圈画弧；反向切换一律不贴外圈
        // （贴外圈绕过去 = 半个大圆，反复几次就是圆环）。
        val useArc = hasRadius && turn >= SMALL_TURN_RAD && !opposite
        val bowSign = if (Random.nextBoolean()) 1f else -1f
        // 弧线内切幅度、弯曲方向和时长每次都独立随机，避免所有回路叠成一朵对称的花。
        val arcScale = if (useArc) 0.86f + Random.nextFloat() * 0.10f else 1f
        val bowRatio = when {
            useArc -> 0f
            // 反向：NEAR_LINE 几乎是直线（1%–5% 弦长），CROSS 深度随机 3%–22% 弦长
            opposite && route == OppositeRoute.NEAR_LINE -> 0.01f + Random.nextFloat() * 0.04f
            // CROSS 深度收窄到 6%–16% 弦长：旧范围 3%–22% 同时包含「几乎直线」和
            // 「明显很弯」两端，两个极端都不像人手——真人的中档弯曲更多。
            opposite -> 0.06f + Random.nextFloat() * 0.10f
            // 非反向：45% 走「近直线」，其余按角度大小弯。
            // 真人的拇指短距离移动基本都是直线，只有大角度换向才明显绕弧。
            Random.nextFloat() < 0.45f -> 0.01f + Random.nextFloat() * 0.05f
            starting -> 0.25f + Random.nextFloat() * 0.15f        // 近处起按，弯一小段
            !hasRadius -> 0.38f + Random.nextFloat() * 0.14f      // 从中心起按
            else -> 0.22f + Random.nextFloat() * 0.20f            // Shift 推杆/同轴换向
        }
        val normal = Offset(-chord.y / chordLength, chord.x / chordLength) *
            (chordLength * bowRatio * bowSign)
        val control = (start + end) / 2f + normal
        // 端点圆化：所有非 arc 路径都加，端点横向 2–5px（≈10° 切向偏转）。
        val lineBow = 2f + Random.nextFloat() * 3f
        // 大角度换向的弧长更长，需要更多中间点，否则回放里会被拉成折线。
        val pathLength = if (useArc) {
            abs(turn) * maxOf(startRadius, endRadius)
        } else {
            chordLength * 1.35f
        }
        // 大换向略延长过渡，让弧线有足够时间铺开；再叠 ±15% 时长抖动，
        // 避免每段花瓣的节奏完全一致；仍在可调范围内。
        // 反向切换（A↔D）要跟手，不额外拉长，反而略快一点。
        val turnScale: Float = if (opposite) {
            0.85f + Random.nextFloat() * 0.20f
        } else {
            (1f + 0.35f * (turn / PI)).toFloat()
        }
        val duration = (baseDuration * turnScale *
            (0.85f + Random.nextFloat() * 0.30f)).toInt()
            .coerceIn(MIN_WASD_TRANSITION_MS, MAX_WASD_TRANSITION_MS)
        // 步数只服务采样密度，不再反向决定总时长（旧的 6ms 下限会把 60ms 拖成 108ms）。
        val steps = WasdTransitionPlan.steps(duration, pathLength, inputSampleStepMs)
        val generation = wasdGeneration
        wasdTransitionJob = motionScope.launch {
            val startedAt = SystemClock.uptimeMillis()
            for (i in 1..steps) {
                // 按绝对时间点对齐，避免 delay 漂移把总时长越拖越长。
                val wait = WasdTransitionPlan.dueTimeMs(startedAt, duration, steps, i) -
                    SystemClock.uptimeMillis()
                if (wait > 0L) delay(wait)
                if (!isActive || generation != wasdGeneration) return@launch
                if (i == steps) {
                    // 最后一帧必须精确落到目标点；jitter 会因为目标相同而跳过。
                    joystickMotion.finishMove(pointerId, mask, end)
                } else {
                    val raw = i.toFloat() / steps
                    // smoothstep：两端慢、中段快，接近人手推杆的加减速。
                    val t = raw * raw * (3f - 2f * raw)
                    val point = when {
                        useArc -> arcPoint(center, start, end, t, arcScale, bowSign)
                        else -> roundedCurvePoint(start, control, end, lineBow, bowSign, t)
                    }
                    // 过渡段只叠极小毛刺（默认 0.4px）：外观不再是完美曲线，
                    // 但不参与时长和落点计算。明显的抖动留到到位驻留阶段。
                    joystickMotion.jitter(
                        pointerId,
                        mask,
                        point + tremorOffset(center, point, swayFor(mask), wasdTransitTremorPx),
                    )
                }
            }
            InputStats.onTransition(duration, SystemClock.uptimeMillis() - startedAt)
        }
    }

    private fun bezierPoint(start: Offset, control: Offset, end: Offset, t: Float): Offset {
        val u = 1f - t
        return start * (u * u) + control * (2f * u * t) + end * (t * t)
    }

    /**
     * 端点圆化的曲线求值（A3 泛化版）。
     *
     * 二次贝塞尔在两端切线方向与弦重合，和下一条路径接起来就是一个尖点。
     * 这里升成三次贝塞尔，并对两端各加一个横向偏移 [bow]，让端点附近有 ≈10° 的
     * 切向偏转——转弯是圆的，不是折的。主弯仍由 [control] 决定。
     */
    private fun roundedCurvePoint(
        start: Offset,
        control: Offset,
        end: Offset,
        bow: Float,
        sign: Float,
        t: Float,
    ): Offset {
        val chord = end - start
        val length = chord.getDistance()
        val perp = if (length > 1f) {
            Offset(-chord.y / length, chord.x / length) * sign
        } else {
            Offset.Zero
        }
        val q1 = start + (control - start) * 0.6f + perp * bow
        val q2 = end + (control - end) * 0.6f - perp * bow
        val u = 1f - t
        return start * (u * u * u) + q1 * (3f * u * u * t) + q2 * (3f * u * t * t) +
            end * (t * t * t)
    }

    /** 反向切换（A↔D / W↔S）的三种走法。 */
    private enum class OppositeRoute { CROSS, LIFT, NEAR_LINE }

    /**
     * 反向切换按 30:25:45 抽走法。
     *
     * **不再有「贴外圈绕行」**：从 A 沿半径 R 的上半圈绕到 D，在轨迹图上就是半个大圆；
     * 反复反向几次就会和上一次的绕行叠成一个完整的圆环——这是致命特征，
     * 真人拇指根本不会以恒定半径绕半圈。
     *
     * 剩下三种：断开、穿心浅弧、几乎直线。三种都不会画出大而规则的圆弧。
     */
    private fun pickOppositeRoute(): OppositeRoute {
        val roll = Random.nextFloat()
        return when {
            roll < 0.30f -> OppositeRoute.LIFT
            roll < 0.55f -> OppositeRoute.CROSS
            else -> OppositeRoute.NEAR_LINE
        }
    }

    /**
     * 抬指重按：先松开摇杆触点，隔 18–40ms 再在新方向的随机出发点按下。
     *
     * 真人快速反向（例如左横移立刻改右横移）最常见的动作就是抬一下手指再按下去，
     * 而不是贴着屏幕滑一条弧。轨迹上因此是**断开的两段**，不会和上一次的反向痕迹
     * 重叠成同一个图案。
     */
    private fun startWasdLiftTransition(
        pointerId: Int,
        mask: Int,
        center: Offset,
        end: Offset,
    ) {
        stopWasdJitter()
        // mask = 0 会让 JoystickMotion 释放触点并清空状态，下一次 update 就会重新 start。
        joystickMotion.update(pointerId, 0, Offset.Zero, Offset.Zero)
        val generation = wasdGeneration
        wasdTransitionJob = motionScope.launch {
            delay(LIFT_GAP_MIN_MS + Random.nextLong(0L, LIFT_GAP_RANGE_MS + 1))
            if (!isActive || generation != wasdGeneration) return@launch
            // 重新按下：DOWN 落在「回中/出发圆」内的随机点，再推到目标。
            val down = randomPressStart(center, end)
            joystickMotion.update(pointerId, mask, center, end, downPoint = down)
        }
    }

    /**
     * 贴外圈的圆弧过渡：角度从起点扫到终点，半径在两端保持精确值，
     * 中段最多内收 [arcScale]（6% 以内）模拟拇指的轻微内切。
     */
    private fun arcPoint(
        center: Offset,
        start: Offset,
        end: Offset,
        t: Float,
        arcScale: Float,
        sweepSign: Float,
    ): Offset {
        val startDelta = start - center
        val endDelta = end - center
        val startRadius = startDelta.getDistance()
        val endRadius = endDelta.getDistance()
        if (startRadius < 1f || endRadius < 1f) return start + (end - start) * t
        val startAngle = atan2(startDelta.y, startDelta.x)
        val endAngle = atan2(endDelta.y, endDelta.x)
        var sweep = endAngle - startAngle
        while (sweep > PI) sweep -= (2 * PI).toFloat()
        while (sweep <= -PI) sweep += (2 * PI).toFloat()
        // 正好 180° 时两个方向等价，由本次采样的 sweepSign 决定走上边还是下边。
        if (abs(abs(sweep) - PI) < 0.02f) sweep = if (sweepSign > 0) PI.toFloat() else -PI.toFloat()
        val angle = startAngle + sweep * t
        val baseRadius = startRadius + (endRadius - startRadius) * t
        val radius = baseRadius * (1f - (1f - arcScale) * sin((PI * t).toFloat()))
        return center + Offset(cos(angle) * radius, sin(angle) * radius)
    }

    /**
     * 新按下时的起点：目标方向 55%–75% 半径处，角度 ±8° 随机。
     *
     * 手游浮动摇杆的手指就是落在偏移位置，而不是每次都戳正中心；这样轨迹里不会
     * 出现一圈从圆心放射出去的直线。
     */
    private fun randomPressStart(center: Offset, target: Offset): Offset {
        val delta = target - center
        val radius = delta.getDistance()
        if (radius <= 1f) return center
        val unit = delta / radius
        // 起点朝**反方向**偏一段：按 A 时从偏 D 的位置起推，按 W 时从偏 S 的位置起推。
        // 这样起点→落点的线段一定穿过摇杆中心附近，堆量后中间不会空出一圈；
        // 而且反向切换时起点天然落在「即将离开的一侧」，位移方向始终朝目标。
        var offset = -unit * wasdStartBiasPx
        // A2：偏置方向不能精确沿轴。按 A/D 时若起点都落在同一条水平线上，中心区域
        // 会压出一条横向亮带（检测器读作「运动范围集中」）。这里把偏置方向在 ±25° 内
        // 随机转一下，中心交点就从"十字"散成一个小圆盘。
        if (wasdStartBiasPx > 0.5f) {
            val pert = (Random.nextFloat() * 2f - 1f) * START_BIAS_ANGLE_DEG *
                (Math.PI.toFloat() / 180f)
            val cosP = cos(pert)
            val sinP = sin(pert)
            offset = Offset(offset.x * cosP - offset.y * sinP, offset.x * sinP + offset.y * cosP)
        }
        // 再叠圆内抖动（回中/出发圆），避免每次都精确落在反方向的同一条轴上。
        val jitter = wasdCenterJitterPx
        if (jitter > 0.5f) {
            val angle = Random.nextFloat() * 2f * PI.toFloat()
            val distance = sqrt(Random.nextFloat()) * jitter
            offset += Offset(cos(angle) * distance, sin(angle) * distance)
        }
        return center + offset
    }

    /**
     * 松开所有 WASD 后的 80ms 回中：3–4 帧把触点收向中心再抬指。
     * 新方向在这期间按下时会取消本协程，从当前位置直接接弧，避免「回中心再出发」。
     */
    private fun startWasdReturnToCenter(pointerId: Int) {
        wasdReturnJob?.cancel()
        val mask = joystickMotion.activeMask
        if (mask == 0) {
            wasdReturnJob = null
            return
        }
        val start = joystickMotion.target
        // 回中落点不固定在几何中心：在用户配置的圆内均匀取一点。
        val center = jitteredWasdCenter(lastWasdCenter)
        // 回中不再沿半径直线收回：控制点向垂直方向随机偏 15%–30% 半径。
        // 直线回中会在同一根轴上反复描线，几百次按键后叠成明显的十字。
        val chord = center - start
        val chordLength = chord.getDistance()
        val bowSign = if (Random.nextBoolean()) 1f else -1f
        val perp = if (chordLength > 1f) {
            Offset(-chord.y / chordLength, chord.x / chordLength)
        } else Offset.Zero
        val control = (start + center) / 2f +
            perp * (chordLength * (0.15f + Random.nextFloat() * 0.15f) * bowSign)
        // 下一次按下重新采样推力与落点。
        pressVariationMask = 0
        pressVariation = 1f
        wasdReturnJob = humanizeScope.launch {
            // 步数与每步间隔都采样：旧实现固定 4 步 × 20ms，每次松手一模一样，
            // 是全项目最规整的一段轨迹。真人拇指收回是 4–7 步、每步 14–34ms。
            val steps = IntervalSampler.wasdReturnSteps()
            for (i in 1..steps) {
                delay(IntervalSampler.wasdReturnStepMs())
                if (!isActive) return@launch
                val t = i.toFloat() / steps
                // ease-out：越接近中心越慢，像手指自然收回。
                val eased = 1f - (1f - t) * (1f - t)
                joystickMotion.jitter(
                    pointerId,
                    mask,
                    bezierPoint(start, control, center, eased) +
                        tremorOffset(center, start, swayFor(mask), 0.6f * (1f - eased))
                )
            }
            if (isActive) joystickMotion.update(pointerId, 0, Offset.Zero, Offset.Zero)
            // 回中之后再补按一次 S：落点接着用这次回中的随机落点 [center]，而不是
            // 重新取一个点——这样「收回的手」和「按 S 的手」是同一条轨迹的延伸。
            // 空档 60–140ms，读起来是一次独立触摸，不会和刚抬起的摇杆触点粘连。
            if (isActive && wasdReleaseSTap) {
                delay(RELEASE_TAP_DELAY_MIN_MS +
                    Random.nextLong(0L, RELEASE_TAP_DELAY_RANGE_MS + 1))
                if (isActive) tapSAfterSprint(center)
            }
        }
        // 兜底：回中动画有可能因为抢占/异常没能走完（实测出现过「跑一阵之后
        // 触点不再更新、一直保持疾跑」）。这里挂一次看门狗，只要 800ms 后摇杆
        // 还停在同一个 mask 上，就强制抬起触点。若期间换了方向（activeMask 变了），
        // 说明是新的一段在接管，不能释放。
        humanizeScope.launch {
            delay(WASD_RELEASE_WATCHDOG_MS)
            if (joystickMotion.activeMask == mask) {
                joystickMotion.update(pointerId, 0, Offset.Zero, Offset.Zero)
            }
        }
    }

    /** 在摇杆中心周围按面积均匀取一个点（圆内分布，不会挤在圆心）。 */
    private fun jitteredWasdCenter(center: Offset): Offset {
        val radius = wasdCenterJitterPx
        if (radius <= 0.5f) return clampToScreen(center)
        val distance = sqrt(Random.nextFloat()) * radius
        val angle = Random.nextFloat() * 2f * PI.toFloat()
        return clampToScreen(center + Offset(cos(angle) * distance, sin(angle) * distance))
    }

    /**
     * 疾跑松手后补按一次 S。
     *
     * 轨迹：在回中落点 [center] 按下 → 12–22ms 后推到 S 方向 → 停 60–140ms → 抬起。
     * 距离取普通 S 条目（再乘「摇杆范围」倍数）的 85%–102%，方向在正下方 ±6° 抖动。
     * 它不依赖刚松开的是哪个方向键，所以 Shift+W / Shift+A / Shift+S+A 松手后
     * 都是同一个「后退一步」，不会因为前置按键不同而有时有时没有。
     */
    private fun tapSAfterSprint(center: Offset) {
        val sEntry = wasdMap[MASK_S] ?: return
        val delta = sEntry.position - (sEntry.center ?: lastWasdCenter)
        val radius = delta.getDistance()
        if (radius <= 1f) return
        val down = scriptedLanding(clampToScreen(center))
        val angle = atan2(delta.y, delta.x) +
            (Random.nextFloat() * 2f - 1f) * S_TAP_ANGLE_DEG * (Math.PI.toFloat() / 180f)
        val distance = radius * wasdRangeScale *
            (S_TAP_MIN_SCALE + Random.nextFloat() * S_TAP_SCALE_RANGE)
        val target = clampToScreen(down + Offset(cos(angle) * distance, sin(angle) * distance))
        val pointer = extraTapPointerBase + (extraTapCursor++ % 8)
        sprintSTapJob?.cancel()
        sprintSTapJob = humanizeScope.launch {
            try {
                eventInjector.injectPointer(pointer, down, scripted = true)
                delay(S_TAP_PUSH_MIN_MS + Random.nextLong(0L, S_TAP_PUSH_RANGE_MS + 1))
                eventInjector.transFormGesture(pointer, target)
                delay(S_TAP_HOLD_MIN_MS + Random.nextLong(0L, S_TAP_HOLD_RANGE_MS + 1))
            } finally {
                eventInjector.releasePointer(pointer, scripted = true)
            }
        }
    }

    /** 起点/终点方向之间的夹角；从摇杆中心起按时按大角度处理（弯得更明显）。 */
    private fun directionTurn(center: Offset, start: Offset, end: Offset): Float {
        val a = start - center
        val b = end - center
        val ra = a.getDistance()
        val rb = b.getDistance()
        if (ra < 1f || rb < 1f) return PI.toFloat()
        val cosValue = ((a.x * b.x + a.y * b.y) / (ra * rb)).coerceIn(-1f, 1f)
        return acos(cosValue)
    }

    // 方向落点偏置由 biasedDirection() 在换向时采样，这里只保留记录以便调试。
    // （无状态依赖，删除字段后行为不变。）

    /**
     * 给离散的 8 向方向点加上一次性角度/半径偏置，让每次按下的方向不再精确落在
     * 0°/45°/90°，消除「永远正北/正东北」这种机械特征。
     */
    private fun biasedDirection(center: Offset, point: Offset, sway: Float = swayFactor): Offset {
        // 与 jitterTarget 共用「WASD 方向晃动」参数，保证调小后方向点也一起收敛。
        if (sway <= 0.001f) return point
        val delta = point - center
        if (delta.getDistance() <= 0.5f) return point
        // 满幅度也只有 ±1.2°，半径最多 -0.8%，
        // 不会把 W 的推动量压到游戏的慢走/死区里。
        val maxBiasDeg = 1.2f * sway
        val rad = (Random.nextFloat() * 2f - 1f) * maxBiasDeg * (Math.PI.toFloat() / 180f)
        val radius = 1f - Random.nextFloat() * 0.008f * sway
        val cosA = cos(rad)
        val sinA = sin(rad)
        val rotated = Offset(delta.x * cosA - delta.y * sinA, delta.x * sinA + delta.y * cosA)
        return center + rotated * radius
    }

    /**
     * 人手高频毛刺：沿轨迹法线方向叠加的小幅随机偏移。
     *
     * 慢速摆动只改变整体方向，路径本身仍然是一条光滑曲线，轨迹图上会显得「太圆」。
     * 真人拇指在推杆时会有 1%–3% 半径的快速抖动，偶尔还带一次更大的抽动；
     * 这里按每次采样独立随机方向，形成锯齿状毛刺，但角度偏差仍远小于 8 向判定的 22.5°。
     */
    private fun tremorOffset(
        center: Offset,
        point: Offset,
        sway: Float = swayFactor,
        fraction: Float = 1f,
    ): Offset {
        if (sway <= 0.001f) return Offset.Zero
        val delta = point - center
        val length = delta.getDistance()
        if (length <= 1f) return Offset.Zero
        val perp = Offset(-delta.y / length, delta.x / length)
        val base = 0.005f + Random.nextFloat() * 0.02f
        val spike = if (Random.nextFloat() < 0.12f) 0.02f + Random.nextFloat() * 0.02f else 0f
        val amplitude = length * (base + spike) * sway * fraction
        return perp * (if (Random.nextBoolean()) amplitude else -amplitude)
    }

    /**
     * 按住期间的拟人轨迹。
     *
     * 以前是 55–80ms 一次的「角度 ±2.5°」小摆动，轨迹图上是一条条光滑折线。
     * 现在改成按 60Hz（[WasdScribblePath.STEP_MS]）播放一条预生成的 Catmull-Rom
     * 乱线：方向连续变化、偶尔绕圈回穿，接近真人拇指在摇杆上的真实轨迹。
     * 路径用完（约 19 秒）就换一条新的随机路径，避免出现可识别的周期。
     */
    private fun restartWasdJitter(
        pointerId: Int,
        mask: Int,
        map: KeyMap,
        baseTarget: Offset,
    ) {
        // 同一方向的长按 repeat 会反复进来；已经在跑就别重启，
        // 否则「到位后先静一段」的等待会被无限重置，驻留抖动永远不开始。
        if (wasdJitterJob?.isActive == true &&
            wasdJitterMask == mask &&
            wasdJitterPointerId == pointerId
        ) return
        wasdJitterJob?.cancel()
        wasdJitterMask = mask
        wasdJitterPointerId = pointerId
        wasdJitterJob = motionScope.launch {
            // 过渡期间不抖；再额外静默一小段，等触点真正落定后再开始驻留抖动。
            delay(wasdHoldSettleMs.coerceIn(0, 800).toLong())
            var path: List<Offset> = emptyList()
            var pathCenter: Offset? = null
            // 建路径时用的强度，用来按衰减比例把整条路径朝意图点收缩。
            var pathSway = 0f
            var index = 0
            // 乱线播完之后进入「静止 / 调一次推力」的长期阶段，下一次调整的时刻。
            var thrustNextAt = 0L
            while (isActive && wasdHumanization) {
                if (!wasdHumanization) break
                // 简易模式 / 强度归零 / 按住够久已经衰减到停止时，没有可播的路径，
                // 降频空转，避免 60Hz 白跑。
                if (swayFactor <= 0.001f) {
                    delay(Random.nextLong(IDLE_SPIN_MIN_MS, IDLE_SPIN_MAX_MS + 1))
                    continue
                }
                delay(inputSampleStepMs)
                // 过渡弧线正在铺开时不要插乱线，否则会把弧线拽乱。
                if (wasdTransitionJob?.isActive == true) continue
                // 只拖 current 触点，绝不 reanchor（见 JoystickMotion.jitter）。
                val center = map.center ?: return@launch
                // 当前时刻的强度：按住越久越小，换向后重新变大。
                val sway = swayFor(mask)
                if (sway <= SWAY_DEAD_THRESHOLD) {
                    // 乱线已经收敛：进入真人的「长期按住」形态——大部分时间静止，
                    // 偶尔调整一次推力（走→跑→微调），而不是一直抖或一直不动。
                    path = emptyList()
                    pathCenter = null
                    val now = SystemClock.uptimeMillis()
                    if (thrustNextAt == 0L) {
                        thrustNextAt = now + Random.nextLong(THRUST_IDLE_MIN_MS, THRUST_IDLE_MAX_MS + 1)
                        delay(Random.nextLong(IDLE_SPIN_MIN_MS, IDLE_SPIN_MAX_MS + 1))
                        continue
                    }
                    if (now < thrustNextAt) {
                        // 静止段：位置基本不动，但**仍然按面板频率上报**。
                        // 真机触控在手指不动时依旧以 120Hz 报点，坐标带 <1px 噪声；
                        // 「一个点都不发」在轨迹上就是一段空白，只有合成输入才这样。
                        val nx = (Random.nextFloat() * 2f - 1f) * IDLE_NOISE_PX
                        val ny = (Random.nextFloat() * 2f - 1f) * IDLE_NOISE_PX
                        joystickMotion.jitter(pointerId, mask, baseTarget + Offset(nx, ny))
                        delay(inputSampleStepMs)
                        continue
                    }
                    // A1：一次「微调动作」= 3–8 帧连续小摆动，而不是一帧跳变。
                    // 单帧跳变在轨迹上是一个孤立的点，读起来不像人在动；连续 3–8 帧
                    // 沿法线做一个 sin 包络的小摆动（1–3.5px），两端回到原位。
                    val frames = FINE_TUNE_MIN_FRAMES + Random.nextInt(FINE_TUNE_FRAME_RANGE)
                    val base = baseTarget - center
                    val baseLength = base.getDistance()
                    if (baseLength > 2f) {
                        val unit = base / baseLength
                        val perp = Offset(-unit.y, unit.x)
                        val amplitude = 1f + Random.nextFloat() * 2.5f
                        val side = if (Random.nextBoolean()) 1f else -1f
                        val thrustScale = THRUST_MIN_SCALE +
                            Random.nextFloat() * (THRUST_MAX_SCALE - THRUST_MIN_SCALE)
                        for (f in 1..frames) {
                            if (!isActive || !wasdHumanization) break
                            if (wasdTransitionJob?.isActive == true) break
                            val k = f.toFloat() / frames
                            // sin 包络：第一帧接近原位，中间最大，最后一帧回到原位。
                            val envelope = sin((PI * k).toFloat())
                            val point = center + base * (1f + (thrustScale - 1f) * envelope) +
                                perp * (amplitude * envelope * side)
                            joystickMotion.jitter(pointerId, mask, point)
                            delay(FINE_TUNE_MIN_GAP_MS +
                                Random.nextLong(0L, FINE_TUNE_GAP_RANGE_MS + 1))
                        }
                    }
                    thrustNextAt = SystemClock.uptimeMillis() +
                        Random.nextLong(THRUST_IDLE_MIN_MS, THRUST_IDLE_MAX_MS + 1)
                    delay(Random.nextLong(IDLE_SPIN_MIN_MS, IDLE_SPIN_MAX_MS + 1))
                    continue
                }
                thrustNextAt = 0L
                if (path.isEmpty() || pathCenter != center) {
                    pathSway = sway
                    path = buildScribblePath(center, baseTarget, sway)
                    pathCenter = center
                    // 从离当前触点最近的路径点开始，避免到位后第一帧瞬移。
                    index = nearestPathIndex(path, joystickMotion.target)
                    if (path.isEmpty()) {
                        delay(Random.nextLong(IDLE_SPIN_MIN_MS, IDLE_SPIN_MAX_MS + 1))
                        continue
                    }
                }
                if (index >= path.size) {
                    // 一条路径播完：换一条新的随机路径，并接回当前触点位置。
                    pathSway = sway
                    path = buildScribblePath(center, baseTarget, sway)
                    index = nearestPathIndex(path, joystickMotion.target)
                }
                // 晃动衰减时把整条路径朝意图点收缩：幅度按 sway / pathSway 等比缩小，
                // 于是「按住一会儿就不动了」是连续的收拢，而不是某一刻突然停住。
                val shrink = if (pathSway > 0.001f) (sway / pathSway).coerceIn(0f, 1f) else 0f
                val point = baseTarget + (path[index] - baseTarget) * shrink
                // 在样条路径上再叠一层高频毛刺（「到位驻留抖动」滑杆），让线更碎。
                joystickMotion.jitter(
                    pointerId,
                    mask,
                    point + tremorOffset(center, point, sway, wasdHoldTremorPx * shrink),
                )
                index++
            }
        }
    }

    private fun nearestPathIndex(path: List<Offset>, position: Offset): Int {
        if (path.isEmpty()) return 0
        var best = 0
        var bestDistance = Float.MAX_VALUE
        path.forEachIndexed { index, point ->
            val distance = (point - position).getDistanceSquared()
            if (distance < bestDistance) {
                bestDistance = distance
                best = index
            }
        }
        return best
    }

    /**
     * 生成一条围绕当前方向落点的乱线路径。
     *
     * 幅度随「WASD 方向晃动」滑杆缩放：默认 50 时约 ±0.30R，拉满约 ±0.55R。
     * 意图点距离中心太近（起按点）时不生成，避免整条路径被死区裁成一团。
     */
    private fun buildScribblePath(center: Offset, intent: Offset, sway: Float = swayFactor): List<Offset> {
        val radius = (intent - center).getDistance()
        if (radius < 8f) return emptyList()
        if (sway <= 0.001f) return emptyList()
        val amplitude = radius * (0.05f + 0.50f * sway)
        return WasdScribblePath.generate(
            center = center,
            intent = intent,
            joystickRadius = radius,
            amplitude = amplitude,
            random = Random(System.nanoTime()),
        )
    }

    /**
     * 持键期间的触点微抖。
     *
     * 只对「单点落位」的按键生效：滑动类按键（position != end）的落点本身就在
     * 矩形内随机，再按锚点抽动会把触点拽回角落，破坏滑动语义。
     * 只发 MOVE，绝不重新 DOWN —— 重新按下会打断连发/开火状态。
     */
    /**
     * 持键期间的触点微抖（HOLD / MIXED）。
     *
     * **必须是围绕当前落点的小步游走**，不能每次重新在按钮里撒一个点：
     * `transFormGesture` 是绝对定位，一次大跳会在轨迹上直接画出一条跨按钮的直线
     * （5.5.3 把落点范围放大到整个按钮之后，这条线变得非常显眼，表现为「按住时
     * 偶尔闪一道直线」）。真人按住不动时手指只在 2–4px 内漂。
     */
    private fun startKeyJitter(pointerId: Int, map: KeyMap) {
        stopKeyJitter(pointerId)
        if (!keyHumanization || strengthFactor <= 0.001f) return
        if (map.end != map.position) return
        val anchor = map.position
        val drift = KEY_HOLD_DRIFT_BASE_PX + KEY_HOLD_DRIFT_RANGE_PX * strengthFactor
        keyJitterJobs[pointerId] = humanizeScope.launch {
            var offset = Offset.Zero
            while (isActive) {
                delay(nextJitterDelay())
                if (!keyHumanization || strengthFactor <= 0.001f) break
                val step = 0.4f + Random.nextFloat() * 1.1f
                val angle = Random.nextFloat() * (2f * PI.toFloat())
                offset = Offset(
                    (offset.x + cos(angle) * step).coerceIn(-drift, drift),
                    (offset.y + sin(angle) * step).coerceIn(-drift, drift),
                )
                eventInjector.transFormGesture(pointerId, anchor + offset)
            }
        }
    }

    private fun stopKeyJitter(pointerId: Int) {
        keyJitterJobs.remove(pointerId)?.cancel()
    }

    private fun stopAllKeyJitter() {
        keyJitterJobs.values.forEach { it.cancel() }
        keyJitterJobs.clear()
    }

    /**
     * TAP 的松手由脉冲定时器负责，触点不是「按住」状态，抽动会打乱点击节奏；
     * 其它模式只要 handler 报告仍在按下就持续微抖。
     */
    private fun syncHeldJitter(pointerId: Int, pressed: Boolean, mode: TouchMode, map: KeyMap) {
        if (pressed && mode != TouchMode.TAP) startKeyJitter(pointerId, map) else stopKeyJitter(pointerId)
    }

    /** TAP 按下与抬起之间补一帧小幅位移：真实手指不会在两次采样之间完全静止。 */
    private fun tapWiggle(pointerId: Int, map: KeyMap) {
        // 只挪 1–2px：这里如果复用整按钮范围的采样，会在按下点与抬起点之间
        // 画出一条明显的短线（TAP 只有一帧，看起来就是一道闪线）。
        val step = 1f + Random.nextFloat()
        val angle = Random.nextFloat() * (2f * PI.toFloat())
        eventInjector.transFormGesture(
            pointerId,
            map.position + Offset(cos(angle) * step, sin(angle) * step),
        )
    }

    /** 普通按键的触点位置加随机抖动（仅当「其他按键拟人化」开启时）。 */
    private fun humanizedMap(map: KeyMap): KeyMap {
        if (!keyHumanization || strengthFactor <= 0.001f) return map
        val j = jitterOffset(map)
        // 落点范围现在覆盖整个按钮，贴边的按钮加上抖动就会跑到屏幕外。
        // 触点出现在屏幕边界之外是人手不可能做出的事，必须在注入前夹住。
        return map.copy(
            position = clampToScreen(map.position + j),
            end = map.end?.let { clampToScreen(it + j) },
        )
    }


    @Volatile
    private var shootingMode = false
    private val _shootingModeFlow = MutableStateFlow(false)
    val shootingModeFlow = _shootingModeFlow.asStateFlow()

    /**
     * The hardware keyCode (e.g. KEYCODE_GRAVE for the backtick) that
     * is bound to the on-screen "shooting mode" toggle. Resolved from the
     * current items' SHOOTING_MODE FixedKey during [updateKeyMapping], falling
     * back to [KeyEvent.KEYCODE_GRAVE] when no such button exists. Kept here as a
     * dedicated field (rather than read from AppConfig) so the user can
     * rebind the toggle from the floating window itself.
     */
    @Volatile
    var shootingModeKeyCode: Int = KeyEvent.KEYCODE_GRAVE
    /** ` 键自定义区域顶点（相对该键左上角）；空 = 默认方形，注入点取按钮中心。 */
    @Volatile
    var shootingAreaOffsets: List<Offset> = emptyList()

    // 射击模式瞄准触点：从准心（SHOOTING_MODE 按钮位置）出发，随鼠标相对位移移动。
    // 触点拖到屏幕边缘时自动「抬按回中」到准心。拖拽式视角的游戏（三角洲/和平精英等）
    // 读到的是触点位移增量，若直接瞬移回中会反向甩视角；只有「抬起 + 在准心重按」才能在
    // 不反向甩的前提下获得持续转向能力（等价于 PC 上鼠标移到鼠标垫边缘后抬起重放）。
    // 熊猫映射的 sight 准星正是这个机制，还配有「屏幕边缘抬起延迟」/「鼠标活动区域」。
    private var aimPosition = Offset.Zero
    private var aimCenter = Offset.Zero

    // 上次射击模式移动的时间戳。空闲超过 [aimIdleReanchorMs] 后，下一次移动前
    // 先抬指重按（模拟真人换手指位置），轨迹上会自然出现断点；0 = 关闭。
    private var lastAimMoveTime = 0L
    var aimIdleReanchorMs: Long = AIM_IDLE_REANCHOR_MS

    /** 当前瞄准回中预设，参数集中在 [AimRecenterMode]，可在设置里随时切换。 */
    var aimRecenterMode: AimRecenterMode = AimRecenterMode.INSTANT

    // 屏幕尺寸（width, height），由 FloatingWindowStateManager 注入。为 0 时退化为
    // 不回中（保持旧行为），避免在未初始化时误判越界。
    var screenSize: Offset = Offset.Zero

    // 回中边界留白（px）：触点在距屏幕边缘此距离内即回中，避免触点压到物理边缘像素。
    private var aimEdgeMargin = 8f

    // 回中节流：两次回中之间的最小间隔（ms，可在设置里调）。快速甩鼠标（高灵敏度）时
    // 触点连续越界，若不限流就会高频「抬按回中」，aim 触点反复 POINTER_UP/DOWN，
    // 多指↔单指切换会触发游戏重置摇杆触点（WASD 断触）。
    // 纯转向（没有按 WASD）时自动降到 [AIM_RECENTER_IDLE_MS]，让边界跟手更紧。
    @Volatile
    var recenterMinIntervalMs = 50L
    private var lastRecenterTime = 0L

    private fun effectiveRecenterIntervalMs(): Long =
        AimRecenterMode.recenterIntervalMs(recenterMinIntervalMs, wasdMask != 0)

    /**
     * 越界后没发出去的位移。
     *
     * 快速甩动时一次位移可能远超活动范围；直接丢弃会让视角「少转一截」。这里把溢出量
     * 缓存起来，回中后从新落点继续补发，等价于手游玩家「滑一下→抬手→再滑一下」的
     * 分片滑动。为避免无限追帧，单次最多缓存 [MAX_AIM_OVERFLOW_FACTOR] 个半宽。
     */
    private var pendingAimOverflow = Offset.Zero
    private var overflowDrainJob: Job? = null

    /**
     * 开火时是否使用「整屏自由视角」。
     *
     * 开火期间视角不再套用鼠标活动范围，而是用整块屏幕当行程：
     * 只有顶到屏幕边缘才回中一次，落点偏到对侧，所以可以连续 360° 转。
     * 松火后自动把触点收回原活动范围。
     */
    @Volatile
    var fireFreeAimEnabled = true
    private var fireFreeAimActive = false
    /** 当前按下的开火/开镜键（键盘路径与鼠标路径都会登记）。 */
    private val activeFireKeys = HashSet<Int>(4)

    private fun isFireHeld(): Boolean = activeFireKeys.isNotEmpty()

    var onCursorRecenter: ((Offset) -> Unit)? = null
    var mousePointerPosition = Offset.Zero
    var appConfig = AppConfig.Default

    // 全局默认模式（由 appConfig 配置）。setCancelableTouchMode / setNormalBtnTouchMode
    // 仍会更新这里，供 touchMode == null 的按键回退。
    private var cancelableTouchMode: TouchMode = TouchMode.TAP
    private var normalTouchMode: TouchMode = TouchMode.TAP

    // 按需创建的 handler 缓存，供每键独立模式复用。
    private val normalHandlers = HashMap<TouchMode, MultiModeTouchHandler>()
    private val cancelableHandlers = HashMap<TouchMode, MultiModeTouchHandler>()

    // keyCode -> 该键覆盖的触摸模式（在 updateKeyMapping 里填充，null 键不出现）。
    private val keyTouchMode = HashMap<Int, TouchMode>()

    /* ---------- wheel (轮盘) state ---------- */

    private var wheelActive = false
    private var wheelPointerId = -1
    private var wheelCenter = Offset.Zero
    private var wheelAngleDeg = 0f
    // 轮盘触点绕中心旋转的半径（px）。滚轮每格转动 wheelStepDeg 度。
    private var wheelRadius = 50f
    private var wheelControlPointerId = -1
    private var wheelOffset = Offset.Zero
    private val wheelRadii = mutableMapOf<Int, Float>()
    /** 每个轮盘按钮的旋转中心相对按钮中心的偏移。 */
    private val wheelCenterOffsets = mutableMapOf<Int, Offset>()
    private val _wheelCursor = MutableStateFlow<Offset?>(null)
    val wheelCursor = _wheelCursor.asStateFlow()
    val isWheelActive: Boolean get() = wheelActive
    val wheelCenterPosition: Offset get() = wheelCenter
    val wheelRadiusPx: Float get() = wheelRadius
    private val wheelStepDeg = 30f
    /**
     * 轮盘触点的几何拟真。旧实现把触点精确放在 `中心 + 半径·(cosθ, sinθ)` 上，
     * 转起来是一条正圆（半径方差 0、每圈闭合到同一点）——见 [WheelOrbit] 的注释。
     */
    private val wheelOrbit = WheelOrbit()

    private fun keyId(keyCode: Int): Int =
        keyIdMap.getOrPut(keyCode) { nextKeyId++ }

    /* ---------- touch mode ---------- */

    fun setCancelableTouchMode(mode: TouchMode) {
        cancelableTouchMode = mode
    }

    fun setNormalBtnTouchMode(mode: TouchMode) {
        normalTouchMode = mode
    }

    private fun normalHandler(mode: TouchMode): MultiModeTouchHandler =
        normalHandlers.getOrPut(mode) {
            when (mode) {
                TouchMode.TAP -> TapModeTouchHandler(eventInjector, ::tapWiggle)
                TouchMode.HOLD -> HoldModeTouchHandler(eventInjector)
                TouchMode.WHEEL -> throw IllegalArgumentException("WHEEL is handled by the wheel state machine")
            }
        }

    private fun cancelableHandler(mode: TouchMode): MultiModeTouchHandler =
        cancelableHandlers.getOrPut(mode) {
            when (mode) {
                TouchMode.TAP -> CancelableTapModeTouchHandler(eventInjector)
                TouchMode.HOLD -> CancelableHoldModeTouchHandler(eventInjector)
                TouchMode.WHEEL -> throw IllegalArgumentException("WHEEL is handled by the wheel state machine")
            }
        }



    private fun setShootingMode(enabled: Boolean) {
        if (shootingMode == enabled) return

        shootingMode = enabled
        _shootingModeFlow.value = enabled
        if (!enabled) {
            fireFreeAimActive = false
            activeFireKeys.clear()
        }
    }


    /** Snapshot of the key codes that are physically held down right now. */
    fun heldKeyCodes(): Set<Int> = pressedKeyCodes.toSet()

    /**
     * Re-issues a press for keys that are still physically held after the
     * mapping was replaced by a profile switch.
     *
     * [updateKeyMapping] lifts every contact, so without this a held W would
     * silently stop working until the user released and pressed it again —
     * very visible when switching profile mid-run.
     */
    fun replayHeldKeys(keyCodes: Collection<Int>) {
        keyCodes.forEach { keyCode ->
            val wasdBit = keyToWasdMask(keyCode)
            val sprintBit = keyToSprintMask(keyCode)
            val hasWasd = pointerIds.containsKey(KEYCODE_WASD)
            val handlesAsWasd = wasdBit != 0 && hasWasd
            when {
                // Explicit Shift mapping wins over the optional WASD sprint
                // modifier. Several bundled presets intentionally bind Shift
                // to an on-screen button while also containing a WASD group.
                sprintBit != 0 && hasWasd && !keyMap.containsKey(keyCode) -> {
                    wasdMask = wasdMask or sprintBit
                    handleWasd(pointerIds[KEYCODE_WASD]!!)
                }

                handlesAsWasd -> {
                    val pointerId = pointerIds[KEYCODE_WASD] ?: return@forEach
                    wasdMask = wasdMask or wasdBit
                    handleWasd(pointerId)
                }

                else -> {
                    val pointerId = pointerIds[keyCode] ?: return@forEach
                    if (keyCode != shootingModeKeyCode &&
                        (keyTouchMode[keyCode] ?: normalTouchMode) == TouchMode.HOLD) {
                        handleKeyDown(keyCode, pointerId)
                    }
                }
            }
        }
    }

    fun heldMouseButtons(): Set<Int> = heldMouseButtons.toSet()
    fun replayHeldMouseButtons(buttons: Set<Int>) {
        heldMouseButtons.clear()
        buttons.forEach { button ->
            val key = mouseButtonKeyCode(button) ?: return@forEach
            // A profile/layout change must not retrigger a one-shot macro.
            if (key == shootingModeKeyCode || isMacroTrigger(key)) heldMouseButtons.add(button)
            else handleMouseButton(button, true)
        }
    }

    /**
     * Re-presses the shooting-mode contact after a profile switch.
     *
     * Shooting mode keeps a contact down at the SHOOTING_MODE button for as
     * long as it is enabled, and [updateKeyMapping] lifts it along with
     * everything else. Without this the state would claim "shooting mode on"
     * — so [handlePointerMove] stops moving the cursor — while the game no
     * longer sees the aim contact. Aiming stays dead until the user toggles
     * the mode off and back on.
     */
    fun restoreShootingModeContact() {
        if (!shootingMode) return
        val key = shootingModeKeyCode
        val pointerId = pointerIds[key]
        val mapping = keyMap[key]
        if (pointerId == null || mapping == null) {
            // The new profile has no shooting-mode contact. Keeping the flag
            // true would hide/lock the normal cursor while all aim movement is
            // dropped, leaving the user stuck in a mode they cannot use.
            setShootingMode(false)
            aimCenter = Offset.Zero
            aimPosition = Offset.Zero
            return
        }

        // 切换预设会重建映射，重新锚定回中基准到 SHOOTING_MODE 按钮位置（可拖动准心）。
        // 若设置了回中范围，则在范围内随机取点。
        val center = randomLandingPoint(shootingBasePoint(mapping.position))
        aimCenter = center
        aimPosition = center
        lastAimMoveTime = 0L
        eventInjector.injectPointer(pointerId, center)
    }

    /* ---------- key events ---------- */

    fun handleKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN || event.action == KeyEvent.ACTION_UP) {
            if (macroEdge(event.keyCode, event.action == KeyEvent.ACTION_DOWN, event.repeatCount > 0)) return true
        }
        val wasdBit = keyToWasdMask(event.keyCode)
        val sprintBit = keyToSprintMask(event.keyCode)
        val hasWasd = pointerIds.containsKey(KEYCODE_WASD)
        val handlesAsWasd = wasdBit != 0 && hasWasd
        // 光标模式（`` ` `` 唤出鼠标）下可以选择不响应 WASD：用鼠标点界面时，
        // 手还搭在键盘上很容易误触摇杆，角色会突然乱跑。只挡 WASD 与 Shift。
        if ((wasdBit != 0 || sprintBit != 0) && hasWasd && blockWasdInCursorMode && !shootingMode) {
            if (event.action == KeyEvent.ACTION_DOWN) pressedKeyCodes.add(event.keyCode)
            else pressedKeyCodes.remove(event.keyCode)
            return true
        }
        val pointerIdKey = if (handlesAsWasd) KEYCODE_WASD else event.keyCode
        val pointerId = pointerIds[pointerIdKey]

        // Shift 作为 WASD 疾跑修饰键（当存在 WASD 摇杆时）。按下时把疾跑位并入
        // wasdMask，让摇杆沿中心方向延长到疾跑档，而不是触发独立的 SPRINT 按钮。
        if (sprintBit != 0 && hasWasd && !keyMap.containsKey(event.keyCode)) {
            val wasdPointerId = pointerIds[KEYCODE_WASD]!!
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    if (!pressedKeyCodes.add(event.keyCode)) return true
                    wasdMask = wasdMask or sprintBit
                    sprintReleaseAtMs = 0L
                    handleWasd(wasdPointerId)
                }

                MotionEvent.ACTION_UP -> {
                    pressedKeyCodes.remove(event.keyCode)
                    if (pressedKeyCodes.none { keyToSprintMask(it) != 0 })
                        wasdMask = wasdMask and sprintBit.inv()
                    // 方向键还按着就松了 Shift：疾跑在这一刻结束，但抬指要等方向键也
                    // 松开。先把时刻记下来，等方向键松手时按「疾跑松手」处理。
                    if (wasdMask and (MASK_W or MASK_A or MASK_S or MASK_D) != 0) {
                        sprintReleaseAtMs = SystemClock.uptimeMillis()
                    }
                    handleWasd(wasdPointerId)
                }
            }
            return true
        }

        // Nothing mapped: hand the event back to the game.
        if (pointerId == null) return false

        when (event.action) {
            MotionEvent.ACTION_DOWN -> {
                // Auto-repeat: only the first DOWN of a hold counts.
                if (event.keyCode == shootingModeKeyCode) {
                    if (!shootingPress.down(event.downTime, event.repeatCount)) return true
                    pressedKeyCodes.add(event.keyCode)
                } else if (!pressedKeyCodes.add(event.keyCode)) return true
                // The press edge belongs to the mapping.
                // is also mapped still triggers its action here, with no
                // added latency.
                if (pointerId != null) {
                    if (handlesAsWasd) {
                        wasdMask = wasdMask or wasdBit
                        wasdDirectionOrder.remove(wasdBit)
                        wasdDirectionOrder.addLast(wasdBit)
                        handleWasd(pointerId)
                    } else {
                        handleKeyDown(event.keyCode, pointerId)
                    }
                }
                return true
            }

            MotionEvent.ACTION_UP -> {
                if (!pressedKeyCodes.remove(event.keyCode)) return true

                // Release against the mapping that received the press, i.e.
                // the profile we are about to leave.
                if (pointerId != null) {
                    if (handlesAsWasd) {
                        wasdMask = wasdMask and wasdBit.inv()
                        wasdDirectionOrder.remove(wasdBit)
                        handleWasd(pointerId)
                    } else {
                        handleKeyUp(event.keyCode, pointerId)
                    }
                }

                return true
            }
        }
        return false
    }

    /* ---------- WASD ---------- */

    private fun handleWasd(pointerId: Int) {
        // Resolve opposite directions before lookup. W+S and A+D used to have
        // no entry in wasdMap, so the joystick stayed at its previous position
        // until another key changed the mask. Treat opposite axes as neutral.
        val rawDirectionMask = wasdMask and (MASK_W or MASK_A or MASK_S or MASK_D)
        // 同时按住相反方向时不再当成中立：用最后按下的那个方向，避免 A→D 交替时
        // 触点被松开回中、再从原点重新按下（表现为瞬移/直线穿心）。
        val latestVertical = wasdDirectionOrder.lastOrNull { it == MASK_W || it == MASK_S } ?: 0
        val latestHorizontal = wasdDirectionOrder.lastOrNull { it == MASK_A || it == MASK_D } ?: 0
        val vertical = when {
            rawDirectionMask and MASK_W != 0 && rawDirectionMask and MASK_S == 0 -> MASK_W
            rawDirectionMask and MASK_S != 0 && rawDirectionMask and MASK_W == 0 -> MASK_S
            rawDirectionMask and MASK_W != 0 && rawDirectionMask and MASK_S != 0 -> latestVertical
            else -> 0
        }
        val horizontal = when {
            rawDirectionMask and MASK_A != 0 && rawDirectionMask and MASK_D == 0 -> MASK_A
            rawDirectionMask and MASK_D != 0 && rawDirectionMask and MASK_A == 0 -> MASK_D
            rawDirectionMask and MASK_A != 0 && rawDirectionMask and MASK_D != 0 -> latestHorizontal
            else -> 0
        }
        val directionMask = vertical or horizontal
        // 「松手是否回中」只在**疾跑**下才有意义：疾跑的触点被推到摇杆外圈，
        // 松手时把手指收回来再抬起，才不会在下一帧从屏幕边缘重新起拖。
        // 普通移动（W / 单个方向 / WA、WD 这类复合）松手就是真的松手——直接抬指，
        // 不画那 80ms 的收回弧线。旧实现对所有情况都回中，平时走动时轨迹里每次
        // 松开都会多出一段朝中心的连线，既多余也不像人手。
        val wasSprinting = joystickMotion.activeMask and MASK_SPRINT != 0
        if (directionMask == 0) {
            stopWasdJitter()
            stopWasdTransition()
            // 松手顺序可能是「先松方向再松 Shift」，也可能是「先松 Shift 再松方向」。
            // 后一种在抬指这一刻 activeMask 里已经没有疾跑位了，用 Shift UP 时记下的
            // 时刻兜住，否则同一次疾跑的收尾会因为松手顺序不同而不一样。
            val sprintJustEnded = wasSprinting || (sprintReleaseAtMs != 0L &&
                SystemClock.uptimeMillis() - sprintReleaseAtMs <= SPRINT_RELEASE_MEMORY_MS)
            sprintReleaseAtMs = 0L
            if (sprintJustEnded) {
                // 松开所有方向键不立刻抬指：先用几步把触点收向中心再 UP。
                // 期间若按下新方向，会取消回中并从当前位置接弧，避免「回中心再出发」。
                startWasdReturnToCenter(pointerId)
            } else {
                wasdReturnJob?.cancel()
                wasdReturnJob = null
                // 普通移动：直接放开触摸，不回中。
                joystickMotion.update(pointerId, 0, Offset.Zero, Offset.Zero)
            }
            return
        }
        wasdReturnJob?.cancel()
        wasdReturnJob = null
        // 新方向已经开始推杆，上一条疾跑遗留的补按 S 立刻结束（触点会被 finally 抬起），
        // 否则两个触点会在摇杆上同时按着，游戏读到的是抖动的方向。
        sprintSTapJob?.cancel()
        sprintSTapJob = null

        // 疾跑只看「当前解析后的方向」：纯 S 不疾跑，S+A / S+D 允许疾跑；
        // 松开 S 后立即恢复，不再需要重按 Shift。
        val sprintAllowed = sprintGate.allowed(
            backwardHeld = directionMask and MASK_S != 0,
            lateralHeld = directionMask and (MASK_A or MASK_D) != 0,
        )
        val requestedMask = directionMask or (if (sprintAllowed) wasdMask and MASK_SPRINT else 0)
        // Profiles with sprintScale <= 1 do not create sprint entries. Shift
        // should not freeze movement in that case; fall back to normal speed.
        val effectiveMask = if (wasdMap.containsKey(requestedMask)) requestedMask else directionMask
        val entry = wasdMap[effectiveMask]
        if (entry == null) {
            stopWasdJitter()
            stopWasdTransition()
            return
        }
        // 每次换向/重新按下都重采样一次推力，真实拇指每次推的幅度并不相同：
        // 疾跑在 1.50–1.68 倍之间（始终超过 +50%）；普通移动只向上浮动 0–8%
        // （幅度随「WASD 晃动」缩放），不会低于基准、掉进游戏的慢走/死区。
        if (pressVariationMask != effectiveMask) {
            pressVariationMask = effectiveMask
            pressVariation = if (effectiveMask and MASK_SPRINT != 0) {
                1f + Random.nextFloat() * SPRINT_VARIATION_RANGE
            } else {
                1f + Random.nextFloat() * WALK_VARIATION_RANGE * swayFactor
            }
            // 落点也带一次随机：半径只向外延伸（避免推进死区），角度只偏 2° 上下，
            // 让每次按下的落点都略有差异，而不是永远精确落在同一个像素上。
            val sprinting = effectiveMask and MASK_SPRINT != 0
            // 落点半径在 0.97–1.05（普通）/ 0.97–1.035（疾跑）之间随机：
            // 保留少量向内收缩，让外圈有厚度，不再是一条贴边的亮线；
            // 最低仍为 97%，远高于慢走死区。
            val landingInset = Random.nextFloat() * 0.03f
            pressLandingScale = if (sprinting) {
                1f - landingInset + Random.nextFloat() * SPRINT_LANDING_RADIUS_RANGE
            } else {
                1f - landingInset + Random.nextFloat() * WALK_LANDING_RADIUS_RANGE
            }
            val maxAngleDeg = if (sprinting) SPRINT_LANDING_ANGLE_DEG else WALK_LANDING_ANGLE_DEG
            pressLandingAngle = (Random.nextFloat() * 2f - 1f) * maxAngleDeg * (Math.PI.toFloat() / 180f)
            // 方向偏移：把 8 向的离散角度抹成连续方向。每次换向重新采样一次，
            // 按住期间保持稳定（否则方向会一直漂，人没法瞄准）。
            pressAngleJitter = (Random.nextFloat() * 2f - 1f) * wasdAngleJitterDeg *
                (Math.PI.toFloat() / 180f)
            // 新按压段从「无额外摆动」开始，随后由 advanceSway() 缓慢漂移。
            swayPhase = 0f
            swayPhaseTarget = 0f
            swayRadius = 1f
            swayRadiusTarget = 1f
            // 换向/重新按下：把晃动衰减计时归零，这一段重新「先动后静」。
            noteWasdSwayAnchor()
        }
        val nominal = entry.center!!.let { center ->
            val delta = (entry.position - center) * (pressVariation * pressLandingScale * wasdRangeScale)
            // 先叠方向偏移（8 向 → 连续角度），再叠落点角度抖动。
            val angle = pressAngleJitter + pressLandingAngle
            val cosA = cos(angle)
            val sinA = sin(angle)
            center + Offset(delta.x * cosA - delta.y * sinA, delta.x * sinA + delta.y * cosA)
        }
        val rawTarget = if (wasdHumanization) {
            // 每次换向时由 biasedDirection 重新采样偏置；再叠加低频微抖。
            jitterTarget(entry.center!!, biasedDirection(entry.center!!, nominal, swayFor(effectiveMask)))
        } else nominal
        // 摇杆落点同样不能出屏：贴边的摇杆 + 随机偏移会越界。
        val target = clampToScreen(rawTarget)
        val directionChanged = joystickMotion.activeMask != effectiveMask
        // 过渡期间同一方向的按键重复（长按 W/D 的系统 repeat）不能把触点提前拉到终点，
        // 否则 80ms 的弧线只走了第一帧就被截断。
        if (!directionChanged && wasdTransitionJob?.isActive == true) return
        val starting = joystickMotion.activeMask == 0
        // 方向真的变化时才换代：让上一段已经入队的 MOVE 立即失效，
        // 避免「按 A 时先把 W 的旧轨迹走完」的拖尾。DOWN/UP 不受代次过滤。
        if (directionChanged || starting) {
            wasdGeneration++
            transitionPointerId = pointerId
            eventInjector.setMoveGeneration(pointerId, wasdGeneration)
        }
        val actualStart = joystickMotion.target
        val center = entry.center!!
        lastWasdCenter = center
        // 新按下的**起点**来自「回中/出发圆」内的均匀随机点（不是摇杆正中心）。
        // 真人按浮动摇杆时手指落在圆内任意位置，再沿弧线推到方向点；固定落在中心
        // 会让每次起按的 DOWN 坐标完全相同，是最容易被读出来的一条。
        val startPoint = if (starting) randomPressStart(center, target) else actualStart
        val wantsTransition = wasdTransitionEnabled &&
            (directionChanged || starting) &&
            startPoint != target
        // 返回 false 表示 update 把落点交给过渡协程；触点轨迹由注入层统一录制，
        // 过渡的每个中间点都会按真实注入坐标落到轨迹里。
        val moved = joystickMotion.update(
            pointerId,
            effectiveMask,
            center,
            target,
            sendTarget = !wantsTransition,
            reanchorOnSprint = !wantsTransition,
            startOffset = startPoint,
            // DOWN 点必须和过渡起点同一个坐标：否则按下后第一帧就会从出发点跳到
            // 过渡起点，游戏会看到一次不自然的瞬移。
            downPoint = startPoint,
        )
        if (moved) {
            stopWasdTransition()
        } else {
            startWasdTransition(
                pointerId,
                effectiveMask,
                center,
                startPoint,
                target,
                starting,
            )
        }
        if (wasdHumanization) {
            restartWasdJitter(pointerId, effectiveMask, entry, nominal)
        } else stopWasdJitter()
    }

    /* ---------- normal keys ---------- */

    private fun handleKeyDown(keyCode: Int, pointerId: Int) {
        if (keyCode in mouseHoldKeys) activeFireKeys.add(keyCode)
        Log.d("KeySyncInput", "KEY code=$keyCode pointer=$pointerId mapping=${keyMap[keyCode]}")
        keyMap[keyCode]?.let {
            if (keyCode == shootingModeKeyCode) {
                toggleShootingMode()
                return
            }
            if (it.type == KeymapType.CANCELABLE) {
                val handler = cancelableHandler(keyTouchMode[keyCode] ?: cancelableTouchMode)
                val id = keyId(keyCode)
                val wasPressed = cancelToggle[id] ?: false
                cancelToggle[id] = if (wasPressed) {
                    cancelKeyMap[keyCode]?.let { cancelMap ->
                        handler.handleTouchEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode), wasPressed, pointerId, cancelMap)
                    } ?: false
                } else {
                    handler.handleTouchEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode), wasPressed, pointerId, humanizedMap(it))
                }
            } else {
                val mode = keyTouchMode[keyCode] ?: normalTouchMode
                if (mode == TouchMode.WHEEL) {
                    // 轮盘：按住按钮后移动同一触点选择，松开确认。
                    if (wheelActive) return
                    wheelActive = true
                    wheelPointerId = pointerId
                    wheelRadius = (wheelRadii[keyCode] ?: 50f).coerceIn(10f, 1500f)
                    // 旋转中心默认就是按钮中心；可在按钮设置里加偏移，让圆心与按钮分离。
                    wheelCenter = it.position + (wheelCenterOffsets[keyCode] ?: Offset.Zero)
                    wheelOffset = Offset.Zero
                    wheelAngleDeg = 0f
                    // Drag the same finger that opened the wheel, around this button.
                    wheelControlPointerId = pointerId
                    mappingPressed[keyId(keyCode)] = true
                    // 落点由 WheelOrbit 采样：不是精确圆心，边界也从这一刻起随机化。
                    val start = wheelOrbit.begin(wheelCenter, wheelRadius)
                    wheelOffset = start - wheelCenter
                    eventInjector.injectPointer(pointerId, start)
                    _wheelCursor.value = start
                } else {
                    val handler = normalHandler(mode)
                    val id = keyId(keyCode)
                    val wasPressed = mappingPressed[id] ?: false
                    val pressedMap = humanizedMap(it)
                    mappingPressed[id] = handler.handleTouchEvent(
                        KeyEvent(KeyEvent.ACTION_DOWN, keyCode),
                        wasPressed,
                        pointerId,
                        pressedMap
                    )
                    syncHeldJitter(pointerId, mappingPressed[id] ?: false, mode, pressedMap)
                }
            }
        }
    }

    private fun handleKeyUp(keyCode: Int, pointerId: Int) {
        // The toggle owns a persistent aim contact; normal UP handlers must not lift it.
        if (keyCode == shootingModeKeyCode) return
        activeFireKeys.remove(keyCode)
        stopKeyJitter(pointerId)
        val id = keyId(keyCode)
        keyMap[keyCode]?.let {
            if (it.type == KeymapType.CANCELABLE){
                val handler = cancelableHandler(keyTouchMode[keyCode] ?: cancelableTouchMode)
                val wasPressed = cancelToggle[id] ?: false
                cancelToggle[id] = if (wasPressed) {
                    cancelKeyMap[keyCode]?.let { cancelMap ->
                        handler.handleTouchEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode), wasPressed, pointerId, cancelMap)
                    } ?: false
                } else {
                    handler.handleTouchEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode), wasPressed, pointerId, it)
                }
                return
            }
            val mode = keyTouchMode[keyCode] ?: normalTouchMode
            if (mode == TouchMode.WHEEL) {
                // 松开轮盘键：释放触点，确认当前角度指向的选择。
                if (wheelActive && wheelPointerId == pointerId) {
                    stopWheel()
                }
                mappingPressed[id] = false
            } else {
                val handler = normalHandler(mode)
                val wasPressed = mappingPressed[id] ?: false
                mappingPressed[id] = handler.handleTouchEvent(
                    KeyEvent(KeyEvent.ACTION_UP, keyCode),
                    wasPressed,
                    pointerId,
                    it
                )
            }
        } ?: eventInjector.releasePointer(pointerId)
    }

    /* ---------- mouse ---------- */

    fun handleMouseButton(button: Int, pressed: Boolean): Boolean {
        Log.d("KeySyncInput", "MOUSE button=$button pressed=$pressed shooting=$shootingMode")
        if (pressed) {
            if (!heldMouseButtons.add(button)) return true
        } else if (!heldMouseButtons.remove(button)) return true
        val keyCode = mouseButtonKeyCode(button) ?: return false
        if (macroEdge(keyCode, pressed)) return true
        if (keyCode == shootingModeKeyCode) {
            if (!pressed) return false
            toggleShootingMode()
            return true
        }
        val pointerId = pointerIds[keyCode] ?: return false

        if (!shootingMode) {
            // 光标模式（鼠标已切出瞄准）：左键/右键在光标位置注入一次原生点击，
            // 可以操作游戏/系统 UI。注意这是「点到哪就点哪」——如果光标恰好落在
            // 开火/右键按钮上，游戏会把它当成真的点了那个按钮（这是有意为之，
            // 详见 README「光标模式的按键语义」）。
            if (button == MotionEvent.BUTTON_PRIMARY || button == MotionEvent.BUTTON_SECONDARY) {
                simulateNativeClick(pointerId = pointerId, pressed = pressed)
                return true
            }
        }

        if (keyCode !in mouseHoldKeys || keyTouchMode[keyCode] == TouchMode.WHEEL) {
            if (pressed) handleKeyDown(keyCode, pointerId) else handleKeyUp(keyCode, pointerId)
            return true
        }
        keyMap[keyCode]?.let {
            val m = humanizedMap(it)
            if (pressed) {
                activeFireKeys.add(keyCode)
                eventInjector.injectPointer(pointerId, m.position, m.end!!)
                syncHeldJitter(pointerId, true, TouchMode.HOLD, m)
            } else {
                activeFireKeys.remove(keyCode)
                stopKeyJitter(pointerId)
                eventInjector.releasePointer(pointerId)
            }
        }
        return true
    }

    private fun stopWheel() {
        if (!wheelActive) return
        wheelOrbit.end()
        eventInjector.releasePointer(wheelPointerId)
        wheelActive = false
        _wheelCursor.value = null
        wheelPointerId = -1
        wheelControlPointerId = -1
    }

    fun handlePointerMove(position: Offset): Boolean {
        if (wheelActive) {
            val previous = _wheelCursor.value ?: wheelCenter
            // 意图位移允许略微超出可见半径（1.15×）：多出来的部分只用来决定贴边界时
            // 的角度，反向拉动时不会出现死区。真正的落点由 WheelOrbit 生成——超出半径
            // 时贴着一条不规则闭合曲线走，而不是被投影到正圆上。
            wheelOffset = withinWheel(wheelOffset + position, wheelRadius * 1.15f)
            // 轮盘是独立按钮的 360° 交互，只受自己的半径和屏幕边缘约束，
            // 不能套用射击模式的鼠标活动范围（否则左侧轮盘会被拉到右侧准心附近）。
            val target = clampToScreen(wheelOrbit.placeAtIntent(wheelOffset))
            // Use coalesced deltas, as aiming does, to avoid a high-polling mouse backlog.
            if (target != previous) eventInjector.updatePointerPosition(wheelControlPointerId, target - previous)
            _wheelCursor.value = target
            return true
        }
        if (shootingMode) {
            val pointerId = pointerIds[shootingModeKeyCode] ?: return false
            if (!position.x.isFinite() || !position.y.isFinite()) return true
            val now = SystemClock.uptimeMillis()
            // 开火期间：视角与「鼠标活动范围」解耦，改用整屏行程，可持续 360°。
            if (fireFreeAimEnabled && isFireHeld()) {
                if (!fireFreeAimActive) {
                    fireFreeAimActive = true
                    // 普通瞄准的溢出发补任务不要串进来。
                    pendingAimOverflow = Offset.Zero
                    overflowDrainJob?.cancel()
                }
                handleFireFreeAimMove(pointerId, position)
                lastAimMoveTime = now
                return true
            }
            if (fireFreeAimActive) {
                // 松火：把触点收回到原来的小活动范围里，避免下一次普通瞄准跳变。
                fireFreeAimActive = false
                pendingAimOverflow = Offset.Zero
                val landing = clampAimToBounds(aimPosition)
                if ((landing - aimPosition).getDistance() > 1f) {
                    eventInjector.releasePointer(pointerId)
                    eventInjector.injectPointer(pointerId, landing)
                    aimCenter = landing
                }
                aimPosition = landing
            }
            // 停手超过阈值再动：真人这时通常是抬手换个位置，而不是一直按着同一根
            // 手指滑。只在第一次移动前重锚一次，产生断点；正在补溢出时不打断。
            if (aimIdleReanchorMs > 0L && lastAimMoveTime > 0L &&
                now - lastAimMoveTime >= aimIdleReanchorMs &&
                pendingAimOverflow == Offset.Zero && overflowDrainJob?.isActive != true
            ) {
                reanchorAimAfterIdle(pointerId)
            }
            lastAimMoveTime = now
            val previous = aimPosition
            val requested = previous + position
            val clamped = clampAimToBounds(requested)
            aimPosition = clamped
            val applied = clamped - previous
            if (applied != Offset.Zero) {
                eventInjector.updatePointerPosition(pointerId, applied)
            }
            val overflow = requested - clamped
            if (overflow != Offset.Zero) {
                if (aimRecenterMode == AimRecenterMode.CLASSIC) {
                    // 经典：顶边立刻在当前回调里同步回中，溢出直接丢弃，
                    // 不缓存、不补跳、不走协程——最接近早期版本的手感。
                    pendingAimOverflow = Offset.Zero
                    val interval = effectiveRecenterIntervalMs()
                    if (now - lastRecenterTime >= interval) {
                        val landing = clampAimToBounds(aimCenter)
                        eventInjector.releasePointer(pointerId)
                        eventInjector.injectPointer(pointerId, landing)
                        aimPosition = landing
                        InputStats.onRecenter(if (lastRecenterTime == 0L) 0L else now - lastRecenterTime)
                        lastRecenterTime = now
                    }
                } else {
                    // 反向移动时清掉上一方向的待补溢出，避免鼠标已经往回走、
                    // 视角还在补之前那一下。
                    if (pendingAimOverflow != Offset.Zero &&
                        position.x * pendingAimOverflow.x + position.y * pendingAimOverflow.y < 0f
                    ) {
                        pendingAimOverflow = Offset.Zero
                    }
                    // 超出边界的部分不丢：累计到当前预设的阈值后再回中补发。
                    pendingAimOverflow = capAimOverflow(pendingAimOverflow + overflow)
                    scheduleAimOverflowDrain()
                }
            }
            return true
        }
        pendingAimOverflow = Offset.Zero

        // 非射击模式：鼠标移动只是移动光标。若左/右键正按住不放，
        // 就把按住的触点跟着光标一起拖动——按住上下滑动、拖拽列表都依赖这个。
        if (cursorDownAt.isNotEmpty()) {
            cursorDownAt.keys.toList().forEach { id ->
                eventInjector.transFormGesture(id, mousePointerPosition)
            }
        }
        return true
    }

    /**
     * 开火自由视角：整块屏幕都是行程，只有顶到屏幕边缘才回中一次。
     *
     * 与普通瞄准完全解耦——不套用鼠标活动范围，也不走小方框落点，
     * 所以按住开火时可以一直朝一个方向转（360°），不会在小范围边界上反复停。
     */
    private fun handleFireFreeAimMove(pointerId: Int, delta: Offset) {
        val previous = aimPosition
        val requested = previous + delta
        val clamped = clampFreeAim(requested)
        aimPosition = clamped
        val applied = clamped - previous
        if (applied != Offset.Zero) {
            eventInjector.updatePointerPosition(pointerId, applied)
        }
        val overflow = requested - clamped
        if (overflow == Offset.Zero) return
        // 顶到屏幕边缘：抬指落到对侧，立刻把剩余位移补出去，视角不停。
        val landing = freeAimLanding(overflow)
        val target = clampFreeAim(landing + overflow)
        val replay = target - landing
        eventInjector.releasePointer(pointerId)
        eventInjector.injectPointer(pointerId, landing)
        aimCenter = landing
        aimPosition = target
        if (replay.getDistance() > 0.5f) {
            eventInjector.updatePointerPosition(pointerId, replay)
        }
        lastRecenterTime = SystemClock.uptimeMillis()
        InputStats.onRecenter(0L)
    }

    private fun clampFreeAim(p: Offset): Offset {
        val size = screenSize
        if (size.x <= 1f || size.y <= 1f) return p
        val maxX = (size.x - FREE_AIM_EDGE_MARGIN).coerceAtLeast(FREE_AIM_EDGE_MARGIN)
        val maxY = (size.y - FREE_AIM_EDGE_MARGIN).coerceAtLeast(FREE_AIM_EDGE_MARGIN)
        return Offset(
            p.x.coerceIn(FREE_AIM_EDGE_MARGIN, maxX),
            p.y.coerceIn(FREE_AIM_EDGE_MARGIN, maxY),
        )
    }

    /** 开火回中落点：屏幕中心沿溢出反方向偏到接近对侧边缘。 */
    private fun freeAimLanding(direction: Offset): Offset {
        val size = screenSize
        if (size.x <= 1f || size.y <= 1f) return aimCenter
        val length = direction.getDistance()
        val unit = if (length > 1f) direction / length else Offset.Zero
        val center = Offset(size.x / 2f, size.y / 2f)
        val bias = Offset(
            unit.x * size.x * FREE_AIM_LANDING_BIAS,
            unit.y * size.y * FREE_AIM_LANDING_BIAS,
        )
        val jitter = Offset(
            (Random.nextFloat() * 2f - 1f) * FREE_AIM_LANDING_JITTER_PX,
            (Random.nextFloat() * 2f - 1f) * FREE_AIM_LANDING_JITTER_PX,
        )
        return clampFreeAim(center - bias + jitter)
    }

    /**
     * 限制缓存溢出的总量，避免一次极端甩动让视角在鼠标停下后还转很久。
     * 上限是 4 个活动范围半宽（约两倍直径）。
     */
    private fun capAimOverflow(overflow: Offset): Offset {
        val length = overflow.getDistance()
        if (length <= 0.5f) return Offset.Zero
        val half = mouseAreaHalfSize
        val max = if (half > 0f) half * MAX_AIM_OVERFLOW_FACTOR else maxOf(screenSize.x, screenSize.y)
        if (max <= 1f) return Offset.Zero
        return if (length > max) overflow * (max / length) else overflow
    }

    /**
     * 溢出量补发（INSTANT / BUFFERED 预设共用）。
     *
     * 达到当前预设的阈值就回中补发：INSTANT 约 2px，顶边立刻回中；
     * BUFFERED 约 30% 半宽，抬指次数少但顶边时会短暂停一下。
     * CLASSIC 不走这里，在移动回调里同步回中并丢弃溢出。
     */
    private fun scheduleAimOverflowDrain() {
        if (overflowDrainJob?.isActive == true) return
        if (!shouldRecenterForOverflow()) return
        overflowDrainJob = humanizeScope.launch {
            var segments = 0
            while (isActive && shouldRecenterForOverflow() && segments < MAX_OVERFLOW_SEGMENTS) {
                val wait = (effectiveRecenterIntervalMs() -
                    (SystemClock.uptimeMillis() - lastRecenterTime)).coerceAtLeast(0L)
                if (wait > 0L) delay(wait)
                if (!shootingMode) {
                    pendingAimOverflow = Offset.Zero
                    break
                }
                // 射击键可能被重新映射，取当前触点 id。
                val id = pointerIds[shootingModeKeyCode] ?: -1
                if (id < 0) {
                    pendingAimOverflow = Offset.Zero
                    break
                }
                drainAimOverflowOnce(id)
                segments++
            }
            // 只留下不到 2px 的残差，直接丢掉，避免无意义地再抬一次指。
            if (!shouldRecenterForOverflow()) pendingAimOverflow = Offset.Zero
        }
    }

    /** 溢出是否已达到当前预设的回中阈值（具体数值见 [AimRecenterMode]）。 */
    private fun shouldRecenterForOverflow(): Boolean =
        pendingAimOverflow.getDistance() >= aimRecenterMode.overflowThresholdPx(mouseAreaHalfSize)

    /**
     * 空闲后重新落指：抬指 → 在小方框内随机重按。
     *
     * 只发 DOWN 不发 MOVE，所以视角不会反甩；随后这次位移从新落点开始计算，
     * 轨迹上会出现一段自然的断点，而不是一根不停的长线。
     */
    private fun reanchorAimAfterIdle(pointerId: Int) {
        val landing = randomLandingPoint()
        eventInjector.releasePointer(pointerId)
        eventInjector.injectPointer(pointerId, landing)
        aimCenter = landing
        aimPosition = landing
    }

    /**
     * 补发一段溢出：抬指 → 在小方框内随机重按 → 从新落点继续把能走的位移发出去。
     * 视角不会因为「瞬移回中」而反甩，因为回中本身只发 DOWN，不发 MOVE。
     */
    private fun drainAimOverflowOnce(pointerId: Int) {
        val overflow = pendingAimOverflow
        if (overflow == Offset.Zero) return
        val landing = randomLandingPoint(direction = overflow)
        val target = clampAimToBounds(landing + overflow)
        val applied = target - landing
        eventInjector.releasePointer(pointerId)
        eventInjector.injectPointer(pointerId, landing)
        aimCenter = landing
        aimPosition = target
        if (applied.getDistance() > 0.5f) {
            // 一段可能跨越大半个活动范围，拆成几次 MOVE，游戏看到的是一段快速拖动，
            // 而不是一次瞬移。每步长度与步数都随距离与随机采样变化，避免每次回中
            // 都吐出数量相同、间距相同的事件簇。
            val stepLength = AIM_DRAIN_STEP_PX_MIN +
                Random.nextFloat() * (AIM_DRAIN_STEP_PX_MAX - AIM_DRAIN_STEP_PX_MIN)
            val steps = kotlin.math.ceil(applied.getDistance() / stepLength).toInt().coerceIn(1, 8)
            val step = applied * (1f / steps)
            repeat(steps) { eventInjector.updatePointerPosition(pointerId, step) }
            pendingAimOverflow -= applied
        } else {
            // 落点已贴着该方向的边界，无法再走；清掉避免死循环。
            pendingAimOverflow = Offset.Zero
        }
        val now = SystemClock.uptimeMillis()
        InputStats.onRecenter(if (lastRecenterTime == 0L) 0L else now - lastRecenterTime)
        lastRecenterTime = now
    }

    /**
     * 把瞄准逻辑坐标钳制在鼠标活动范围内。
     *
     * 大范围是一条手绘的不规则闭合轮廓（不是方框）：点在轮廓内保持不变，
     * 越界时投影到最近的轮廓边上。这样鼠标再甩也不会跑到屏幕另一侧，
     * 同时路径边界像真人手部扫过的范围。
     */
    private fun clampAimToBounds(p: Offset): Offset {
        val polygon = mouseAreaPolygon
        if (polygon.size >= 3) {
            return clampToScreen(AreaMath.clampTo(polygon, p))
        }
        val areaHalf = mouseAreaHalfSize
        if (areaHalf > 0f) {
            return clampToMouseShape(p, mouseAreaCenter, areaHalf)
        }
        return clampToScreen(p)
    }

    /** 只按屏幕边缘（含留白）兜底，用于轮盘、光标等与射击活动范围无关的触点。 */
    private fun clampToScreen(p: Offset): Offset {
        val w = screenSize.x
        val h = screenSize.y
        if (w <= 0f || h <= 0f) return p
        val margin = minOf(aimEdgeMargin, w / 2f, h / 2f)
        return Offset(
            p.x.coerceIn(margin, w - margin),
            p.y.coerceIn(margin, h - margin)
        )
    }

    /** 把点限制在手绘轮廓内：内部原样返回，外部投影到最近边。 */
    private fun clampToMouseShape(p: Offset, center: Offset, half: Float): Offset {
        val nx = (p.x - center.x) / half
        val ny = (p.y - center.y) / half
        if (isInsideMouseShape(nx, ny)) return p
        val shape = MOUSE_AREA_SHAPE
        val count = shape.size / 2
        var bestX = nx
        var bestY = ny
        var bestDist = Float.MAX_VALUE
        var j = count - 1
        for (i in 0 until count) {
            val ax = shape[i * 2]
            val ay = shape[i * 2 + 1]
            val bx = shape[j * 2]
            val by = shape[j * 2 + 1]
            val abx = bx - ax
            val aby = by - ay
            val lenSq = abx * abx + aby * aby
            val t = if (lenSq < 0.000001f) 0f else {
                (((nx - ax) * abx + (ny - ay) * aby) / lenSq).coerceIn(0f, 1f)
            }
            val px = ax + abx * t
            val py = ay + aby * t
            val dx = nx - px
            val dy = ny - py
            val dist = dx * dx + dy * dy
            if (dist < bestDist) {
                bestDist = dist
                bestX = px
                bestY = py
            }
            j = i
        }
        return center + Offset(bestX * half, bestY * half)
    }

    /** 射线法判断归一化坐标是否在手绘轮廓内。 */
    private fun isInsideMouseShape(x: Float, y: Float): Boolean {
        val shape = MOUSE_AREA_SHAPE
        val count = shape.size / 2
        var inside = false
        var j = count - 1
        for (i in 0 until count) {
            val xi = shape[i * 2]
            val yi = shape[i * 2 + 1]
            val xj = shape[j * 2]
            val yj = shape[j * 2 + 1]
            if ((yi > y) != (yj > y) &&
                x < (xj - xi) * (y - yi) / (yj - yi) + xi
            ) {
                inside = !inside
            }
            j = i
        }
        return inside
    }

    /**
     * 本次按下/回中使用的落点。
     *
     * 设置了「小方形」时在范围内均匀随机取点（更接近真人每次落指的位置差异），
     * 否则用 [fallback]；结果仍受大方形活动范围约束。
     */
    private fun randomLandingPoint(
        fallback: Offset = aimCenter,
        @Suppress("UNUSED_PARAMETER") direction: Offset = Offset.Zero,
    ): Offset {
        val polygon = landingAreaPolygon
        val half = landingAreaHalfSize
        val point = if (polygon.size >= 3) {
            // 用户手绘的回中范围：在多边形内均匀取点。
            AreaMath.randomPoint(polygon)
        } else if (half > 0.5f) {
            val c = landingAreaCenter
            Offset(
                c.x + (Random.nextFloat() * 2f - 1f) * half,
                c.y + (Random.nextFloat() * 2f - 1f) * half
            )
        } else fallback
        // 旧实现会朝「溢出方向的反方向」偏置 78%–90% 半宽，好处是单次回中能换来
        // 最长的连续行程（回中次数减半），代价是落点全挤在回中区域的一侧——
        // 回放时能明显看出来只是回中区域里的一个子区域，而且形态不均匀。
        // 现在改为**在整个回中区域内均匀落点**：既符合「手指随手一放」的真实形态，
        // 回放里也是一个铺满的、密度均匀的圆/方区域。
        return clampAimToBounds(point)
    }

    /**
     * 滚轮滚动。仅当轮盘模式激活（某键配置为 WHEEL 且正被按住）时生效：
     * 让轮盘触点绕中心旋转，滚轮每格转动 [wheelStepDeg] 度。
     *
     * @param delta 滚轮增量（ACTION_SCROLL 的 AXIS_VSCROLL），正负表示方向。
     */
    fun handleScroll(delta: Float): Boolean {
        if (!wheelActive) return false
        wheelAngleDeg += delta * wheelStepDeg
        val rad = Math.toRadians(wheelAngleDeg.toDouble()).toFloat()
        // 角度精确（它决定选中的扇区），半径交给 WheelOrbit：外圈是一条每次按下都
        // 重新采样、并缓慢呼吸的不规则闭合曲线。旧实现是 R·(cosθ, sinθ) —— 正圆。
        val target = clampToScreen(wheelOrbit.placeAtAngle(rad))
        // 轮盘触点要绕中心旋转到「绝对位置」，必须用 transFormGesture（内部
        // updatePointer 绝对定位）。不能用 updatePointerPosition——那是 offsetPointer
        // 累加偏移，会把绝对坐标当成增量无限漂移，转几下触点就飞出屏幕。
        wheelOffset = target - wheelCenter
        // 同上：轮盘只按屏幕边缘兜底，不进入射击模式的鼠标活动范围。
        eventInjector.transFormGesture(wheelControlPointerId, target)
        _wheelCursor.value = target
        return true
    }

    /* ---------- shooting mode ---------- */

    /** 释放所有仍按住的鼠标键对应的触点（切出射击模式时调用）。 */
    private fun releaseHeldMouseMappings() {
        heldMouseButtons.toList().forEach { button ->
            heldMouseButtons.remove(button)
            val key = mouseButtonKeyCode(button) ?: return@forEach
            val pointerId = pointerIds[key] ?: return@forEach
            handleKeyUp(key, pointerId)
        }
    }

    /** 外部（M 键开关地图）设置射击模式：true = 瞄准/光标收回，false = 光标模式。 */
    fun setShootingModeEnabled(enabled: Boolean) {
        if (shootingMode != enabled) toggleShootingMode()
    }

    /**
     * 幂等重建瞄准触点：仅在射击模式下生效。
     *
     * 游戏切换界面时可能把注入的触点丢掉，而 App 仍认为还在瞄准。这里先抬起再按下，
     * 保证游戏侧一定能收到一次新的 DOWN；摄像头方向不会跳，因为触点位置没变。
     */
    fun ensureAimContact() {
        if (!shootingMode) return
        val key = shootingModeKeyCode
        val pointerId = pointerIds[key] ?: return
        val center = randomLandingPoint(keyMap[key]?.position ?: aimCenter)
        aimCenter = center
        aimPosition = center
        lastAimMoveTime = 0L
        eventInjector.releasePointer(pointerId)
        eventInjector.injectPointer(pointerId, center)
    }

    /** ` 键的注入基准点：画了自定义区域就取多边形质心，否则用按钮左上角。 */
    private fun shootingBasePoint(fallback: Offset): Offset {
        val offsets = shootingAreaOffsets
        if (offsets.size < 3) return fallback
        return fallback + AreaMath.centroid(offsets)
    }

    private fun toggleShootingMode() {
        stopWheel()
        val newState = !shootingMode
        pendingAimOverflow = Offset.Zero
        lastAimMoveTime = 0L
        if (!newState) {
            // 退出射击模式时释放所有鼠标键对应的触点。否则「按住左键时切出鼠标」
            // 会让开火触点一直保持按下，表现为切出后仍在持续开火。
            releaseHeldMouseMappings()
            // 切到光标模式时把摇杆一起放开：光标本来是用来点界面的，
            // 摇杆继续推着会让角色一直走。
            if (blockWasdInCursorMode) {
                wasdMask = 0
                wasdDirectionOrder.clear()
                pointerIds[KEYCODE_WASD]?.let { wasdPointer ->
                    stopWasdJitter()
                    stopWasdTransition()
                    joystickMotion.update(wasdPointer, 0, Offset.Zero, Offset.Zero)
                }
            }
            // 光标落点由状态管理器同步（缺省为屏幕中心）；这里保留准心兜底以防未初始化。
            val spawn = cursorSpawnPosition ?: keyMap[shootingModeKeyCode]?.position ?: aimCenter
            // 光标是独立功能，只做屏幕兜底，不能被鼠标活动范围拉走。
            val center = clampToScreen(spawn)
            mousePointerPosition = center
            onCursorRecenter?.invoke(center)
        }
        setShootingMode(newState)

        val key = shootingModeKeyCode
        val pointerId = pointerIds[key]

        if (pointerId != null) {
            if (newState) {
                keyMap[key]?.let {
                    // 进入射击模式：默认从 SHOOTING_MODE 按钮位置（可拖动准心）出发；
                    // 配置了回中范围时在小方形内随机落点，更接近真人按下的位置差异。
                    val center = randomLandingPoint(shootingBasePoint(it.position))
                    lastRecenterTime = 0L
                    lastAimMoveTime = 0L
                    aimCenter = center
                    aimPosition = center
                    eventInjector.injectPointer(pointerId, center)
                }
            } else {
                eventInjector.releasePointer(pointerId)
            }
        }
    }


    private val cursorDownAt = mutableMapOf<Int, Long>()
    private val cursorGeneration = mutableMapOf<Int, Int>()

    /** 光标模式下的原生点击：在光标处按下，松开后至少保持 60ms 再抬起。 */
    private fun simulateNativeClick(
        pointerId: Int,
        position: Offset = mousePointerPosition,
        pressed: Boolean
    ) {
        if (pressed) {
            cursorGeneration[pointerId] = (cursorGeneration[pointerId] ?: 0) + 1
            cursorDownAt[pointerId] = SystemClock.uptimeMillis()
            eventInjector.injectPointer(pointerId, position)
        } else {
            val start = cursorDownAt.remove(pointerId) ?: return
            val token = cursorGeneration[pointerId]
            val delay = (60L - (SystemClock.uptimeMillis() - start)).coerceAtLeast(0)
            mainHandler.postDelayed({
                if (cursorGeneration[pointerId] == token) eventInjector.releasePointer(pointerId)
            }, delay)
        }
    }

    /* ---------- mapping ---------- */

    /** Refresh measured coordinates without cancelling active WASD/aim contacts. */
    fun updateMeasuredPosition(item: DraggableItem) {
        if (item is DraggableItem.WASDGroup) {
            refreshWasdGeometry(item)
            return
        }
        val key = when (item) {
            is DraggableItem.FixedKey -> item.keyCode
            is DraggableItem.VariableKey -> item.keyCode
            is DraggableItem.CancelableKey -> item.keyCode
            is DraggableItem.WASDGroup -> null
        } ?: return
        item.touchCenter?.let { center ->
            keyMap[key]?.let { keyMap[key] = it.copy(position = center, end = center) }
        }
        item.cancelTouchCenter?.let { center ->
            cancelKeyMap[key]?.let { cancelKeyMap[key] = it.copy(position = center, end = center) }
        }
    }

    /**
     * Rebuild the joystick entries for [item] once Compose has measured it.
     *
     * [updateKeyMapping] runs before the first layout pass of a new layout, so
     * the coordinates it reads are the ones the group reported for the previous
     * layout. After a rotation or a viewport change those are stale, and the
     * joystick origin and deflection no longer match the group on screen.
     * Walking survives a stale origin; sprint does not, because the sprint entry
     * has to sit well outside the centre to cross the game's sprint threshold.
     *
     * Only the WASD entries are rewritten, so live key contacts and the aim
     * contact are left alone.
     */
    fun refreshWasdGeometry(item: DraggableItem) {
        val group = item as? DraggableItem.WASDGroup ?: return
        if (!pointerIds.containsKey(KEYCODE_WASD)) return
        putWasdEntries(group)
    }

    /** Publish the joystick entries for [item] into [wasdMap]. */
    /** 发布 [item] 的摇杆数据到 [wasdMap]。 */
    private fun putWasdEntries(item: DraggableItem.WASDGroup) {
        // 摇杆半径 = W（正上）到中心的距离。回中/出发圆按它的百分比换算成像素，
        // 这样不同设备、不同缩放下的观感一致（100% 就正好等于摇杆半径）。
        val joystickRadius = (item.w - item.center).getDistance()
            .takeIf { it > 1f }
            ?: (item.d - item.center).getDistance()
        val percent = item.centerJitterPercent.coerceIn(0, 150)
        // 布局还没测量时（半径取不到）保持上一次的值，不要把半径压成 0——
        // 那会让起按点又变回「摇杆正中心一个像素」。
        if (joystickRadius > 1f) wasdCenterJitterPx = joystickRadius * (percent / 100f)
        wasdRangeScale = item.rangeScale.coerceIn(0.3f, 2f)
        wasdAngleJitterDeg = item.angleJitterDeg.coerceIn(0f, 20f)
        wasdReleaseSTap = item.releaseTap
        if (joystickRadius > 1f) {
            wasdStartBiasPx = joystickRadius * (item.startBiasPercent.coerceIn(0, 120) / 100f)
        }
        wasdMap[MASK_W] = KeyMap(position = item.w, center = item.center)
        wasdMap[MASK_A] = KeyMap(position = item.a, center = item.center)
        wasdMap[MASK_S] = KeyMap(position = item.s, center = item.center)
        wasdMap[MASK_D] = KeyMap(position = item.d, center = item.center)
        val wa = Offset(
            x = item.w.x - ((item.w.x - item.a.x) / 2),
            y = item.w.y + ((item.a.y - item.w.y) / 2)
        )
        val wd = Offset(
            x = item.w.x + ((item.d.x - item.w.x) / 2),
            y = item.w.y + ((item.d.y - item.w.y) / 2)
        )
        val sa = Offset(
            x = item.a.x + ((item.s.x - item.a.x) / 2),
            y = item.a.y + ((item.s.y - item.a.y) / 2)
        )
        val sd = Offset(
            x = item.s.x + ((item.d.x - item.s.x) / 2),
            y = item.s.y + ((item.d.y - item.s.y) / 2)
        )
        wasdMap[MASK_W or MASK_A] = KeyMap(position = wa, center = item.center)
        wasdMap[MASK_W or MASK_D] = KeyMap(position = wd, center = item.center)
        wasdMap[MASK_S or MASK_A] = KeyMap(position = sa, center = item.center)
        wasdMap[MASK_S or MASK_D] = KeyMap(position = sd, center = item.center)

        val forwardDistance = item.sprintForwardDistance
            ?: ((item.w - item.center).getDistance() * item.sprintScale)
        val sideDistance = item.sprintSideDistance
            ?: ((item.d - item.center).getDistance() * item.sprintScale)
        // 疾跑档：除「纯后退 S」以外，每个方向都要有对应条目（S 会被 SprintGate 拦掉）。
        // 旧实现漏了 S+A / S+D，斜向后退 + Shift 时会静默回落到普通档——
        // 表现为「按 A+W 再按 Shift 有时不触发拉长」。
        listOf(
            MASK_W,
            MASK_A,
            MASK_D,
            MASK_W or MASK_A,
            MASK_W or MASK_D,
            MASK_S or MASK_A,
            MASK_S or MASK_D,
        ).forEach { mask ->
            val forward = if (mask and MASK_W != 0) 1 else 0
            val side = if (mask and MASK_A != 0) -1 else if (mask and MASK_D != 0) 1 else 0
            val target = item.center + sprintOffset(forward, side,
                forwardDistance.coerceIn(10f, 1000f), sideDistance.coerceIn(10f, 1000f))
            wasdMap[mask or MASK_SPRINT] = KeyMap(position = target, center = item.center)
        }
    }

    fun updateKeyMapping(items: List<DraggableItem>) {
        macroRunner.cancel()
        scrollPulse.reset()
        releaseSwitch.reset()
        cursorDownAt.clear()
        cursorGeneration.keys.toList().forEach { cursorGeneration[it] = cursorGeneration.getValue(it) + 1 }
        MappingConflictDetector.detect(items).forEach {
            Log.w("EventHandler", "Mapping conflict: ${it.message}")
        }
        // Pointer ids are re-allocated below, so any contact still reported as
        // down would become an orphan: the manager would keep counting it and
        // the next finger would be announced with ACTION_POINTER_DOWN instead of
        // ACTION_DOWN, which invalidates the gesture. Lift everything first.
        eventInjector.clear()
        // A tap may have a delayed release queued on the main thread.
        // Invalidate it before pointer ids are re-used by this mapping.
        normalHandlers.values.filterIsInstance<TapModeTouchHandler>()
            .forEach { it.resetPendingActions() }
        wasdMap.clear()
        keyMap.clear()
        cancelKeyMap.clear()
        pointerIds.clear()
        keyIdMap.clear()
        mappingPressed.clear()
        cancelToggle.clear()
        keyTouchMode.clear()
        wheelRadii.clear()
        wheelCenterOffsets.clear()
        nextKeyId = 0
        // eventInjector.clear() above lifted the joystick contact, so the
        // Reset the joystick transition tracker after cancelling its contact.
        wasdMask = 0
        wasdDirectionOrder.clear()
        wasdReturnJob?.cancel()
        wasdReturnJob = null
        joystickMotion.reset()
        activeFireKeys.clear()
        fireFreeAimActive = false
        lastWasdCenter = Offset.Zero
        stopWasdJitter()
        stopWasdTransition()
        stopAllKeyJitter()
        cancelExtraTapSequence()
        wheelActive = false
        wheelOrbit.end()
        _wheelCursor.value = null
        wheelPointerId = -1
        mouseHoldKeys = items.filterIsInstance<DraggableItem.FixedKey>()
            .filter { it.type == DraggableItemType.FIRE || it.type == DraggableItemType.SCOPE }
            .map { it.keyCode }.toSet()
        var nextPointer = 0

        // Resolve the current shooting-mode toggle key from the items. If no
        // SHOOTING_MODE FixedKey is on the layout, fall back to the grave key
        // (the new default; can be switched to middle-mouse from the overlay).
        shootingModeKeyCode = items.filterIsInstance<DraggableItem.FixedKey>()
            .firstOrNull { it.type == DraggableItemType.SHOOTING_MODE }
            ?.keyCode
            ?: KeyEvent.KEYCODE_GRAVE

        fun alloc(key: Int) {
            if (!pointerIds.containsKey(key)) {
                pointerIds[key] = nextPointer++
            }
        }

        items.forEach { item ->
            when (item) {
                is DraggableItem.WASDGroup -> {
                    putWasdEntries(item)
                    alloc(KEYCODE_WASD)
                }

                is DraggableItem.VariableKey -> {
                    val k = item.keyCode ?: return@forEach
                    val center = item.touchCenter ?: item.position + Offset(item.size / 2f, item.size / 2f)
                    keyMap[k] = KeyMap(position = center, end = center, hitSizePx = item.size.toFloat())
                    item.touchMode?.let { keyTouchMode[k] = it }
                    wheelRadii[k] = item.wheelRadius
                    wheelCenterOffsets[k] = item.wheelCenterOffset
                    alloc(k)
                }

                is DraggableItem.FixedKey -> {
                    val k = item.keyCode
                    val center = item.touchCenter ?: item.position + Offset(item.size / 2f, item.size / 2f)
                    keyMap[k] = KeyMap(position = center, end = center, hitSizePx = item.size.toFloat())
                    item.touchMode?.let { keyTouchMode[k] = it }
                    wheelRadii[k] = item.wheelRadius
                    wheelCenterOffsets[k] = item.wheelCenterOffset
                    alloc(k)
                }

                is DraggableItem.CancelableKey -> {
                    val k = item.keyCode ?: return@forEach
                    val center = item.touchCenter ?: item.position + Offset(item.size / 2f, item.size / 2f)
                    val cancel = item.cancelTouchCenter ?: item.cancelPosition + Offset(item.size / 2f, item.size / 2f)
                    keyMap[k] = KeyMap(type = KeymapType.CANCELABLE, position = center, end = center, hitSizePx = item.size.toFloat())
                    cancelKeyMap[k] = KeyMap(type = KeymapType.CANCELABLE, position = cancel, end = cancel, hitSizePx = item.size.toFloat())
                    item.touchMode?.let { keyTouchMode[k] = it }
                    wheelRadii[k] = item.wheelRadius
                    wheelCenterOffsets[k] = item.wheelCenterOffset
                    alloc(k)
                }
            }
        }

        alloc(KEYCODE_LMC)
    }

    /**
     * 只刷新按键的注入坐标，不重建映射。
     *
     * 交换对只改变按钮的屏幕位置。若这里调用 [updateKeyMapping]，它会
     * `eventInjector.clear()` 释放所有触点并重新分配 pointer id —— 按一次
     * 换位键就会把正在按着的 W / 开火强制松开。此方法只覆盖坐标，pointer id、
     * 手势状态与触点全部保持不变，因此反复按换位 / 还原键是幂等的。
     */
    fun repositionItems(items: List<DraggableItem>) {
        items.forEach { item ->
            when (item) {
                is DraggableItem.VariableKey -> {
                    val k = item.keyCode ?: return@forEach
                    val center = item.touchCenter ?: item.position + Offset(item.size / 2f, item.size / 2f)
                    keyMap[k]?.let { keyMap[k] = it.copy(position = center, end = center) }
                }

                is DraggableItem.FixedKey -> {
                    val k = item.keyCode
                    val center = item.touchCenter ?: item.position + Offset(item.size / 2f, item.size / 2f)
                    keyMap[k]?.let { keyMap[k] = it.copy(position = center, end = center) }
                }

                is DraggableItem.CancelableKey -> {
                    val k = item.keyCode ?: return@forEach
                    val center = item.touchCenter ?: item.position + Offset(item.size / 2f, item.size / 2f)
                    val cancel = item.cancelTouchCenter ?: item.cancelPosition + Offset(item.size / 2f, item.size / 2f)
                    keyMap[k]?.let { keyMap[k] = it.copy(position = center, end = center) }
                    cancelKeyMap[k]?.let { cancelKeyMap[k] = it.copy(position = cancel, end = cancel) }
                }

                is DraggableItem.WASDGroup -> Unit
            }
        }
    }

    fun clear() {
        macroRunner.cancel()
        scrollPulse.reset()
        releaseSwitch.reset()
        cursorDownAt.clear()
        cursorGeneration.keys.toList().forEach { cursorGeneration[it] = cursorGeneration.getValue(it) + 1 }
        heldMouseButtons.clear()
        normalHandlers.values.filterIsInstance<TapModeTouchHandler>()
            .forEach { it.resetPendingActions() }
        eventInjector.clear()
        pressedKeyCodes.clear()
        shootingPress.reset()
        mappingPressed.clear()
        cancelToggle.clear()
        wasdMask = 0
        wasdDirectionOrder.clear()
        wasdReturnJob?.cancel()
        wasdReturnJob = null
        joystickMotion.reset()
        activeFireKeys.clear()
        fireFreeAimActive = false
        lastWasdCenter = Offset.Zero
        stopWasdJitter()
        stopWasdTransition()
        stopAllKeyJitter()
        cancelExtraTapSequence()
        wheelActive = false
        wheelOrbit.end()
        _wheelCursor.value = null
        wheelPointerId = -1
        shootingMode = false
        _shootingModeFlow.value = false
        aimPosition = Offset.Zero
        aimCenter = Offset.Zero
        lastAimMoveTime = 0L
        pendingAimOverflow = Offset.Zero
        fireFreeAimActive = false
        activeFireKeys.clear()
    }

    companion object {
        /** 随机偏移间隔：默认 1000ms（约每秒一次），可调范围 200–3000ms。 */
        const val DEFAULT_HUMANIZATION_INTERVAL_MS = 1000L
        const val MIN_HUMANIZATION_INTERVAL_MS = 200L
        const val MAX_HUMANIZATION_INTERVAL_MS = 3000L

        /** WASD 换向过渡：默认 60ms，可调 40–200ms。 */
        const val DEFAULT_WASD_TRANSITION_MS = 60
        const val MIN_WASD_TRANSITION_MS = 40
        const val MAX_WASD_TRANSITION_MS = 200

        /** 转角超过该值（约 34°）且两端都在摇杆半径上时，换向贴外圈画圆弧。 */
        const val SMALL_TURN_RAD = 0.6f
        /** 接近反向（A↔D、W↔S）：不能贴外圈扫半圆，否则会先朝垂直方向甩出去。 */
        const val OPPOSITE_TURN_RAD = 2.09f
        /** 过渡采样目标：每段弧长不超过约 34px，避免回放被拉成折线。 */
        const val TRANSITION_SEGMENT_PX = 34f
        /** 过渡段叠加的极小毛刺（px）：保留人手锯齿感，但不影响时长与落点。 */
        const val DEFAULT_WASD_TRANSIT_TREMOR_PX = 0.4f
        /** 到位驻留后的抖动幅度（px）。 */
        const val DEFAULT_WASD_HOLD_TREMOR_PX = 0.8f
        /** 到位后先静默多久再开始驻留抖动（ms）。 */
        const val DEFAULT_WASD_HOLD_SETTLE_MS = 150
        /** 回中落点的随机圆半径（px）：真人不会每次都收回同一个像素。 */
        const val DEFAULT_WASD_CENTER_JITTER_PX = 8f

        /** 开火自由视角：离屏幕边缘的留白（px）。 */
        const val FREE_AIM_EDGE_MARGIN = 12f
        /** 回中落点向对侧偏置的比例（相对屏幕尺寸）。 */
        const val FREE_AIM_LANDING_BIAS = 0.42f
        /** 回中落点随机抖动（px），避免每次都落在同一点。 */
        const val FREE_AIM_LANDING_JITTER_PX = 16f
        /** 越界溢出的最大缓存倍数（相对活动范围半宽）。 */
        const val MAX_AIM_OVERFLOW_FACTOR = 4f
        /** 一次甩动最多补发多少段，防止异常残差导致无限抬按。 */
        const val MAX_OVERFLOW_SEGMENTS = 12
        /** 射击模式空闲多久后，下次移动前重新落指（模拟真人抬手换位置）。 */
        const val AIM_IDLE_REANCHOR_MS = 1000L

        /**
         * 回中补发时单个 MOVE 的位移长度区间（px）。
         *
         * 旧实现固定按 60px 一段切分，同一段位移每次都拆成相同条数、相同步长；
         * 真人快速拖动时每帧位移是变化的，因此改为区间采样。
         */
        const val AIM_DRAIN_STEP_PX_MIN = 42f
        const val AIM_DRAIN_STEP_PX_MAX = 78f

        /** 拟人化路径无可用数据时的空转间隔区间（ms），避免固定 200ms 的周期信号。 */
        const val IDLE_SPIN_MIN_MS = 180L
        const val IDLE_SPIN_MAX_MS = 260L

        /**
         * 鼠标活动范围的形状：按用户手绘的不规则闭合轮廓采样（归一化到 [-1, 1]），
         * 比正方形自然得多。x 向右、y 向下，与屏幕坐标一致。
         */
        val MOUSE_AREA_SHAPE = floatArrayOf(
            -0.9871f, -0.0640f, -0.9806f, -0.3468f, -0.9161f, -0.4747f,
            -0.7677f, -0.6229f, -0.6194f, -0.7441f, -0.4452f, -0.8114f,
            -0.2581f, -0.8114f, -0.0645f, -0.9394f, 0.0710f, -0.9259f,
            0.3161f, -0.9798f, 0.4839f, -0.9865f, 0.6516f, -0.8249f,
            0.6968f, -0.6364f, 0.8323f, -0.4411f, 0.8645f, -0.2929f,
            0.8968f, -0.0774f, 0.9226f, 0.1246f, 1.0000f, 0.3535f,
            0.9613f, 0.4949f, 0.7871f, 0.7172f, 0.6452f, 0.8721f,
            0.5226f, 0.9529f, 0.3226f, 1.0000f, 0.1097f, 1.0000f,
            -0.0645f, 0.9394f, -0.2065f, 0.7845f, -0.3161f, 0.6633f,
            -0.4516f, 0.5488f, -0.6323f, 0.5084f, -0.8581f, 0.4478f,
            -0.9355f, 0.2997f, -0.9677f, 0.0707f,
        )

        /**
         * 落点随机：半径只向外延伸，避免把推力压进游戏的慢走/死区。
         * 普通移动最多 +5%，疾跑最多 +3.5%（收到更小，避免轨迹冲出疾跑圈）；
         * 方向偏移不超过 2.5°。
         */
        const val WALK_LANDING_RADIUS_RANGE = 0.05f
        const val SPRINT_LANDING_RADIUS_RANGE = 0.035f
        const val WALK_LANDING_ANGLE_DEG = 1.8f
        const val SPRINT_LANDING_ANGLE_DEG = 2.5f

        /** 疾跑半径在 sprintScale 之上再随机上浮 0–12%，避免每次都是同一圈。 */
        const val SPRINT_VARIATION_RANGE = 0.12f

        /** 普通移动的推力在基准之上随机上浮 0–8%（再乘「WASD 晃动」系数）。 */
        const val WALK_VARIATION_RANGE = 0.08f

        /**
         * 落点安全系数：半径 = 按钮半边长 × 该系数。0.92 表示留 8% 内边距，
         * 落点铺满整个按钮遮罩而不会按到判定区外。
         */
        const val KEY_JITTER_SAFE_FRACTION = 0.92f
        /** 按钮尺寸未知时的兜底最大随机半径（px）。 */
        const val KEY_JITTER_FALLBACK_PX = 8f

        /**
         * 脚本触点（宏/连按/序列）的落点最大随机半径（px）。
         *
         * 这些落点没有按钮尺寸可参考，取一个保守常数：真人在同一目标像素上的散布
         * 标准差约 1–2px，锚点 + Rayleigh 抖动在这个半径上正好落在该量级，
         * 同时即便目标是很小的 UI 元素也不会点空。
         */
        const val SCRIPTED_LANDING_MAX_RADIUS_PX = 6f

        /** W 方向的默认偏移系数：同样强度下 W 的乱线幅度只有其他方向的 45%。 */
        const val DEFAULT_SWAY_SCALE_W = 0.45f

        /** 晃动衰减的时间常数（ms）：约 1.2 秒衰减到 37%，3 秒后基本不可见。 */
        const val SWAY_DECAY_TAU_MS = 1200f

        /** 超过这个时长直接视为静止，抖动循环转入低频空转。 */
        const val SWAY_DECAY_CUT_MS = 4200L

        /** 低于这个强度就不再推点：继续推只会把推动方向带偏。 */
        const val SWAY_DEAD_THRESHOLD = 0.004f

        /** 反向切换「抬指重按」的空档：18–40ms（真人抬指再按的最快节奏）。 */
        const val LIFT_GAP_MIN_MS = 18L
        const val LIFT_GAP_RANGE_MS = 22L

        /** 长期按住时的静止段：0.4–1.6s。 */
        const val THRUST_IDLE_MIN_MS = 400L
        const val THRUST_IDLE_MAX_MS = 1600L

        /**
         * 静止段的上报节奏与噪声。
         *
         * 真机面板 120Hz 持续上报，手指不动时坐标仍会在 ±0.4px 内抖动。
         * 完全不上报会让轨迹在「按住不动」的区间里留出空白。
         */
        const val IDLE_NOISE_STEP_MS = 8L
        const val IDLE_NOISE_PX = 0.4f

        /** 静止段之后单次推力调整的倍率范围（相对意图半径）。 */
        const val THRUST_MIN_SCALE = 0.95f
        const val THRUST_MAX_SCALE = 1.05f

        /** 一次微调动作：3–8 帧，每帧间隔 20–40ms。 */
        const val FINE_TUNE_MIN_FRAMES = 3
        const val FINE_TUNE_FRAME_RANGE = 5
        const val FINE_TUNE_MIN_GAP_MS = 20L
        const val FINE_TUNE_GAP_RANGE_MS = 20L

        /** 起按点反向偏置的方向扰动（±度）。 */
        const val START_BIAS_ANGLE_DEG = 25f

        /** bowRatio 低于它就算「近直线」，用端点圆化路径。 */
        const val NEAR_LINE_BOW_LIMIT = 0.09f

        /**
         * 持键微抖的漂移半径 = 基数 + 区间 × 强度。
         *
         * 含义是「按住时手指在这个半径内缓慢游走」，与按钮大小无关——
         * 落点的随机散布已经由按下那一次完成，按住期间不应该再在按钮里乱跳。
         */
        const val KEY_HOLD_DRIFT_BASE_PX = 1.5f
        const val KEY_HOLD_DRIFT_RANGE_PX = 2.5f

        /** 回中之后补点前的空档：60–140ms，读起来是一次独立触摸。 */
        const val RELEASE_TAP_DELAY_MIN_MS = 60L
        const val RELEASE_TAP_DELAY_RANGE_MS = 80L

        /** 补按 S 的按下→推出间隔：12–22ms，真人推杆不会瞬间到位。 */
        const val S_TAP_PUSH_MIN_MS = 12L
        const val S_TAP_PUSH_RANGE_MS = 10L

        /** 补按 S 推到落点后的停留：60–140ms，太短游戏读不到一段后退位移。 */
        const val S_TAP_HOLD_MIN_MS = 60L
        const val S_TAP_HOLD_RANGE_MS = 80L

        /** 补按 S 的方向抖动（±度）与距离比例（相对普通 S 半径）。 */
        const val S_TAP_ANGLE_DEG = 6f
        const val S_TAP_MIN_SCALE = 0.85f
        const val S_TAP_SCALE_RANGE = 0.17f

        /** Shift 已松开、方向键还按着时，「疾跑刚结束」这个记忆的有效期（ms）。 */
        const val SPRINT_RELEASE_MEMORY_MS = 1200L

        /** 回中动画的看门狗：超过这个时间还停在同一个 mask 上就强制抬指。 */
        const val WASD_RELEASE_WATCHDOG_MS = 800L
    }
}
