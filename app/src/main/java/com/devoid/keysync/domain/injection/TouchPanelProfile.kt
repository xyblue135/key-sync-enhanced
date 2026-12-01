package com.devoid.keysync.domain.injection

/**
 * 真实触摸面板的能力画像。
 *
 * 这一层是实测驱动的：多数 Android 面板只下发 `ABS_MT_POSITION_X/Y` 与
 * `ABS_MT_TRACKING_ID`，不下发 `ABS_MT_PRESSURE`，`ABS_MT_TOUCH_MAJOR` 即使声明了
 * 也很可能整段手势一个值都不发。此时系统给应用合成出来的 `PointerCoords` 是：
 *
 * - `pressure` 由 `BTN_TOUCH` 状态推导，恒为 1.0（按下）或 0（抬起）
 * - `size`、`touchMajor`、`touchMinor` 恒为 0
 *
 * 所以「注入一个随机漂移的压力」在真实设备上不是更自然，而是**唯一一个会变的值**。
 * 4.0 最初的做法（每次按压采样随机压力/面积）在这类面板上反而制造了最显眼的差异。
 *
 * 本类保持纯 Kotlin、不引用 Android 类型，轴探测放在 [TouchDeviceResolver]，
 * 便于用单元测试固定判定规则。
 */
data class TouchPanelProfile(
    /** 面板是否上报压力；false 时注入恒为 1.0。 */
    val reportsPressure: Boolean,
    /** 面板是否上报接触尺寸（size / touchMajor / touchMinor）；false 时注入恒为 0。 */
    val reportsSize: Boolean,
) {
    companion object {
        /** 完全不报几何信息的面板：绝大多数手机触摸屏属于这一类。 */
        val MINIMAL = TouchPanelProfile(reportsPressure = false, reportsSize = false)

        /** 同时上报压力与尺寸的面板（外接数位板、部分平板）。 */
        val FULL = TouchPanelProfile(reportsPressure = true, reportsSize = true)

        /**
         * 判定规则。
         *
         * 只按触摸源声明的轴判断：声明了才认为面板会报。声明了但实际不发的轴
         * 无法在运行期区分，这种情况按「会报」处理——宁可保留系统默认，也不要
         * 在声明过的轴上凭空造值。
         */
        fun of(isTouchSource: Boolean, hasPressureAxis: Boolean, hasTouchMajorAxis: Boolean): TouchPanelProfile {
            if (!isTouchSource) return MINIMAL
            return TouchPanelProfile(
                reportsPressure = hasPressureAxis,
                reportsSize = hasTouchMajorAxis,
            )
        }
    }
}