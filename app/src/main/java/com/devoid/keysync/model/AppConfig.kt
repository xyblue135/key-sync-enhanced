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
     * 唤出光标后的鼠标移动倍率（0.5..3.0），随预设保存。
     *
     * 和 [pointerSensitivity] 分开：射击模式追求跟手，用 0.3x..3x 映射；
     * 唤出光标后是桌面式定位，1:1 往往偏慢，单独给一个倍率。
     */
    val cursorSensitivity: Float = Default.cursorSensitivity,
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
            cursorSensitivity = 1.5f,
            aimVerticalScale = 0.2f,
        )
    }
}
