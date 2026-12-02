package com.devoid.keysync.domain.injection

import androidx.compose.ui.geometry.Offset
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * 注入事件的"物理真实感"模型。
 *
 * 反作弊能读到的字段有限：`getDeviceId()`、`getSource()`、`getEventTime()` 与
 * `SystemClock.uptimeMillis()` 的差、历史采样点数、`pressure/size/touchMajor`
 * 的分布。这些字段原本由触摸屏硬件和内核驱动填，注入代码自己填的时候如果全部
 * 取固定值，就成了一条又短又稳定的指纹。
 *
 * 这里把四个可填字段从"固定值"换成"采样自真实分布的随机过程"：
 *
 * - [TouchClock]：采集延迟（eventTime 落后于调用时刻的毫秒数）。
 * - [ContactDrift]：压力 / 接触面积 / 接触直径的按压内漂移。
 * - [LandingAnchor]：同一按键多次按压的落点——真人呈"稳定锚点 + 缓慢游走"，
 *   而不是每按一次就在按钮内重新均匀撒一次点。
 * - [IntervalSampler]：点击/宏间隔的对数正态采样。
 *
 * 全部为纯 Kotlin，随机源可注入，单元测试可以直接约束分布形状。
 */

/** 一条注入事件应当携带的时间戳。ACTION_DOWN 时两者相等。 */
data class TouchStamp(val downTimeMs: Long, val eventTimeMs: Long)

/**
 * 时间戳整形。
 *
 * 真实触摸事件从触控 IC 采样到 InputReader 上报、再投递到应用，链路很短。
 * 在 Redmi M098FE（`fts_ts`）上实测 174 条手指事件，`SystemClock.uptimeMillis() -
 * eventTime` 落在 **1–10ms，中位数 5–6ms**：
 *
 * ```
 * 1ms:12  2ms:25  3ms:11  4ms:5  5ms:44  6ms:68  7ms:2  8ms:1  9ms:4  10ms:2
 * ```
 *
 * 直接在注入瞬间打时间戳（延迟 0）是特征；但把人为延迟设得太大同样是特征——
 * 4.0 最初用中位数 13ms，加上投递开销后会到 15–18ms，比真实最大值还高。
 * 正确做法是只模拟"采样到上报"这一段（中位数 2ms、0–7ms），投递开销由系统自己加。
 *
 * 延迟在整段手势内做小幅随机游走（不是每个事件独立重采样），否则相邻事件的
 * eventTime 可能倒退，被输入系统或引擎判为非法序列。
 */
class TouchClock(
    private val random: Random = Random.Default,
    private val medianLatencyMs: Double = 1.0,
    private val sigma: Double = 0.55,
) {
    private var latencyMs: Double = medianLatencyMs
    private var gestureDownTime: Long = 0L
    private var lastEventTime: Long = 0L
    private var pendingDown: Boolean = false

    /** 一段手势开始：返回 ACTION_DOWN 应使用的时间戳。 */
    fun startGesture(nowMs: Long): Long {
        latencyMs = sampleLatency()
        gestureDownTime = (nowMs - latencyMs.toLong()).coerceAtLeast(0L)
        lastEventTime = gestureDownTime
        pendingDown = true
        return gestureDownTime
    }

    /**
     * 手势内后续事件的时间戳。downTime 固定为手势第一个事件的时间，eventTime
     * 按当前延迟反推，并保证严格递增、且不超过真实当前时刻。
     */
    fun stamp(nowMs: Long): TouchStamp {
        if (pendingDown) {
            pendingDown = false
            return TouchStamp(gestureDownTime, gestureDownTime)
        }
        latencyMs = (latencyMs + random.nextDouble(-0.35, 0.35)).coerceIn(0.0, 4.0)
        val candidate = nowMs - latencyMs.toLong()
        // 两条事件的时间戳至少要差 MIN_EVENT_GAP_MS。真实面板不可能在同一个毫秒
        // 内上报两次触摸；只在 lastEventTime + gap 尚未超过 nowMs 时生效，所以
        // 时间戳既不会倒退，也不会跑到未来。
        val lowerBound = minOf(lastEventTime + MIN_EVENT_GAP_MS, nowMs)
        val eventTime = candidate.coerceIn(lowerBound, nowMs)
        lastEventTime = maxOf(lastEventTime, eventTime)
        return TouchStamp(gestureDownTime, eventTime)
    }

    /** 手势结束（所有触点抬起）。 */
    fun endGesture() {
        pendingDown = false
        lastEventTime = 0L
    }

    /** 当前手势结束前的最后一个 eventTime；用于历史采样点的排序约束。 */
    fun lastEventTime(): Long = lastEventTime

    private fun sampleLatency(): Double {
        // Box–Muller 近似的对数正态：中位数 medianLatencyMs，右侧长尾。
        val g = exp(random.nextDouble(-2.6, 2.6) * sigma)
        return (medianLatencyMs * g).coerceIn(0.0, 4.0)
    }

    companion object {
        /** 相邻事件时间戳的最小差值，对应 250Hz 面板的上报周期。 */
        const val MIN_EVENT_GAP_MS = 4L
    }
}

