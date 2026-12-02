package com.devoid.keysync.domain.injection

import androidx.compose.ui.geometry.Offset
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 轮盘轨迹的几何拟真。
 *
 * 这些断言存在的意义是**反证旧实现会失败**：`center + R·(cosθ, sinθ)` 的半径标准差
 * 恒为 0、每圈闭合误差恒为 0；任何一条判据都足以让"完美圆圈"暴露。
 */
class WheelOrbitTest {

    private val center = Offset(600f, 1300f)
    private val radius = 120f

    private fun stdDev(values: List<Float>): Float {
        val mean = values.average()
        return kotlin.math.sqrt(values.sumOf { (it - mean) * (it - mean) } / values.size).toFloat()
    }

    @Test
    fun oneRevolutionIsNotAConstantRadius() {
        val orbit = WheelOrbit(Random(42))
        orbit.begin(center, radius)
        // 滚轮：12 格 = 一整圈，连续转两圈。
        val radii = (0 until 24).map { step ->
            val angle = (2 * PI).toFloat() * step / 12f
            val p = orbit.placeAtAngle(angle)
            hypot(p.x - center.x, p.y - center.y)
        }
        assertTrue("半径标准差 ${stdDev(radii)} 太小，轨迹仍接近正圆", stdDev(radii) > radius * 0.005f)
    }

    @Test
    fun secondRevolutionDoesNotCloseOnTheFirst() {
        val orbit = WheelOrbit(Random(7))
        orbit.begin(center, radius)
        val first = (0 until 12).map { step ->
            orbit.placeAtAngle((2 * PI).toFloat() * step / 12f)
        }
        val second = (0 until 12).map { step ->
            orbit.placeAtAngle((2 * PI).toFloat() * step / 12f)
        }
        val maxGap = first.indices.maxOf { hypot(second[it].x - first[it].x, second[it].y - first[it].y) }
        assertTrue("同角度两圈的落点最大间距 ${maxGap}px，轨迹是闭合的正圆", maxGap > 0.3f)
    }

    @Test
    fun angleStillDecidesTheSector() {
        val orbit = WheelOrbit(Random(11))
        orbit.begin(center, radius)
        var maxError = 0f
        for (deg in 0 until 360 step 30) {
            val target = Math.toRadians(deg.toDouble()).toFloat()
            val p = orbit.placeAtAngle(target)
            val actual = atan2(p.y - center.y, p.x - center.x)
            var diff = actual - target
            while (diff > PI) diff -= (2 * PI).toFloat()
            while (diff <= -PI) diff += (2 * PI).toFloat()
            maxError = maxOf(maxError, kotlin.math.abs(diff))
        }
        // 30° 一格的扇区判定：角度误差必须远小于半格 15°。
        // 上限 3.4° 由「圆心漂移 2%R + 切向噪声 1.8%rad」共同决定。
        assertTrue("角度误差 ${Math.toDegrees(maxError.toDouble())}° 过大，会选错轮盘项", maxError < 0.06f)
    }

    @Test
    fun intentBeyondTheBoundaryHugsACurveNotACircle() {
        val orbit = WheelOrbit(Random(3))
        orbit.begin(center, radius)
        // 鼠标在外圈绕：意图半径恒为 2R，全部被边界截断。
        val radii = (0 until 240).map { step ->
            val angle = (2 * PI).toFloat() * step / 60f
            val intent = Offset(
                kotlin.math.cos(angle) * radius * 2f,
                kotlin.math.sin(angle) * radius * 2f,
            )
            val p = orbit.placeAtIntent(intent)
            hypot(p.x - center.x, p.y - center.y)
        }
        assertTrue("贴边界时半径标准差 ${stdDev(radii)} 太小", stdDev(radii) > 0.8f)
        // 旧实现投影到正圆：**同一个角度永远是同一个半径**，把绕圈次数加十倍也不变。
        // 这里让鼠标停在同一个方向不动，半径必须仍在缓慢变化（呼吸 + 漂移 + 抖动）。
        val hold = (0 until 120).map {
            val p = orbit.placeAtIntent(Offset(radius * 2f, 0f))
            hypot(p.x - center.x, p.y - center.y)
        }
        assertTrue("同一角度静置时半径标准差 ${stdDev(hold)} 为 0", stdDev(hold) > 0.05f)
    }

    @Test
    fun boundaryIsSmoothInAngleAndBoundedInAmplitude() {
        val orbit = WheelOrbit(Random(5))
        orbit.begin(center, radius)
        val limits = (0 until 720).map { orbit.limitAt((2 * PI).toFloat() * it / 720f) }
        val spread = limits.max() - limits.min()
        // 每次按住都是一条随机椭圆（扁率 0.72–1.0），所以边界起伏可以到 28% R。
        assertTrue("边界起伏 $spread px 太小", spread > radius * 0.02f)
        assertTrue("边界起伏 $spread px 过大，会选出错误的轮盘项", spread < radius * 0.36f)
        // 相邻 0.5° 之间的跳变必须很小：这条曲线是连续的，不是逐点噪声。
        val maxJump = (1 until limits.size).maxOf { kotlin.math.abs(limits[it] - limits[it - 1]) }
        assertTrue("边界最大跳变 $maxJump px，曲线不连续", maxJump < radius * 0.02f)
    }

    @Test
    fun everyPressSamplesANewBoundary() {
        val orbit = WheelOrbit(Random(9))
        val first = run {
            orbit.begin(center, radius)
            (0 until 8).map { orbit.limitAt((2 * PI).toFloat() * it / 8f) }
        }
        orbit.end()
        val second = run {
            orbit.begin(center, radius)
            (0 until 8).map { orbit.limitAt((2 * PI).toFloat() * it / 8f) }
        }
        val delta = first.indices.maxOf { kotlin.math.abs(first[it] - second[it]) }
        assertTrue("两次按下的边界完全相同（间距 $delta px）", delta > 0.5f)
    }

    @Test
    fun centerDriftStaysSmall() {
        val orbit = WheelOrbit(Random(13))
        orbit.begin(center, radius)
        // 圆盘中心不动、鼠标停在原地：只有漂移和抖动，总偏移必须仍是"手指级"。
        val intent = Offset(radius * 0.6f, 0f)
        val points = (0 until 600).map { orbit.placeAtIntent(intent) }
        val maxOffset = points.maxOf { hypot(it.x - center.x - intent.x, it.y - center.y - intent.y) }
        assertTrue("静置时触点漂移 $maxOffset px 过大", maxOffset < radius * 0.08f)
    }

    @Test
    fun afterEndTheOrbitFallsBackToPlainGeometry() {
        val orbit = WheelOrbit(Random(17))
        orbit.begin(center, radius)
        orbit.end()
        val p = orbit.placeAtAngle(0f, fraction = 1f)
        assertEquals(center.x + radius, p.x, 0.001f)
        assertEquals(center.y, p.y, 0.001f)
    }
}
