package com.devoid.keysync.domain.injection

import androidx.compose.ui.geometry.Offset
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * 轮盘触点的几何拟真。
 *
 * 旧实现把触点放在 `center + R·(cosθ, sinθ)` 上：θ 由滚轮格数按 30° 精确累加，R 是配置值。
 * 于是"一直转"得到的轨迹是一条**正圆**：
 *
 * ```
 * 半径方差 σ_r = 0.000 px      每圈都回到同一个点，闭合误差 0
 * 角增量方差     = 0.000 rad   每格恒为 30.0°
 * ```
 *
 * 手指做不到这件事，"一直转鼠标"这件事本来也不会来自滚轮——所以这两条是最好用的判据。
 * 拖拽路径更直白：[withinWheel] 把超出半径的位移**沿半径方向投影回圆周**，只要鼠标
 * 在外圈绕圈，每个采样点都精确落在同一个半径上，得到一圈数学意义上的圆。
 *
 * 这里把"圆周"换成一条每次按住都重新采样、并且缓慢呼吸的**闭合不规则曲线**：
 *
 * | 分量 | 量级 | 真实对应 |
 * |---|---|---|
 * | 一阶谐波 `lobe1` | 1.8%–4.0% R | 拇指朝不同方向能伸到的距离不同（偏心） |
 * | 二阶谐波 `lobe2` | 1.0%–2.4% R | 虎口方向的两处可达性内凹 |
 * | 呼吸 | 1.2%，0.10–0.22Hz | 按住不动时指腹蠕动，边界本身在变 |
 * | 圆心漂移 | 随机游走，≤2% R | 同一段手势里手腕也在微动 |
 * | 高通抖动 | <0.3% R | 指纹脊线与触控 IC 的噪声 |
 * | 切向噪声 | ±0.01 rad | 角度不是格数的线性函数 |
 *
 * **角度仍然由调用方决定**：这里只叠 ±0.01 rad（≈0.6°）的切向噪声，30° 一格的扇区
 * 判定完全不受影响，轮盘选中的项目不会变。半径才是被彻底改掉的那一项。
 *
 * 全部纯 Kotlin、随机源可注入，单元测试可以直接验证"不再是一个圆"。
 */
class WheelOrbit(private val random: Random = Random.Default) {

    private var center = Offset.Zero
    private var nominalRadius = 1f

    private var lobe1 = 0f
    private var lobe2 = 0f
    private var phase1 = 0f
    private var phase2 = 0f

    /** 本次按住的椭圆扁率（短轴/长轴，0.72–1.0）与长轴方向。 */
    private var axisRatio = 1f
    private var axisRotation = 0f

    private var breathePhase = 0f
    private var breatheRate = 0f

    private var drift = Offset.Zero
    private var driftStep = 0f
    private var driftLimit = 0f

    private var tremor = Offset.Zero
    private var tremorAmp = 0f

    private var tang = 0f
    private var lastAngle = 0f

    var isActive: Boolean = false
        private set

    /**
     * 一次轮盘手势开始：重新采样整条边界。
     *
     * 返回按下时实际使用的落点——不是精确圆心，真人按下去总有 3%–7% 半径的偏差，
     * 而且这个偏差本身就是一个角度（真机在正中心 `atan2(0,0)` 是无定义角）。
     */
    fun begin(center: Offset, radius: Float): Offset {
        this.center = center
        nominalRadius = radius.coerceAtLeast(1f)
        lobe1 = (0.018f + random.nextFloat() * 0.022f) * randomSign()
        lobe2 = (0.010f + random.nextFloat() * 0.014f) * randomSign()
        phase1 = random.nextFloat() * TAU
        phase2 = random.nextFloat() * TAU
        // 每次按住都是一条**椭圆**：长短轴比例与朝向都随机重采样。
        // 拇指绕圈本来就不是正圆——手掌支点在圈外，划过的是一个偏心椭圆。
        // 只有谐波（±2%–4%）时，视觉上仍然是一个圆；扁率才是最明显的那一档。
        axisRatio = 0.72f + random.nextFloat() * 0.28f
        axisRotation = random.nextFloat() * TAU
        breathePhase = random.nextFloat() * TAU
        breatheRate = 0.10f + random.nextFloat() * 0.12f
        driftLimit = nominalRadius * 0.020f
        driftStep = nominalRadius * 0.0045f
        tremorAmp = nominalRadius * 0.0022f
        tremor = Offset.Zero
        tang = 0f
        drift = polar(random.nextFloat() * TAU, driftLimit * random.nextFloat() * 0.6f)
        lastAngle = 0f
        isActive = true
        return this.center + polar(
            random.nextFloat() * TAU,
            nominalRadius * (0.03f + random.nextFloat() * 0.04f),
        )
    }