/** 一次按压期间的触点几何参数。 */
data class ContactSample(
    val pressure: Float,
    val size: Float,
    val touchMajor: Float,
    val touchMinor: Float,
    val toolMajor: Float,
    val toolMinor: Float,
)

/**
 * 触点几何漂移。
 *
 * 真实触控面板的压力与接触面积不独立：压力越大，IC 报出的接触直径越大，
 * `size` 也随之抬升。按压期间这个值随手指微动持续变化。
 *
 * **但这只在面板真的上报这些轴时成立**。多数手机面板只发位置，不下发压力，
 * `touchMajor` 也常常整段手势一个值都没有；此时系统合成出来的压力恒为 1.0、
 * 尺寸恒为 0。往这类面板上注入随机漂移的几何值，等于在"全是常量"的字段里
 * 制造唯一会变的异常项。因此 [profile] 说了算：
 *
 * - 不报压力 → `pressure` 恒 1.0（与系统合成值一致）；
 * - 不报尺寸 → `size / touchMajor / touchMinor` 恒 0。
 */
class ContactDrift(
    private val random: Random = Random.Default,
    private val profile: TouchPanelProfile = TouchPanelProfile.MINIMAL,
) {

    private var pressure = 0.9f
    private var size = 0.95f
    private var touchMajor = 24f

    /** DOWN 时采样一次基线。 */
    fun onDown(baseContactPx: Float): ContactSample {
        if (profile.reportsPressure) {
            pressure = 0.80f + random.nextFloat() * 0.19f
        }
        if (profile.reportsSize) {
            size = 0.84f + random.nextFloat() * 0.16f
            touchMajor = baseContactPx * (0.84f + random.nextFloat() * 0.34f)
        }
        return snapshot()
    }

    /** MOVE 时按随机游走微调，保持压力—面积相关性。 */
    fun onMove(): ContactSample {
        if (profile.reportsPressure) {
            pressure = (pressure + (random.nextFloat() - 0.5f) * 0.05f).coerceIn(0.55f, 1f)
        }
        if (profile.reportsSize) {
            size = (0.62f + pressure * 0.36f + (random.nextFloat() - 0.5f) * 0.03f)
                .coerceIn(0.62f, 1f)
            touchMajor = (touchMajor * (0.985f + random.nextFloat() * 0.03f))
                .coerceIn(12f, 48f)
        }
        return snapshot()
    }

    private fun snapshot(): ContactSample {
        // 未上报的轴一律使用系统合成值：压力 1.0、尺寸 0。
        val p = if (profile.reportsPressure) pressure else 1f
        val s = if (profile.reportsSize) size else 0f
        val major = if (profile.reportsSize) touchMajor else 0f
        val minor = if (profile.reportsSize) touchMajor * (0.86f + random.nextFloat() * 0.10f) else 0f
        return ContactSample(
            pressure = p,
            size = s,
            touchMajor = major,
            touchMinor = minor,
            toolMajor = major,
            toolMinor = minor,
        )
    }

    /**
     * 不做漂移时的常量样本：与系统对真实触摸事件合成出来的值一致。
     * 拟人化关闭时用它，避免"关掉随机反而回到一组不存在的几何值"。
     */
    fun panelDefault(baseContactPx: Float): ContactSample {
        val size = if (profile.reportsSize) 1f else 0f
        val major = if (profile.reportsSize) baseContactPx else 0f
        return ContactSample(
            pressure = 1f,
            size = size,
            touchMajor = major,
            touchMinor = major,
            toolMajor = major,
            toolMinor = major,
        )
    }
}

