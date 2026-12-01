package com.devoid.keysync.domain.injection

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/**
 * 注入节奏整形的时间契约。
 *
 * 这些用例锁的是「事件之间的距离」而不是事件内容：一旦哪段代码又回到
 * 同一毫秒连发，或者抬手后立刻落指，这里必须先失败。
 */
class InjectionPacerTest {

    @Test fun firstEventIsSentImmediately() {
        val pacer = InjectionPacer(Random(3))
        assertEquals(0L, pacer.waitFor(pointerId = 1, kind = EventKind.DOWN, nowMs = 1_000L))
    }

    @Test fun backToBackEventsAreSpacedByThePanelPeriod() {
        val pacer = InjectionPacer(Random(5))
        // 模拟开火溢出补发：同一毫秒内连入 6 条 MOVE。
        var now = 10_000L
        val waits = (1..6).map {
            val wait = pacer.waitFor(pointerId = 7, kind = EventKind.MOVE, nowMs = now)
            now += wait
            wait
        }
        assertEquals(0L, waits.first())
        // 除第一条外，每条都要等到最小间隔之后。
        waits.drop(1).forEach { assertTrue("事件簇未被摊开: $waits", it >= InjectionPacer.MIN_EVENT_GAP_MS) }
        // 6 条事件至少跨 5 个最小间隔。
        assertTrue(waits.sum() >= InjectionPacer.MIN_EVENT_GAP_MS * 5)
    }

    @Test fun eventsAlreadySpacedEnoughAreNotDelayed() {
        val pacer = InjectionPacer(Random(7))
        var now = 20_000L
        repeat(5) {
            assertEquals(0L, pacer.waitFor(pointerId = 2, kind = EventKind.MOVE, nowMs = now))
            now += 16L // 60Hz 的鼠标合并后正常间隔
        }
    }

    @Test fun liftThenDownWaitsForAFingerToComeBack() {
        val pacer = InjectionPacer(Random(11))
        val upAt = 30_000L
        pacer.waitFor(pointerId = 3, kind = EventKind.UP, nowMs = upAt)
        // 同一毫秒立刻重新按下：必须等待一段人手间隔。
        val wait = pacer.waitFor(pointerId = 3, kind = EventKind.DOWN, nowMs = upAt)
        assertTrue("抬手后立刻落指未被拦截: wait=$wait", wait in 18L..48L)
    }

    @Test fun liftGapIsOnlyChargedOncePerLift() {
        val pacer = InjectionPacer(Random(13))
        val upAt = 40_000L
        pacer.waitFor(pointerId = 4, kind = EventKind.UP, nowMs = upAt)
        val first = pacer.waitFor(pointerId = 4, kind = EventKind.DOWN, nowMs = upAt)
        // 等待结束后真正的 DOWN（此时已经过去了 first ms）不应再被要求等待。
        val second = pacer.waitFor(pointerId = 4, kind = EventKind.DOWN, nowMs = upAt + first + 5L)
        assertEquals(0L, second)
    }

    @Test fun differentPointersAreIndependent() {
        val pacer = InjectionPacer(Random(17))
        val at = 50_000L
        pacer.waitFor(pointerId = 1, kind = EventKind.UP, nowMs = at)
        // 另一个触点的按下只受全局最小间隔约束，不受触点 1 的抬手间隔约束。
        val wait = pacer.waitFor(pointerId = 2, kind = EventKind.DOWN, nowMs = at)
        assertTrue(wait <= InjectionPacer.MIN_EVENT_GAP_MS)
    }

    @Test fun resetClearsAllPendingConstraints() {
        val pacer = InjectionPacer(Random(19))
        val at = 60_000L
        pacer.waitFor(pointerId = 1, kind = EventKind.UP, nowMs = at)
        pacer.reset()
        assertEquals(0L, pacer.waitFor(pointerId = 1, kind = EventKind.DOWN, nowMs = at))
    }

    @Test fun wasdReturnSamplingVariesAndStaysHuman() {
        val random = Random(23)
        val steps = (1..200).map { IntervalSampler.wasdReturnSteps(random) }
        assertTrue(steps.all { it in 4..7 })
        assertTrue("步数恒定: ${steps.toSet()}", steps.toSet().size > 1)

        val intervals = (1..200).map { IntervalSampler.wasdReturnStepMs(random) }
        assertTrue(intervals.all { it in 14L..34L })
        assertTrue("回中间隔恒定: ${intervals.toSet()}", intervals.toSet().size > 3)
    }

    @Test fun liftGapSamplingStaysInHumanRange() {
        val random = Random(29)
        val gaps = (1..200).map { IntervalSampler.liftToDownGapMs(random) }
        assertTrue(gaps.all { it in 18L..48L })
        assertTrue(gaps.toSet().size > 3)
    }
}