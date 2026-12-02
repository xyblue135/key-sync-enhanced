package com.devoid.keysync.domain.replay

import com.devoid.keysync.domain.TrajectoryPointSample
import com.devoid.keysync.domain.TrajectoryPointerTrack
import com.devoid.keysync.domain.TrajectoryRecording
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReplayPlanTest {

    private fun recording(
        durationMs: Long,
        tracks: List<TrajectoryPointerTrack>,
    ) = TrajectoryRecording(
        durationMs = durationMs,
        viewportWidth = 1200f,
        viewportHeight = 2608f,
        tracks = tracks,
        keys = emptyList(),
    )

    private fun track(
        id: Int,
        down: Long,
        up: Long?,
        points: List<Triple<Long, Float, Float>>,
    ) = TrajectoryPointerTrack(
        pointerId = id,
        downTimeMs = down,
        upTimeMs = up,
        samples = points.map { TrajectoryPointSample(it.first, it.second, it.third) },
    )

    @Test
    fun emitsDownMovesAndUpInOrder() {
        val plan = ReplayPlan.build(
            recording(
                100L,
                listOf(
                    track(
                        1, 0, 40,
                        listOf(
                            Triple(0L, 100f, 100f),
                            Triple(10L, 110f, 100f),
                            Triple(20L, 120f, 100f),
                            Triple(30L, 130f, 100f),
                        ),
                    )
                ),
            ),
            frameMs = 16L,
        )
        assertEquals(
            listOf(0L, 20L, 30L, 40L),
            plan.map { it.atMs },
        )
        assertEquals(
            listOf(
                ReplayEventKind.DOWN,
                ReplayEventKind.MOVE,
                ReplayEventKind.MOVE,
                ReplayEventKind.UP,
            ),
            plan.map { it.kind },
        )
        assertEquals(130f, plan.last().x, 0.01f)
    }

    @Test
    fun sortsMultiplePointersByTime() {
        val plan = ReplayPlan.build(
            recording(
                100L,
                listOf(
                    track(1, 0, 20, listOf(Triple(0L, 10f, 10f), Triple(20L, 20f, 20f))),
                    track(2, 5, 30, listOf(Triple(5L, 30f, 30f), Triple(30L, 40f, 40f))),
                ),
            ),
            frameMs = 16L,
        )
        assertTrue(plan.zipWithNext().all { (a, b) -> a.atMs <= b.atMs })
        assertEquals(ReplayEventKind.DOWN, plan.first().kind)
    }

    @Test
    fun openTrackIsClosedAtRecordingEnd() {
        val plan = ReplayPlan.build(
            recording(
                500L,
                listOf(track(3, 0, null, listOf(Triple(0L, 5f, 5f)))),
            ),
            frameMs = 16L,
        )
        assertEquals(ReplayEventKind.UP, plan.last().kind)
        assertEquals(500L, plan.last().atMs)
    }

    @Test
    fun trackWithoutSamplesIsIgnored() {
        val plan = ReplayPlan.build(
            recording(100L, listOf(track(4, 0, 50, emptyList()))),
        )
        assertTrue(plan.isEmpty())
    }

    @Test
    fun downsampleCutsRedundantSamples() {
        val dense = (0 until 1000).map { Triple(it * 1L, it.toFloat(), 0f) }
        val plan = ReplayPlan.build(
            recording(1000L, listOf(track(5, 0, 1000, dense))),
            frameMs = 16L,
        )
        assertTrue("events=${plan.size}", plan.size < 200)
        assertTrue(plan.count { it.kind == ReplayEventKind.MOVE } >= 50)
    }

    @Test
    fun eventCountIsCapped() {
        val dense = (0 until 5000).map { Triple(it * 1L, it.toFloat(), 0f) }
        val plan = ReplayPlan.build(
            recording(5000L, listOf(track(6, 0, 5000, dense))),
            frameMs = 4L,
            maxEvents = 100,
        )
        assertEquals(100, plan.size)
    }
}