/**
 * 按键落点锚定。
 *
 * 旧实现每次按压都在按钮内重新撒一次二维高斯点，帧间方差接近理论上限；真人
 * 重复按同一个按钮时，落点围绕一个固定的"手感锚点"聚集，锚点本身只随时间缓慢
 * 游走。方差比才是行为分析真正看的东西，因此这里改成：
 *
 * 1. 每个按钮维护一个锚点（按键身份 → 偏移），每次按压朝随机方向推一小步；
 * 2. 本次落点 = 锚点 + Rayleigh 抖动（σ = 0.22R），整体夹在安全半径内。
 */
class LandingAnchor(private val random: Random = Random.Default) {

    private val anchors = HashMap<Int, FloatArray>()

    fun reset(key: Int) {
        anchors.remove(key)
    }

    fun clear() {
        anchors.clear()
    }

    /**
     * 返回本次按压相对按钮中心的偏移。
     *
     * [square] = true 时按**方形**按钮处理：|x|、|y| 各自不超过 [maxRadius]
     * （也就是整个按钮遮罩都被覆盖到）。旧实现只按圆形裁剪，落点永远落在按钮
     * 内切圆里，看起来像"按钮里的一个子区域"，而且离边缘总是差一截。
     */
    fun offset(key: Int, maxRadius: Float, square: Boolean = true): Offset {
        if (maxRadius <= 0f) return Offset.Zero
        if (square) {
            // 方遮罩：在按钮内**均匀**取点。
            //
            // 「锚点 + 高斯」那套用在方形按钮上是错的：σ 再大，几百次按压之后仍然
            // 是一个中间密、边缘疏的小团，回放里看起来就是按钮里的一个子区域。
            // 真人手指落在按钮里的位置没有明显的中心偏好，均匀分布才和「按钮多大、
            // 落点范围就多大」的直觉一致。
            return Offset(
                (random.nextFloat() * 2f - 1f) * maxRadius,
                (random.nextFloat() * 2f - 1f) * maxRadius,
            )
        }
        val anchor = anchors.getOrPut(key) { seedAnchor(maxRadius, false) }
        // 圆遮罩（保留给需要「稳定手感锚点」的场景）：锚点每次游走 6%。
        val step = maxRadius * 0.06f
        val angle = random.nextFloat() * (2 * PI).toFloat()
        anchor[0] += cos(angle) * step * random.nextFloat()
        anchor[1] += sin(angle) * step * random.nextFloat()
        clampTo(anchor, maxRadius, false)

        val sigma = maxRadius * 0.30f
        var x = anchor[0] + gaussian() * sigma
        var y = anchor[1] + gaussian() * sigma
        val distance = sqrt(x * x + y * y)
        if (distance > maxRadius) {
            val scale = maxRadius / distance
            x *= scale
            y *= scale
        }
        return Offset(x, y)
    }

    /**
     * 首次按压某个按钮时给它的固定手感偏移。
     *
     * 真人对每个按钮都有一个固定的"够得着"的位置，之后只是缓慢漂移；这里在
     * 按钮范围内均匀取点（方形按面积均匀），之后由 [offset] 慢慢游走。
     */
    private fun seedAnchor(maxRadius: Float, square: Boolean): FloatArray {
        if (square) {
            return floatArrayOf(
                (random.nextFloat() * 2f - 1f) * maxRadius * 0.7f,
                (random.nextFloat() * 2f - 1f) * maxRadius * 0.7f,
            )
        }
        val radius = maxRadius * 0.55f * sqrt(random.nextFloat())
        val angle = random.nextFloat() * (2 * PI).toFloat()
        return floatArrayOf(radius * cos(angle), radius * sin(angle))
    }

