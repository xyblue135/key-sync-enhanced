package com.devoid.keysync.domain.injection

import android.view.InputDevice
import android.view.MotionEvent

/** 输入设备的一个只读快照，便于把选择逻辑做成纯函数并单测。 */
data class DeviceSnapshot(
    val id: Int,
    val sources: Int,
    val isVirtual: Boolean,
    val name: String = "",
)

/**
 * 触摸屏设备身份解析。
 *
 * 注入事件目前把 `deviceId` 填成 0：一个真实触摸事件必然对应一个存在的
 * `InputDevice`，而 `InputDevice.getDevice(0)` 返回 null。引擎侧只要
 * `getDeviceId()`/`getDevice()` 对比一次就能把这类事件分离出来。
 *
 * 应用进程可以无权限枚举输入设备（[InputDevice.getDeviceIds]），因此可以把真实
 * 触摸屏的 id 填进 `MotionEvent.obtain` 的 deviceId 槽位，让 device 与 source
 * 的对应关系重新成立。选择规则做成纯函数，见 [selectTouchscreen]。
 */
object TouchDeviceResolver {

    @Volatile
    private var cachedId: Int = Int.MIN_VALUE

    fun reset() {
        cachedId = Int.MIN_VALUE
    }

    /** 当前应写入注入事件的 deviceId；解析失败时为 0（保持旧行为）。 */
    fun touchscreenDeviceId(): Int {
        val cached = cachedId
        if (cached != Int.MIN_VALUE) return cached
        val resolved = runCatching {
            val snapshots = InputDevice.getDeviceIds().toList().mapNotNull { id ->
                val device = InputDevice.getDevice(id) ?: return@mapNotNull null
                DeviceSnapshot(
                    id = device.id,
                    sources = device.sources,
                    isVirtual = device.isVirtual,
                    name = device.name.orEmpty(),
                )
            }
            selectTouchscreen(snapshots)
        }.getOrDefault(0)
        cachedId = resolved
        return resolved
    }

    /** 候选项：真实触摸屏的 id；解析失败返回 -1。 */
    fun touchscreenDeviceIdOrNull(): Int? {
        val id = touchscreenDeviceId()
        return if (id == 0) null else id
    }

    /**
     * 真实触摸面板的能力画像。
     *
     * 用解析出的触摸屏设备的 `MotionRange` 判断它是否上报压力与接触尺寸。
     * 拿不到设备时返回 [TouchPanelProfile.MINIMAL]——多数面板都属于这一类，
     * 且这个默认值不会在"全常量字段"里制造额外的变化项。
     */
    fun panelProfile(): TouchPanelProfile {
        val id = touchscreenDeviceIdOrNull() ?: return TouchPanelProfile.MINIMAL
        return runCatching {
            val device = InputDevice.getDevice(id) ?: return TouchPanelProfile.MINIMAL
            val touchRanges = device.getMotionRanges()
                .filter { (it.source and InputDevice.SOURCE_TOUCHSCREEN) != 0 }
            TouchPanelProfile.of(
                isTouchSource = (device.sources and InputDevice.SOURCE_TOUCHSCREEN) != 0,
                hasPressureAxis = touchRanges.any { it.axis == MotionEvent.AXIS_PRESSURE },
                hasTouchMajorAxis = touchRanges.any { it.axis == MotionEvent.AXIS_TOUCH_MAJOR },
            )
        }.getOrDefault(TouchPanelProfile.MINIMAL)
    }

    /** 供探针展示：能否用该 id 拿到真实设备对象。 */
    fun describe(id: Int): String = runCatching {
        val device = InputDevice.getDevice(id)
        if (device == null) "deviceId=$id 无对应 InputDevice"
        else "deviceId=$id name=${device.name} sources=0x${device.sources.toString(16)} virtual=${device.isVirtual}"
    }.getOrElse { "deviceId=$id 解析失败: ${it.message}" }

    /**
     * 选择规则：
     * 1. 优先真实的（非 virtual）触摸屏设备；
     * 2. 其次任何声明了 TOUCHSCREEN 源的设备；
     * 3. 都没有时返回 0，让上游退回旧行为而不是抛错。
     */
    fun selectTouchscreen(devices: List<DeviceSnapshot>): Int {
        val touchscreens = devices.filter { (it.sources and InputDevice.SOURCE_TOUCHSCREEN) != 0 }
        touchscreens.firstOrNull { !it.isVirtual }?.let { return it.id }
        return touchscreens.firstOrNull()?.id ?: 0
    }
}