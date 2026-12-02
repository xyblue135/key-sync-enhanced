package com.devoid.keysync.model

import com.devoid.keysync.domain.TrajectoryItemSnapshot
import com.devoid.keysync.domain.TrajectoryRecording
import kotlinx.serialization.Serializable

/**
 * 回放库里的一条录制。
 *
 * 除了触点/按键轨迹，还保存了录制结束那一刻的按钮布局与预设名，
 * 因为回放的是**绝对屏幕坐标**，换了布局或分辨率坐标就对不上。
 */
@Serializable
data class ReplayEntry(
    val id: String,
    val name: String,
    val createdAt: Long,
    val presetName: String,
    val recording: TrajectoryRecording,
    val items: List<TrajectoryItemSnapshot>,
)

/** 列表页用的轻量元数据，单独存 index.json，避免每次进页面都反序列化全部轨迹。 */
@Serializable
data class ReplayEntryMeta(
    val id: String,
    val name: String,
    val createdAt: Long,
    val presetName: String,
    val durationMs: Long,
    val viewportWidth: Float,
    val viewportHeight: Float,
    val pointerCount: Int,
    val keyCount: Int,
    val bytes: Long,
) {
    companion object {
        fun from(entry: ReplayEntry, bytes: Long): ReplayEntryMeta = ReplayEntryMeta(
            id = entry.id,
            name = entry.name,
            createdAt = entry.createdAt,
            presetName = entry.presetName,
            durationMs = entry.recording.durationMs,
            viewportWidth = entry.recording.viewportWidth,
            viewportHeight = entry.recording.viewportHeight,
            pointerCount = entry.recording.tracks.size,
            keyCount = entry.recording.keys.size,
            bytes = bytes,
        )
    }
}
