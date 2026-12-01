package com.devoid.keysync.domain.injection

import android.view.InputDevice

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
     * **实测结论（Redmi M098FE / fts_ts / Android 17）**：不能用
     * `InputDevice.getMotionRanges()` 判断面板是否上报压力/尺寸。InputReader 会给
     * 触摸源补上 AXIS_PRESSURE / AXIS_TOUCH_MAJOR 的默认范围，即使设备从头到尾
     * 一个值都不发——`getevent` 里只有 POSITION_X/Y，运行期却能看到完整范围。
     *
     * 真机对照数据：
     * - 真实手指 174 条事件：`pressure=1.00 / size=0.00 / touchMajor=0.0`（常量）
     * - 按 MotionRange 判定为 FULL 后注入：`0.82–1.00 / 0.90–0.99 / 22–28`（漂移）
     *
     * 因此默认按 [TouchPanelProfile.MINIMAL] 输出系统合成值。只有在确认目标面板
     * 真的会上报这些轴时，才应该调用带参构造传入 [TouchPanelProfile.FULL]。
     */
    fun panelProfile(): TouchPanelProfile = TouchPanelProfile.MINIMAL

    /** 真实触摸屏的设备名；取不到时返回空串。用于让虚拟设备同名混同。 */
    fun touchscreenName(): String {
        val id = touchscreenDeviceIdOrNull() ?: return ""
        return runCatching { InputDevice.getDevice(id)?.name.orEmpty() }.getOrDefault("")
    }

    /** 供探针展示：面板声明的轴（仅用于排查，不能作为"是否上报"的依据）。 */
    fun describePanelAxes(): String {
        val id = touchscreenDeviceIdOrNull() ?: return "无触摸屏设备"
        return runCatching {
            val device = InputDevice.getDevice(id) ?: return "无对应设备"
            val touchRanges = device.getMotionRanges()
                .filter { (it.source and InputDevice.SOURCE_TOUCHSCREEN) != 0 }
            val axes = touchRanges.joinToString(",") { it.axis.toString() }
            "声明轴=[$axes]（含系统补的默认范围，不代表真的上报）"
        }.getOrDefault("读取失败")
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