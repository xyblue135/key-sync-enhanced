package com.devoid.keysync.domain

import android.os.SystemClock
import android.util.SparseIntArray
import android.view.InputDevice
import android.view.MotionEvent
import androidx.compose.ui.geometry.Offset
import com.devoid.keysync.domain.injection.ContactDrift
import com.devoid.keysync.domain.injection.ContactSample
import com.devoid.keysync.domain.injection.TouchClock
import com.devoid.keysync.domain.injection.TouchDeviceResolver
import com.devoid.keysync.domain.injection.TouchStamp
import com.devoid.keysync.model.EventManager

/**
 * Tracks the synthetic touch pointers that are currently "on screen" and builds
 * the [MotionEvent]s that get pushed into the input manager.
 *
 * Multi-touch correctness depends on three rules that the previous version
 * broke:
 *
 * 1. **A gesture shares one downTime.** Every event minted while at least one
 *    pointer is down must report the downTime of the *first* pointer that went
 *    down. Re-stamping downTime on every event makes each event look like the
 *    start of a brand new gesture, so the receiving app tears the fingers apart
 *    and only ever honours one of them.
 * 2. **A pointer that is already down must not be re-declared.** Sending a
 *    second DOWN for an existing pointer produces an ACTION_POINTER_* index that
 *    no longer matches the pointer set and Android throws the event away.
 * 3. **Contact geometry must be non-zero.** A real touchscreen always reports
 *    touchMajor/touchMinor; leaving them at 0 makes some engines drop the point.
 */
