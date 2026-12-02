package com.devoid.keysync.domain

/**
 * 逻辑触点 → MotionEvent pointerId（物理槽位）的映射。
 *
 * **为什么不能立刻复用刚释放的槽位**（这是「快速连按两个按钮，中间出现一条长线」的根因）：
 *
 * 1. `MotionEvent` 的 `pointerId` 只有 0..15 可用，守护进程侧正是用它来识别「这是同一根
 *    手指」——keytap 收到 `f <n> <id>:<x>:<y>` 后，按 id 找到上一次的 slot，**坐标变了就
 *    发 ABS_MT_POSITION_MOVE**。
 * 2. 旧实现 `acquire()` 取「最小空闲槽位」。按 C 抬起后槽位 3 立刻空出来，紧接着按 H
 *    又拿到槽位 3；而这两帧之间 keytap 还没看到释放帧（上层把「抬起 C」和「按下 H」
 *    合进了同一帧），于是它认为「id=3 的这根手指从 C 移动到了 H」，内核收到一条跨越
 *    屏幕的位移——轨迹上就是一条长线。
 * 3. 所以这里改成 **LRU**：优先用从未用过的槽位，其次用最久没用过的，刚释放的排最后。
 *    这样相邻两次按下几乎不可能拿到同一个 id，keytap 一定会看到「释放 → 新增」。
 *
 * 与 keytap 侧的「先释放后新增」配合使用，形成双保险。
 */
internal class PointerSlots(private val capacity: Int = 16) {

    private val slots = mutableMapOf<Int, Int>()

    /** 每个槽位最近一次被分配的序号；-1 表示从未用过。 */
    private val lastUsed = IntArray(capacity) { -1 }

    private var tick = 0

    fun acquire(logicalId: Int): Int? {
        slots[logicalId]?.let { return it }
        val chosen = (0 until capacity)
            .filter { it !in slots.values }
            .minByOrNull { lastUsed[it] }
            ?: return null
        slots[logicalId] = chosen
        lastUsed[chosen] = tick++
        return chosen
    }

    fun release(logicalId: Int) {
        val slot = slots.remove(logicalId) ?: return
        // 保留 lastUsed，让这个槽位排到队尾，短时间不会被下一个触点立刻复用。
        if (slot in 0 until capacity) lastUsed[slot] = tick++
    }

    fun clear() {
        slots.clear()
        for (i in 0 until capacity) lastUsed[i] = -1
        tick = 0
    }
}
