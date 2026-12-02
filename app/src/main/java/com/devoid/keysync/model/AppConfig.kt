package com.devoid.keysync.model

import kotlinx.serialization.Serializable

@Serializable
data class AppConfig(
    val buttonScale: Float,
    val deleteDataOnRemove: Boolean = Default.deleteDataOnRemove,
    val cancellableTouchMode: TouchMode = Default.cancellableTouchMode,
    val normalBtnTouchMode: TouchMode = Default.normalBtnTouchMode,
    // 鼠标指针灵敏度（0.1..1.0），随预设保存：切换预设时自动应用。
    val pointerSensitivity: Float = Default.pointerSensitivity,
    /**
     * 垂直方向灵敏度系数（相对水平），随预设保存。
     *
     * 手游的纵向视角行程通常远小于横向（俯仰角被限制在 ±60° 左右），同一个
     * 灵敏度作用在两轴上时，纵向会显得「一抬就甩过头」。默认 0.2 = 纵向只有
     * 横向的五分之一，水平保持原样。
     */
    val aimVerticalScale: Float = Default.aimVerticalScale,
) {
    companion object {
        val Default = AppConfig(
            buttonScale = 1f,
            deleteDataOnRemove = false,
            cancellableTouchMode = TouchMode.TAP,
            normalBtnTouchMode = TouchMode.TAP,
            pointerSensitivity = 0.5f,
            aimVerticalScale = 0.2f,
        )
    }
}