    fun end() {
        isActive = false
        tremor = Offset.Zero
        drift = Offset.Zero
        tang = 0f
    }

    /**
     * 当前可达边界在 [angleRad] 上的半径（含谐波与呼吸）。
     *
     * 同一个手势内它是 [angleRad] 的确定性函数——所以它是一条稳定的闭合曲线，
     * 而不是每个采样点独立乱跳（那样等于把圆心噪声当成圆，同样不真实）。
     */
    fun limitAt(angleRad: Float): Float {
        // 椭圆：长轴 = nominalRadius，短轴 = ratio × 长轴，长轴方向每次按住随机。
        // r(θ) = ab / sqrt((b·cos)² + (a·sin)²)，a = 1（归一化），b = axisRatio。
        val local = angleRad - axisRotation
        val axisA = 1f
        val axisB = axisRatio
        val ca = cos(local) * axisB
        val sa = sin(local) * axisA
        val ellipse = (axisA * axisB) / sqrt(ca * ca + sa * sa)
        val harmonic = 1f + lobe1 * sin(angleRad + phase1) + lobe2 * sin(2f * angleRad + phase2)
        val breathe = 1f + BREATHE_AMPLITUDE * sin(breathePhase)
        return nominalRadius * ellipse * harmonic * breathe
    }

    /**
     * 角度驱动（滚轮每格 30°）：给出触点的绝对坐标。
     *
     * [fraction] 是半径占可达边界的比例，1.0 = 贴着外圈。
     */
    fun placeAtAngle(angleRad: Float, fraction: Float = 0.985f): Offset {
        if (!isActive) return center + polar(angleRad, nominalRadius * fraction)
        advance()
        lastAngle = angleRad
        val radius = limitAt(angleRad) * fraction
        return center + drift + polar(angleRad + tangentialNoise(), radius) + tremor
    }

    /**
     * 位移驱动（鼠标在当前圆盘内移动选择）：[intent] 是相对圆心的意图位移。
     *
     * 未到边界时跟随意图（外圈由人控制，本来就不机械）；到边界后贴着这条不规则
     * 边界走——这正是原来"投影到正圆"的地方。
     */
    fun placeAtIntent(intent: Offset): Offset {
        if (!isActive) return center + intent
        val radius = hypot(intent.x, intent.y)
        val angle = if (radius > 0.01f) atan2(intent.y, intent.x) else lastAngle
        advance()
        lastAngle = angle
        val limit = limitAt(angle)
        val outRadius = if (radius > limit) limit else radius
        return center + drift + polar(angle + tangentialNoise(), outRadius) + tremor
    }

    /** 每采样推进一次呼吸相位、圆心漂移与抖动。 */
    private fun advance() {
        breathePhase += TAU * breatheRate * ASSUMED_SAMPLE_SECONDS
        if (breathePhase > TAU) breathePhase -= TAU

        // 圆心随机游走：步长小、有界，几十个采样才看得出偏向。
        drift += polar(random.nextFloat() * TAU, driftStep * random.nextFloat())
        val distance = hypot(drift.x, drift.y)
        if (distance > driftLimit && distance > 0f) drift *= driftLimit / distance

        // 高通：新噪声只占 28%，避免逐采样白噪声（那是 60Hz 带宽，不是手指的抖动）。
        val noise = Offset(random.nextFloat() * 2f - 1f, random.nextFloat() * 2f - 1f)
        tremor = tremor * 0.72f + noise * (tremorAmp * 0.28f)

        // 切向同理：低通后的有界随机游走，量级远小于一个扇区。
        val target = (random.nextFloat() * 2f - 1f) * TANGENTIAL_SIGMA
        tang = tang * 0.65f + target * 0.35f
    }

    private fun tangentialNoise(): Float = tang.coerceIn(-TANGENTIAL_MAX, TANGENTIAL_MAX)

    private fun randomSign(): Float = if (random.nextBoolean()) 1f else -1f

    private fun polar(angleRad: Float, radius: Float): Offset =
        Offset(cos(angleRad) * radius, sin(angleRad) * radius)

    private companion object {
        const val TAU = (2 * PI).toFloat()

        /** 呼吸幅度：外圈半径整体 ±1.2%。 */
        const val BREATHE_AMPLITUDE = 0.012f

        /**
         * 呼吸相位按采样推进时假定的采样间隔（秒）。
         *
         * 真实采样间隔由鼠标回报率决定（5–8ms），这里取 8ms：呼吸是 0.1–0.22Hz 的
         * 慢变量，8ms 与 5ms 的差别在视觉和统计上都不可分辨。
         */
        const val ASSUMED_SAMPLE_SECONDS = 0.008f

        const val TANGENTIAL_SIGMA = 0.010f
        const val TANGENTIAL_MAX = 0.018f
    }
}