class EventManagerImpl(
    private val touchClock: TouchClock = TouchClock(),
    private val driftFactory: () -> ContactDrift = {
        ContactDrift(profile = TouchDeviceResolver.panelProfile())
    },
    private val deviceIdProvider: () -> Int = { TouchDeviceResolver.touchscreenDeviceId() },
) : EventManager {
    private val maxPointers = 16 // practical multi-touch ceiling; avoids rejecting common key combinations
    private val pointerIndexMap = SparseIntArray(maxPointers)
    private var activePointerCount = 0
    private val logicalIds = IntArray(maxPointers)
    private val physicalIds = PointerSlots(maxPointers)

    /** downTime shared by every event of the current gesture. 0 == no gesture. */
    private var gestureDownTime = 0L

    private val propsArray = Array(maxPointers) { MotionEvent.PointerProperties() }
    private val coordsArray = Array(maxPointers) { MotionEvent.PointerCoords() }

    /**
     * 上一帧各触点的坐标，只用于给 ACTION_MOVE 补历史采样点（见
     * [appendHistoricalSamples]）。真实触摸屏每个上报帧都会带 1–3 个中间采样，
     * 只发一个干净落点的 MOVE 是合成事件里最稳定的特征之一。
     */
    private val prevX = FloatArray(maxPointers)
    private val prevY = FloatArray(maxPointers)
    private var lastHistoryTime = 0L
    /** 上一个事件的时间戳；历史采样只在本帧区间 [上一事件, 当前事件] 内插值。 */
    private var lastEventTime = 0L

    /**
     * 每个触点独立的几何漂移状态。
     *
     * 旧实现在整个 EventManager 上只放了一个 [ContactDrift]，多指同时按下时所有
     * 触点的压力、接触面积、接触直径都会同步变化——真实多指是各自独立的手指，
     * 这类完全相关的序列不需要任何模型就能识别。
     */
    private val contactDrifts = Array(maxPointers) { driftFactory() }

    /**
     * 拟人化开关：按下的那一刻给触点压力与接触面积取一组随机值。
     * 真实手指每次按压都不同，固定 1.0f 是最容易被一眼看出的特征。
     */
    @Volatile
    private var humanizeContact = false

    override fun setHumanizeContact(enabled: Boolean) {
        humanizeContact = enabled
    }

    private companion object {
        /** Android rejects pointer ids outside this range when building an event. */
        const val MAX_POINTER_ID = 31
        /** Contact size reported for synthetic fingers, in pixels. */
        const val CONTACT_SIZE_PX = 24f

        /**
         * 是否为 MOVE 补历史采样点。真实触摸屏每个上报帧携带 1–3 个中间采样，
         * `getHistoricalSize()` 恒为 0 的事件集合在统计上一眼可分。
         */
        const val SYNTHETIC_HISTORY_ENABLED = true
        /** 历史采样点的最小间隔（对应 125–250Hz 的面板上报周期）。 */
        const val HISTORY_STEP_MS = 4L
        /** 单帧最多补几个历史点；超过 3 个会让引擎的历史缓冲变重。 */
        const val HISTORY_MAX_POINTS = 3
        /** 距上一个事件不足该间隔时不补点，避免时间戳挤在一起。 */
        const val HISTORY_MIN_SPAN_MS = 6L
    }

    override suspend fun addPointer(id: Int, x: Float, y: Float): Int {
        var index = pointerIndexMap[id, -1]
        if (index != -1) {//existing event
            coordsArray[index].also { coords ->
                coords.x = x
                coords.y = y
            }
            return -2
        }
        val physicalId = physicalIds.acquire(id) ?: return -1
        index = activePointerCount
        logicalIds[index] = id
        pointerIndexMap.put(id, index)

        // The first pointer of a gesture fixes the downTime for everything that
        // follows until the last finger lifts. TouchClock 同时反推采集延迟，
        // 让 eventTime 落后于注入时刻 6–25ms，而不是等于注入瞬间。
        if (gestureDownTime == 0L) {
            gestureDownTime = touchClock.startGesture(SystemClock.uptimeMillis())
            lastHistoryTime = gestureDownTime
            lastEventTime = gestureDownTime
        }

        // Initialize
        propsArray[index].also { props ->
            props.id = physicalId
            props.toolType = MotionEvent.TOOL_TYPE_FINGER
        }

        coordsArray[index].also { coords ->
            coords.x = x
            coords.y = y
            if (humanizeContact) {
                applyContact(coords, contactDrifts[index].onDown(CONTACT_SIZE_PX))
            } else {
                // 拟人化关闭时也必须贴合真实面板：未上报的轴用系统合成值，
                // 不能回到"压力 1.0 + 24px 接触面积"这组真实设备上不存在的组合。
                applyContact(coords, contactDrifts[index].panelDefault(CONTACT_SIZE_PX))
            }
            coords.orientation = 0f
        }

        activePointerCount++
        return index
    }

    override suspend fun updatePointer(id: Int, x: Float, y: Float): Boolean {
        val index = pointerIndexMap[id, -1]
        if (index == -1) return false

        coordsArray[index].also { coords ->
            coords.x = x
            coords.y = y
            // 按压期间的压力/接触面积持续微动，而不是 DOWN 之后整段恒定。
            if (humanizeContact) applyContact(coords, contactDrifts[index].onMove())
        }
        return true
    }

    override suspend fun removePointer(id: Int): Int {
        val removedIndex = pointerIndexMap[id, -1]
        if (removedIndex == -1) return -1
        for (i in removedIndex until activePointerCount - 1) {
            // Copy next pointer
            propsArray[i].copyFrom(propsArray[i + 1])
            coordsArray[i].copyFrom(coordsArray[i + 1])
            // prevX/prevY 必须跟着一起前移：它们存的是"上一帧第 i 个 slot 的坐标"，
            // 给 MOVE 补历史采样点时用来插值。只前移 props/coords 会让历史点从
            // **另一个触点**的位置插值过来——快速连按两个相距很远的按钮时，
            // 轨迹上就会出现一条跨越屏幕的连线。
            prevX[i] = prevX[i + 1]
            prevY[i] = prevY[i + 1]

            logicalIds[i] = logicalIds[i + 1]
            val nextId = logicalIds[i]
            pointerIndexMap.put(nextId, i)
        }
        pointerIndexMap.delete(id)
        physicalIds.release(id)
        activePointerCount--
        if (activePointerCount == 0) {
            gestureDownTime = 0L
            lastHistoryTime = 0L
            lastEventTime = 0L
            touchClock.endGesture()
        }
        return removedIndex
    }

    override suspend fun createMotionEvent(action: Int): MotionEvent? {
        if (activePointerCount <= 0)
            return null
        // Pass the fixed-size buffers directly instead of sliceArray: obtain()
        // copies exactly `pointerCount` elements via Arrays.copyOf, so handing
        // it the maxPointers-sized arrays is equivalent but avoids two fresh
        // allocations on every MOVE event of a mouse-aim gesture (GC churn on
        // the hottest injection path).
        val sanitized = sanitizeAction(action)
        val previousEventTime = lastEventTime
        val stamp = touchClock.stamp(SystemClock.uptimeMillis())
        val event = MotionEvent.obtain(
            stamp.downTimeMs,
            stamp.eventTimeMs,
            sanitized,
            activePointerCount,
            propsArray,
            coordsArray,
            0,
            0,
            1f,
            1f,
            // 真实触摸屏的 deviceId，而不是 0：device 与 source 的对应关系
            // 重新成立，getDevice() 不再返回 null。
            deviceIdProvider(),
            0,
            InputDevice.SOURCE_TOUCHSCREEN,
            0
        )
        if ((sanitized and MotionEvent.ACTION_MASK) == MotionEvent.ACTION_MOVE) {
            appendHistoricalSamples(event, stamp, previousEventTime)
        }
        lastEventTime = stamp.eventTimeMs
        rememberPositions()
        return event
    }

    /**
     * 给 MOVE 事件补历史上报点。
     *
     * 真实触摸面板按 4–8ms 的周期上报，一帧里通常携带 1–3 个中间采样，输入系统
     * 把它们打包成同一个 MotionEvent 的 historical samples。合成事件如果每帧只有
     * 一个落点、`getHistoricalSize()` 恒为 0，就是一条不需要任何模型就能读出来的
     * 特征。这里把上一帧到当前帧之间的位移线性拆成 1–3 个中间点，时间戳按上报周期
     * 倒推，保证落在 (downTime, eventTime) 内且严格递增。
     */
    private fun appendHistoricalSamples(event: MotionEvent, stamp: TouchStamp, previousEventTime: Long) {
        if (!SYNTHETIC_HISTORY_ENABLED || activePointerCount <= 0) return
        val frameStart = maxOf(previousEventTime, stamp.downTimeMs)
        val frameSpan = stamp.eventTimeMs - frameStart
        // 一帧不到一个上报周期时不补点，否则时间戳会挤在同一毫秒里。
        if (frameSpan < HISTORY_MIN_SPAN_MS) return
        val floor = maxOf(frameStart, lastHistoryTime)
        val times = ArrayList<Long>(HISTORY_MAX_POINTS)
        var cursor = stamp.eventTimeMs - HISTORY_STEP_MS
        while (cursor > floor && times.size < HISTORY_MAX_POINTS) {
            times.add(cursor)
            cursor -= HISTORY_STEP_MS
        }
        if (times.isEmpty()) return
        times.reverse()
        val coords = Array(activePointerCount) { MotionEvent.PointerCoords() }
        for (time in times) {
            // 本帧内的相对位置：上一帧落点 → 当前落点的线性插值。
            val fraction = ((time - frameStart).toFloat() / frameSpan.toFloat()).coerceIn(0f, 1f)
            for (i in 0 until activePointerCount) {
                coords[i].copyFrom(coordsArray[i])
                coords[i].x = prevX[i] + (coordsArray[i].x - prevX[i]) * fraction
                coords[i].y = prevY[i] + (coordsArray[i].y - prevY[i]) * fraction
            }
            event.addBatch(time, coords, 0)
        }
        lastHistoryTime = times.last()
    }

    private fun rememberPositions() {
        for (i in 0 until activePointerCount) {
            prevX[i] = coordsArray[i].x
            prevY[i] = coordsArray[i].y
        }
    }

    private fun applyContact(coords: MotionEvent.PointerCoords, sample: ContactSample) {
        coords.pressure = sample.pressure
        coords.size = sample.size
        coords.touchMajor = sample.touchMajor
        coords.touchMinor = sample.touchMinor
        coords.toolMajor = sample.toolMajor
        coords.toolMinor = sample.toolMinor
    }

    /**
     * ACTION_POINTER_DOWN / ACTION_POINTER_UP encode the affected pointer as an
     * index into the pointer array. If that index ever falls outside the set we
     * are about to send, Android discards the whole event — which silently kills
     * the remaining fingers too. Degrade to a plain MOVE rather than dropping
     * the gesture.
     */
    private fun sanitizeAction(action: Int): Int {
        val masked = action and MotionEvent.ACTION_MASK
        if (masked != MotionEvent.ACTION_POINTER_DOWN && masked != MotionEvent.ACTION_POINTER_UP)
            return action
        val index = (action and MotionEvent.ACTION_POINTER_INDEX_MASK) shr
            MotionEvent.ACTION_POINTER_INDEX_SHIFT
        return if (index in 0 until activePointerCount) action else MotionEvent.ACTION_MOVE
    }

    override suspend fun offsetPointer(id: Int, offset: Offset): Boolean {
        val index = pointerIndexMap[id, -1]
        if (index == -1) return false

        coordsArray[index].also { coords ->
            coords.x += offset.x
            coords.y += offset.y
            if (humanizeContact) applyContact(coords, contactDrifts[index].onMove())
        }
        return true
    }

    override suspend fun getPointerAction(
        pointerId: Int,
        isUp: Boolean
    ): Int {//make sure to add pointer first
        val index = pointerIndexMap[pointerId, -1]
        if (index == -1) return -1
        return if (activePointerCount <= 1) {
            if (isUp) MotionEvent.ACTION_UP else MotionEvent.ACTION_DOWN
        } else {
            val action =
                if (isUp) MotionEvent.ACTION_POINTER_UP else MotionEvent.ACTION_POINTER_DOWN
            (index shl MotionEvent.ACTION_POINTER_INDEX_SHIFT) or action
        }
    }

    override suspend fun getPointerLocation(pointerId: Int): Offset? {
        val index = pointerIndexMap[pointerId, -1]
        return if (index == -1) null else {
            val coords = coordsArray[index]
            Offset(coords.x, coords.y)
        }
    }

    override suspend fun clear(): Boolean {
        if (pointerIndexMap.size() == 0)
            return false
        pointerIndexMap.clear()
        physicalIds.clear()
        activePointerCount = 0
        gestureDownTime = 0L
        lastHistoryTime = 0L
        lastEventTime = 0L
        touchClock.endGesture()
        return true
    }
}
