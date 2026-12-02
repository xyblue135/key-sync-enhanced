package com.devoid.keysync.data.local

import com.devoid.keysync.domain.TrajectoryItemSnapshot
import com.devoid.keysync.domain.TrajectoryPointSample
import com.devoid.keysync.domain.TrajectoryPointerTrack
import com.devoid.keysync.domain.TrajectoryRecording
import com.devoid.keysync.model.ReplayEntry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ReplayStoreTest {

    @get:Rule
    val temp = TemporaryFolder()

    private fun entry(id: String, createdAt: Long, durationMs: Long = 1000L) = ReplayEntry(
        id = id,
        name = "录制 $id",
        createdAt = createdAt,
        presetName = "预设 A",
        recording = TrajectoryRecording(
            durationMs = durationMs,
            viewportWidth = 1200f,
            viewportHeight = 2608f,
            tracks = listOf(
                TrajectoryPointerTrack(
                    pointerId = 1,
                    downTimeMs = 0L,
                    upTimeMs = 100L,
                    samples = listOf(TrajectoryPointSample(0L, 10f, 20f)),
                )
            ),
            keys = emptyList(),
        ),
        items = listOf(
            TrajectoryItemSnapshot(
                kind = com.devoid.keysync.domain.TrajectoryItemKind.BUTTON,
                label = "FIRE",
                centerX = 100f,
                centerY = 200f,
                radiusX = 30f,
                radiusY = 30f,
            )
        ),
    )

    @Test
    fun saveAndListRoundTrip() = runBlocking {
        val store = ReplayStore(temp.root)
        store.save(entry("a", 100L))
        store.save(entry("b", 200L))

        val list = store.list()
        assertEquals(listOf("b", "a"), list.map { it.id })
        assertEquals(1, list.first().pointerCount)
        assertTrue(list.first().bytes > 0)
    }

    @Test
    fun loadReturnsFullRecording() = runBlocking {
        val store = ReplayStore(temp.root)
        store.save(entry("a", 100L))

        val loaded = store.load("a")
        assertNotNull(loaded)
        assertEquals("预设 A", loaded!!.presetName)
        assertEquals(1, loaded.recording.tracks.size)
        assertEquals(1, loaded.items.size)
    }

    @Test
    fun deleteRemovesEntry() = runBlocking {
        val store = ReplayStore(temp.root)
        store.save(entry("a", 100L))
        store.delete("a")

        assertNull(store.load("a"))
        assertTrue(store.list().isEmpty())
    }

    @Test
    fun keepsOnlyNewestEntries() = runBlocking {
        val store = ReplayStore(temp.root)
        repeat(ReplayStore.MAX_ENTRIES + 3) { index ->
            store.save(entry("id$index", createdAt = index.toLong()))
        }
        val list = store.list()
        assertEquals(ReplayStore.MAX_ENTRIES, list.size)
        assertEquals("id${ReplayStore.MAX_ENTRIES + 2}", list.first().id)
        assertNull(store.load("id0"))
    }
}
