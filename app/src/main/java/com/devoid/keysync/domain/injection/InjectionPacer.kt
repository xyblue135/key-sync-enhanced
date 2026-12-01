package com.devoid.keysync.domain.injection

import kotlin.random.Random

/** 注入事件的种类，只用于节奏整形，不参与事件构建。 */
enum class EventKind { DOWN, MOVE, UP, CANCEL }

/**
 * 注入节奏整形。
 *
 * 真实触摸面板按 4–8ms 的周期上报，两条事件之间不可能出现 0ms 间隔；真人抬手再
 * 落指也要 18–48ms。而注入端是「谁调用谁入队」：开火溢出补发会在同一个循环里
 * 连发 6 条 MOVE，回中逻辑是 release 之后立刻 inject，两者都表现为同一毫秒内的
 * 事件簇——这是不需要任何模型就能读出来的特征。
 *
 * [InjectionPacer] 只回答一个问题：「这条事件最早能在什么时候发出去」，把时间
 * 整形从事件内容里彻底分离出来。实际等待由调用方（注入队列的串行协程）执行，
 * 所以不会阻塞上层键鼠回调。
 *
 * 两类约束：
 * 1. **全局最小间隔**：任何两条注入事件之间至少 [MIN_EVENT_GAP_MS]，对应 125–250Hz
 *    的面板上报率上限。批处理已经把高频鼠标位移合并，这里只限制发送频率，不丢位移。
 * 2. **同触点抬手到落指**：同一 pointer 的 UP 之后至少 [Random] 采样的 18–48ms 才允许
 *    再次 DOWN，模拟指腹离屏再落下。
 */
class InjectionPacer(private val random: Random = Random.Default) {

    /** 每个触点最近一次 UP 的预计发送时刻；只保留仍在窗口内的条目。 */
    private val lastUpTime = HashMap<Int, Long>()
    private var lastEmitTime = 0L

    fun reset() {
        lastUpTime.clear()
        lastEmitTime = 0L
    }

    fun forgetPointer(pointerId: Int) {
        lastUpTime.remove(pointerId)
    }

    /**
     * 计算该事件需要等待的毫秒数，并把它的预计发送时刻记入内部状态。
     *
     * 返回值是「从现在起还要等多久」，调用方 `delay(waitMs)` 之后即可注入。
     *
     * [scripted] 表示这条事件来自用户显式配置的脚本（点击宏、按键序列宏、批量落点）。
     * 这类事件只受面板物理最小间隔约束，不受人手抬落间隔约束：用户既然把宏配成
     * 10ms 连点，把间隔拉长到 30ms 等于改了他的宏。宏的节奏本身由用户配置决定，
     * 这不是拟人化能负责的部分。
     */
    fun waitFor(
        pointerId: Int,
        kind: EventKind,
        nowMs: Long,
        scripted: Boolean = false,
    ): Long {
        var sendAt = nowMs
        val sinceLastEmit = nowMs - lastEmitTime
        if (lastEmitTime != 0L && sinceLastEmit < MIN_EVENT_GAP_MS) {
            sendAt = lastEmitTime + MIN_EVENT_GAP_MS
        }
        if (!scripted) {
            if (kind == EventKind.DOWN) {
                val upAt = lastUpTime[pointerId]
                if (upAt != null) {
                    val liftGap = IntervalSampler.liftToDownGapMs(random)
                    if (nowMs - upAt < liftGap) {
                        sendAt = maxOf(sendAt, upAt + liftGap)
                    }
                    // 已经用它算过一次间隔，之后同触点的 DOWN 不再重复等待。
                    lastUpTime.remove(pointerId)
                }
            } else if (kind == EventKind.UP) {
                lastUpTime[pointerId] = sendAt
            }
        }
        lastEmitTime = sendAt
        return (sendAt - nowMs).coerceAtLeast(0L)
    }

    companion object {
        /**
         * 两条注入事件的最小间隔。
         *
         * 4ms ≈ 250Hz，覆盖主流 120–240Hz 触摸面板的上报周期。设成 0 会让事件簇
         * 直接暴露；设得更大则开始影响跟手性，因为游标位移只能按这个频率投递。
         */
        const val MIN_EVENT_GAP_MS = 4L
    }
}