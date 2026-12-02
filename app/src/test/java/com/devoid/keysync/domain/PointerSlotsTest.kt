package com.devoid.keysync.domain
import org.junit.Assert.*
import org.junit.Test

/**
 * 逻辑触点 → pointerId（物理槽位）映射。
 *
 * 除了「高编号映射也用合法 finger id」之外，这里还锁住一条回归：
 * **刚释放的槽位不能被下一个触点立刻复用**。守护进程（keytap）是按 pointerId
 * 识别「这是同一根手指」的；一旦复用，`C 抬起` 与 `H 按下` 会被读成
 * 「同一根手指从 C 移到了 H」，轨迹上就是一条跨越屏幕的长线。
 * 详见 PointerSlots 的类注释。
 */
class PointerSlotsTest {
    @Test fun highMappingNumbersUseValidFingerIds() {
        val slots = PointerSlots()
        assertEquals(0, slots.acquire(90))
        assertEquals(1, slots.acquire(300))
        assertEquals(0, slots.acquire(90))
    }

    @Test fun releasedSlotIsNotImmediatelyReused() {
        val slots = PointerSlots()
        slots.acquire(40); slots.acquire(50); slots.acquire(60) // 0,1,2
        slots.release(50)                                       // slot 1 空出，但排到队尾
        assertEquals(2, slots.acquire(60))                      // 已存在，id 不变
        // 新触点必须拿到未用过的 3，而不是刚释放的 1。
        assertEquals(3, slots.acquire(70))
    }

    @Test fun releasedSlotsGoToTheBackOfTheQueue() {
        val slots = PointerSlots(capacity = 3)
        assertEquals(0, slots.acquire(1))
        assertEquals(1, slots.acquire(2))
        slots.release(1)                  // slot 0 空出，但排到队尾
        assertEquals(2, slots.acquire(3)) // 优先发从未用过的 2
        assertEquals(0, slots.acquire(4)) // 没有新槽位了，才轮到刚释放的 0
    }

    @Test fun limitAppliesOnlyToSimultaneousTouches() {
        val slots = PointerSlots()
        repeat(16) { assertEquals(it, slots.acquire(100 + it)) }
        assertNull(slots.acquire(999))
        slots.release(105); assertEquals(5, slots.acquire(999))
        slots.clear(); assertEquals(0, slots.acquire(10000))
    }
}
