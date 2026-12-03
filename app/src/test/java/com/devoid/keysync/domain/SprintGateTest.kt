package com.devoid.keysync.domain
import org.junit.Assert.*
import org.junit.Test
class SprintGateTest {
    @Test fun pureBackwardNeverSprints() {
        val gate = SprintGate()
        assertFalse(gate.allowed(backwardHeld = true, lateralHeld = false))
    }

    @Test fun forwardAndStrafePreserveSprint() {
        val gate = SprintGate()
        assertTrue(gate.allowed(backwardHeld = false, lateralHeld = false))
        assertTrue(gate.allowed(backwardHeld = false, lateralHeld = true))
    }

    @Test fun backwardWithLateralSprints() {
        val gate = SprintGate()
        assertTrue(gate.allowed(backwardHeld = true, lateralHeld = true))
    }

    @Test fun releasingBackwardRestoresSprintWithoutShiftRepress() {
        val gate = SprintGate()
        assertFalse(gate.allowed(backwardHeld = true, lateralHeld = false))
        // 松开 S 后，同一个 Shift 仍按住，应当立即恢复疾跑。
        assertTrue(gate.allowed(backwardHeld = false, lateralHeld = false))
    }
}
