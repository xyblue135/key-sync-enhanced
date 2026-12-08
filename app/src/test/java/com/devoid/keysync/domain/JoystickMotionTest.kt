package com.devoid.keysync.domain

import androidx.compose.ui.geometry.Offset
import org.junit.Assert.*
import org.junit.Test

class JoystickMotionTest {
    private val sprint = 512
    private val center = Offset(300f, 700f)
    private class Rig {
        val events = mutableListOf<String>()
        var anchor = Offset.Zero
        var target = Offset.Zero
        val motion = JoystickMotion(512,
            release = { events.add("up:$it") },
            start = { id, c, p -> anchor = c; target = p; events.add("down:$id") },
            move = { id, p -> target = p; events.add("move:$id") })
    }
    @Test fun directionChangesDuringSprintMoveWithoutReanchor() {
        // 疾跑中换向（W+A → W）只发 MOVE：旧的「每次换向都 release + DOWN」会让
        // 游戏看到摇杆瞬间回中再按下，表现为松开 A 时顿一下、方向甩到另一侧。
        for (side in listOf(-1, 1)) {
            val rig = Rig()
            val forward = center + sprintOffset(1, 0, 220f, 120f)
            val diagonal = center + sprintOffset(1, side, 220f, 120f)
            rig.motion.update(3, 1 or sprint, center, forward)
            rig.motion.update(3, 1 or (if (side < 0) 2 else 8) or sprint, center, diagonal)
            assertEquals("move:3", rig.events.last())
            assertFalse(rig.events.contains("up:3"))
            rig.motion.update(3, 1 or sprint, center, forward)
            assertEquals("move:3", rig.events.last())
            assertFalse(rig.events.contains("up:3"))
            assertEquals(forward, rig.target)
        }
    }
    @Test fun sprintPushCanSlideWithoutReleasing() {
        // 按 Shift 时不再 release + 瞬移：交给调用方沿同一方向补中间点。
        val rig = Rig()
        rig.motion.update(3, 1, center, Offset(300f, 620f))
        rig.events.clear()
        val handedOff = !rig.motion.update(
            3,
            1 or sprint,
            center,
            Offset(300f, 470f),
            sendTarget = false,
            reanchorOnSprint = false,
        )
        assertTrue(handedOff)
        assertTrue(rig.events.isEmpty())
        assertEquals(Offset(300f, 470f), rig.motion.target)
        // 真正注出去的还是旧落点；疾跑推杆被打断时应从这里续接，而不是跳到名义终点。
        assertEquals(Offset(300f, 620f), rig.motion.lastSentPoint)
    }

    @Test fun interruptedTransitionContinuesFromLastSentPoint() {
        val rig = Rig()
        val start = Offset(320f, 660f)
        val walkTarget = Offset(300f, 620f)
        rig.motion.update(
            3,
            1,
            center,
            walkTarget,
            sendTarget = false,
            startOffset = start,
        )
        // 过渡中途按 Shift：update 只登记新目标，不发事件，lastSent 应停在旧起点。
        val handedOff = !rig.motion.update(
            3,
            1 or sprint,
            center,
            Offset(300f, 470f),
            sendTarget = false,
            reanchorOnSprint = false,
        )
        assertTrue(handedOff)
        assertEquals(start, rig.motion.lastSentPoint)
        assertFalse(rig.events.contains("up:3"))
    }

    @Test fun steadySprintDoesNotRestartAndOnlyJoystickIsReleased() {
        val rig = Rig()
        repeat(100) { rig.motion.update(3, 1 or sprint, center, Offset(300f, 480f)) }
        assertEquals(listOf("down:3"), rig.events)
        rig.motion.update(3, 0, center, center)
        assertEquals(listOf("down:3", "up:3"), rig.events)
    }
    @Test fun walkingKeepsContactButEnteringAndLeavingSprintReanchor() {
        val rig = Rig()
        rig.motion.update(3, 1, center, Offset(300f, 600f))
        rig.motion.update(3, 9, center, Offset(350f, 650f))
        assertEquals("move:3", rig.events.last())
        rig.motion.update(3, 9 or sprint, center, Offset(420f, 480f))
        assertEquals(listOf("up:3", "down:3"), rig.events.takeLast(2))
        rig.motion.update(3, 1, center, Offset(300f, 600f))
        assertEquals(listOf("up:3", "down:3"), rig.events.takeLast(2))
        rig.motion.reset(); rig.events.clear()
        rig.motion.update(4, 1 or sprint, center, Offset(300f, 480f))
        assertEquals(listOf("down:4"), rig.events)
    }
}
