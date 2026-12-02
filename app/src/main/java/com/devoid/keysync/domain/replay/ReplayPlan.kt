package com.devoid.keysync.domain.replay

import com.devoid.keysync.domain.TrajectoryRecording
import kotlin.math.max

/** 回放事件类型：按下 / 移动 / 抬起。 */
enum class ReplayEventKind { DOWN, MOVE, UP }

/** 回放时间轴上的一个动作，[atMs] 相对录制开始。 */
data class ReplayEvent(
    val atMs: Long,
    val pointerId: Int,
    val kind: ReplayEventKind,
    val x: Float,
    val y: Float,
)

/**
 * 把录制里按触点分组的轨迹重排成一条统一时间轴。
 *
 * 录制器为了省内存按「时间 + 距离」抽稀，但两个触点的采样仍会各自独立。
 * 回放前做两步：
 * 1. 按触点把样本抽到 [frameMs] 一帧（默认 16ms，约 60Hz），避免把 1000Hz
 *    鼠标录出来的 1.5 万个点原样灌进注入队列；
 * 2. 所有触点的 DOWN/MOVE/UP 合并排序，回放时按时间顺序逐条执行。
 *
 * UP 一定在最后一个 MOVE 之后补发；录制结束时仍按住的触点按 [maxDurationMs] 收尾。
 */
object ReplayPlan {

    fun build(
        recording: TrajectoryRecording,
        frameMs: Long = 16L,
        maxEvents: Int = 30_000,
    ): List<ReplayEvent> {
        val step = frameMs.coerceAtLeast(4L)
        val endMs = recording.durationMs
        val events = ArrayList<ReplayEvent>()

        recording.tracks.forEach { track ->
            val samples = track.samples
            if (samples.isEmpty()) return@forEach

            val downAt = track.downTimeMs.coerceAtLeast(0L)
            events += ReplayEvent(downAt, track.pointerId, ReplayEventKind.DOWN, samples.first().x, samples.first().y)

            var lastEmit = downAt
            var lastIndex = 0
            for (i in 1 until samples.size) {
                val sample = samples[i]
                if (sample.timeMs - lastEmit >= step) {
                    events += ReplayEvent(sample.timeMs, track.pointerId, ReplayEventKind.MOVE, sample.x, sample.y)
                    lastEmit = sample.timeMs
                    lastIndex = i
                }
            }
            // 把抬起前的最后一个位置补上，否则快速甩枪的末段会被截掉。
            if (lastIndex != samples.lastIndex) {
                val last = samples.last()
                events += ReplayEvent(last.timeMs, track.pointerId, ReplayEventKind.MOVE, last.x, last.y)
            }

            val upAt = (track.upTimeMs ?: endMs)
                .coerceAtLeast(samples.last().timeMs)
                .coerceIn(downAt, max(downAt, endMs).coerceAtLeast(samples.last().timeMs))
            events += ReplayEvent(upAt, track.pointerId, ReplayEventKind.UP, samples.last().x, samples.last().y)
        }

        return events
            .sortedBy { it.atMs }
            .take(maxEvents)
    }
}
