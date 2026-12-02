package com.devoid.keysync.domain.injection

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * 真实感模型的分布约束。
 *
 * 这些用例锁的是"形状"而不是具体数值：注入事件的时间戳、触点参数、落点
 * 一旦退回固定值或均匀随机，统计特征就会重新变得可分，测试应当先失败。
 */
class TouchRealismTest {

    @Test fun downEventHasEqualDownAndEventTime() {
        val clock = TouchClock(random = Random(7))
        val down = clock.startGesture(10_000L)
        val stamp = clock.stamp(10_000L)
        assertEquals(down, stamp.downTimeMs)
        assertEquals(down, stamp.eventTimeMs)
    }

    @Test fun injectedEventTimeLagsTheCallByAHumanLatency() {
        // 实测目标：Redmi M098FE / fts_ts 上真实手指事件为 1–10ms（中位数 5–6ms）。
        // 注入侧只模拟"采样到上报"这一段，投递开销由系统加，因此这里应当落在 0–7ms。
        val clock = TouchClock(random = Random(11))
        val start = 50_000L
        clock.startGesture(start)
        // 先消费掉 DOWN（它与手势起点同刻），否则会把调用间隔算进延迟。
        val downLatency = start - clock.stamp(start).eventTimeMs
        assertTrue("DOWN 延迟越界: $downLatency", downLatency in 0L..7L)
        val latencies = (1..200).map {
            val now = start + it * 8L
            val stamp = clock.stamp(now)
            now - stamp.eventTimeMs
        }
        assertTrue("延迟超出实测范围: ${latencies.maxOrNull()}", latencies.all { it in 0L..7L })
        // 固定值仍是特征；至少要有多种取值。
        assertTrue(latencies.toSet().size > 2)
        // 允许偶尔为 0（真实分布里也有 1ms 这一档），但不能整体为 0。
        assertTrue("延迟几乎恒为 0，退回旧行为", latencies.count { it > 0 } > latencies.size / 2)
    }

    @Test fun eventTimeNeverGoesBackwardsInAGesture() {
        val clock = TouchClock(random = Random(13))
        clock.startGesture(1_000L)
        var previous = Long.MIN_VALUE
        repeat(400) { index ->
            val stamp = clock.stamp(1_000L + index * 4L)
            assertTrue("eventTime 倒退: ${stamp.eventTimeMs} < $previous", stamp.eventTimeMs >= previous)
            assertTrue("eventTime 超前: ${stamp.eventTimeMs} > now", stamp.eventTimeMs <= 1_000L + index * 4L)
            previous = stamp.eventTimeMs
        }
    }

    @Test fun newGestureGetsAFreshDownTime() {
        val clock = TouchClock(random = Random(17))
        val first = clock.startGesture(2_000L)
        clock.endGesture()
        val second = clock.startGesture(9_000L)
        assertTrue(second > first)
        val stamp = clock.stamp(9_000L)
        assertEquals(second, stamp.eventTimeMs)
    }

    @Test fun contactGeometryDriftsAndStaysPhysical() {
        // 只有面板真的上报压力/尺寸时，才允许做区间内的漂移。
        val drift = ContactDrift(Random(23), TouchPanelProfile.FULL)
        val down = drift.onDown(baseContactPx = 24f)
        assertTrue(down.pressure in 0.80f..1.0f)
        assertTrue(down.size in 0.84f..1.0f)
        assertTrue(down.touchMajor in 12f..48f)
        // 接触椭圆不能退化成正方形。
        assertTrue(down.touchMajor > down.touchMinor)

        val samples = (1..120).map { drift.onMove() }
        assertTrue(samples.all { it.pressure in 0.55f..1f })
        assertTrue(samples.all { it.size in 0.62f..1f })
        assertTrue(samples.all { it.touchMajor in 12f..48f })
        // 整段手势压力必须持续变化，而不是 DOWN 采样一次后恒定。
        assertTrue(samples.map { it.pressure }.toSet().size > 5)
        assertTrue(samples.map { it.touchMajor }.toSet().size > 5)
    }

    @Test fun minimalPanelKeepsGeometryConstantLikeTheRealDevice() {
        // Redmi M098FE / fts_ts 实测：不下发 ABS_MT_PRESSURE，也不需要接触面积。
        // 此时系统合成值就是「压力 1.0、尺寸 0」，注入必须完全一致。
        val drift = ContactDrift(Random(47), TouchPanelProfile.MINIMAL)
        val samples = listOf(drift.onDown(24f)) + (1..80).map { drift.onMove() }
        assertTrue("压力不该变化: ${samples.map { it.pressure }.toSet()}",
            samples.all { it.pressure == 1f })
        assertTrue("尺寸不该非零: ${samples.map { it.touchMajor }.toSet()}",
            samples.all { it.size == 0f && it.touchMajor == 0f && it.touchMinor == 0f })
    }

    @Test fun panelDefaultMatchesSystemSynthesisWhenHumanizationIsOff() {
        val minimal = ContactDrift(Random(53), TouchPanelProfile.MINIMAL).panelDefault(24f)
        assertEquals(1f, minimal.pressure, 0f)
        assertEquals(0f, minimal.size, 0f)
        assertEquals(0f, minimal.touchMajor, 0f)

        val full = ContactDrift(Random(53), TouchPanelProfile.FULL).panelDefault(24f)
        assertEquals(1f, full.pressure, 0f)
        assertEquals(1f, full.size, 0f)
        assertEquals(24f, full.touchMajor, 0f)
    }