    /** 近似标准正态（三次均匀之和，误差在 1% 以内，够用且不引入依赖）。 */
    private fun gaussian(): Float {
        val u = random.nextFloat() + random.nextFloat() + random.nextFloat() - 1.5f
        return u * 1.1547f
    }

    private fun clampTo(anchor: FloatArray, maxRadius: Float, square: Boolean) {
        if (square) {
            anchor[0] = anchor[0].coerceIn(-maxRadius, maxRadius)
            anchor[1] = anchor[1].coerceIn(-maxRadius, maxRadius)
            return
        }
        val distance = sqrt(anchor[0] * anchor[0] + anchor[1] * anchor[1])
        if (distance > maxRadius) {
            val scale = maxRadius / distance
            anchor[0] *= scale
            anchor[1] *= scale
        }
    }
}

/**
 * 间隔采样。
 *
 * 均匀分布（`nextLong(lo, hi)`）的直方图是平的，而真人手指的按键节奏近似对数
 * 正态：中位数附近密集，两侧有长尾。用同一个中位数和 σ 采样，观感一致，但
 * 统计形状不同。
 */
object IntervalSampler {

    fun logNormalMs(
        medianMs: Double,
        sigma: Double,
        minMs: Long,
        maxMs: Long,
        random: Random = Random.Default,
    ): Long {
        if (maxMs <= minMs) return minMs
        // 三次均匀的近似正态，再取指数，避免引入额外依赖与极端尾部。
        val z = (random.nextDouble() + random.nextDouble() + random.nextDouble() - 1.5) * 2.0
        val value = medianMs * exp(z * sigma * 0.5773502691896258)
        return value.toLong().coerceIn(minMs, maxMs)
    }

    /** 点击按住时长：中位数 62ms，长尾到 125ms。 */
    fun tapHoldMs(random: Random = Random.Default): Long =
        logNormalMs(medianMs = 62.0, sigma = 0.22, minMs = 50L, maxMs = 125L, random = random)

    /** 宏单步按住时长：中位数 55ms，范围 45–95ms。 */
    fun macroHoldMs(random: Random = Random.Default): Long =
        logNormalMs(medianMs = 55.0, sigma = 0.18, minMs = 45L, maxMs = 95L, random = random)

    /**
     * 抬手后重新落指的间隔（ms）。
     *
     * 真人在屏幕上「抬起再按下去」不可能在同一毫秒完成：指腹离屏、移动到新位置、
     * 再落下，最快也要 18ms 左右，常见 25–45ms。旧实现里 releasePointer 之后
     * 立刻 injectPointer，两条事件背靠背在同一毫秒内，是最容易被读出来的时序特征，
     * 短间隔的同点 UP/DOWN 还可能被引擎当成双击。
     *
     * 中位数 26ms、σ 0.28，范围 18–48ms。
     */
    fun liftToDownGapMs(random: Random = Random.Default): Long =
        logNormalMs(medianMs = 26.0, sigma = 0.28, minMs = 18L, maxMs = 48L, random = random)

    /**
     * WASD 松手回中的单步间隔（ms）。
     *
     * 旧实现是写死的 `delay(20L)` × 4 步，每次松手完全一样。真实拇指收回是先快
     * 后慢、每步时长都不同。中位数 21ms、σ 0.18，范围 14–34ms。
     */
    fun wasdReturnStepMs(random: Random = Random.Default): Long =
        logNormalMs(medianMs = 21.0, sigma = 0.18, minMs = 14L, maxMs = 34L, random = random)

    /** WASD 松手回中的步数：真人 4–7 步，中位数 5。 */
    fun wasdReturnSteps(random: Random = Random.Default): Int =
        (4 + (random.nextFloat() * random.nextFloat() * 4f).toInt()).coerceIn(4, 7)
}