    @Test fun panelProfileIsDerivedFromDeclaredAxes() {
        assertEquals(TouchPanelProfile.MINIMAL,
            TouchPanelProfile.of(isTouchSource = true, hasPressureAxis = false, hasTouchMajorAxis = false))
        assertEquals(TouchPanelProfile.FULL,
            TouchPanelProfile.of(isTouchSource = true, hasPressureAxis = true, hasTouchMajorAxis = true))
        // 非触摸源一律按最小画像处理。
        assertEquals(TouchPanelProfile.MINIMAL,
            TouchPanelProfile.of(isTouchSource = false, hasPressureAxis = true, hasTouchMajorAxis = true))
        // 只声明压力、没声明接触尺寸：压力可以漂移，尺寸仍必须是 0。
        val pressureOnly =
            TouchPanelProfile.of(isTouchSource = true, hasPressureAxis = true, hasTouchMajorAxis = false)
        val sample = ContactDrift(Random(59), pressureOnly).onDown(24f)
        assertEquals(0f, sample.touchMajor, 0f)
        assertTrue(sample.pressure in 0.80f..1.0f)
    }

    @Test fun landingPointsFillTheWholeButtonMask() {
        val anchor = LandingAnchor(Random(29))
        val radius = 30f
        val points = (1..400).map { anchor.offset(key = 1, maxRadius = radius) }
        // 方形按钮：两个轴各自不超过半边长，也就是整个遮罩都可达。
        assertTrue(points.all { abs(it.x) <= radius + 0.01f && abs(it.y) <= radius + 0.01f })

        // 落点必须是**均匀**铺满按钮，而不是聚成中间一团（那正是"子区域"的观感）。
        // 半边长 50% 之外的面积占 75%，实测占比应接近它。
        val farPoints = points.count {
            abs(it.x) > radius * 0.5f || abs(it.y) > radius * 0.5f
        }
        assertTrue("落点没有铺满遮罩：外圈只有 $farPoints/400", farPoints > 400 * 0.62f)

        // 方差也要接近均匀分布（方形均匀：两轴合计 2R²/3）。
        val meanX = points.map { it.x }.average()
        val meanY = points.map { it.y }.average()
        val variance = points.sumOf { (it.x - meanX) * (it.x - meanX) + (it.y - meanY) * (it.y - meanY) } / points.size
        val uniformVariance = radius * radius * 2f / 3f
        assertTrue("落点方差 $variance 明显低于均匀采样 $uniformVariance", variance > uniformVariance * 0.75f)
    }

    @Test fun differentKeysGetIndependentAnchors() {
        val anchor = LandingAnchor(Random(31))
        val a = (1..80).map { anchor.offset(1, 30f) }
        val b = (1..80).map { anchor.offset(2, 30f) }
        val dx = a.map { it.x }.average() - b.map { it.x }.average()
        val dy = a.map { it.y }.average() - b.map { it.y }.average()
        // 两个按钮的锚点不应重合到同一个点（概率上几乎不会）。
        assertTrue(sqrt(dx * dx + dy * dy) > 0.5)
    }

    @Test fun zeroRadiusProducesNoOffset() {
        assertEquals(0f, LandingAnchor(Random(37)).offset(1, 0f).x, 0f)
    }

    @Test fun intervalSamplerStaysInsideWindowAndIsNotUniform() {
        val random = Random(41)
        val samples = (1..400).map { IntervalSampler.logNormalMs(62.0, 0.22, 50L, 125L, random) }
        assertTrue(samples.all { it in 50L..125L })
        val buckets = samples.groupingBy { (it - 50) / 15 }.eachCount()
        // 均匀分布下每个桶应当接近 400/5；对数正态明显偏向前段。
        assertTrue("分布未体现对数正态形状: $buckets", (buckets[0] ?: 0) > (buckets[4] ?: 0) * 2)
    }

    @Test fun tapAndMacroHoldRespectTheirHumanRanges() {
        val taps = (1..200).map { IntervalSampler.tapHoldMs() }
        assertTrue(taps.all { it in 50L..125L })
        assertTrue(taps.toSet().size > 5)

        val macroHolds = (1..200).map { IntervalSampler.macroHoldMs() }
        assertTrue(macroHolds.all { it in 45L..95L })
        assertTrue(macroHolds.toSet().size > 5)
    }

    @Test fun touchscreenSelectionPrefersRealDevice() {
        val devices = listOf(
            DeviceSnapshot(id = 3, sources = 0x00000004, isVirtual = false, name = "gpio-keys"),
            DeviceSnapshot(id = 5, sources = 0x00001002, isVirtual = true, name = "virtual-touch"),
            DeviceSnapshot(id = 9, sources = 0x00001002, isVirtual = false, name = "touchscreen"),
        )
        assertEquals(9, TouchDeviceResolver.selectTouchscreen(devices))
    }

    @Test fun touchscreenSelectionFallsBackToVirtualThenZero() {
        assertEquals(
            5,
            TouchDeviceResolver.selectTouchscreen(
                listOf(DeviceSnapshot(id = 5, sources = 0x00001002, isVirtual = true)),
            ),
        )
        assertEquals(0, TouchDeviceResolver.selectTouchscreen(emptyList()))
        assertEquals(
            0,
            TouchDeviceResolver.selectTouchscreen(
                listOf(DeviceSnapshot(id = 2, sources = 0x00000001, isVirtual = false)),
            ),
        )
    }
}