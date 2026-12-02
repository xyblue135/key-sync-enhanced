package com.devoid.keysync.domain.injection

/**
 * 注入上报节奏。
 *
 * ## 为什么要跟显示刷新率而不是拍一个固定值
 *
 * 触摸上报率由触摸 IC（TDDI 屏常常与显示驱动同源）决定，现代手机基本是
 * 「与刷新率同频」：120Hz 屏 → 约 120 次/秒的触摸采样。本机实测
 * `fts_ts` 的真实手指事件间隔中位 6ms、集中在 4–8ms，和 120Hz 吻合。
 *
 * 我们的注入是内核侧写 `/dev/uinput`，**频率完全由自己决定**，与面板无关——
 * 一旦这个频率和当前刷新率对不上（例如屏幕 120Hz 而我们每 16ms 才发一点），
 * 轨迹在时间轴上的采样密度就和真机不一致，这是不需要任何模型就能读出来的差异。
 *
 * ## 为什么跟显示刷新率、不跟游戏帧率
 *
 * 游戏内「高刷模式 / 锁 60 帧」改的是**渲染帧率**，不一定改变 display mode。
 * 只有当游戏通过 `Surface.setFrameRate` 真的让系统切换 display mode 时，
 * `Display.getRefreshRate()` 才会变——那时跟随它即可自动覆盖。
 */
object InputCadence {

    /** 自动模式的兜底刷新率（取不到 display 时用）。 */
    const val FALLBACK_HZ = 120f

    /** 低于这个刷新率按这个算：再低就没有采样价值了。 */
    const val MIN_HZ = 60

    /**
     * 上限。再高对触控没有意义（真实面板最高 240Hz 左右），
     * 而且会把注入线程压满。
     */
    const val MAX_HZ = 240

    /**
     * 面板上报周期与 display 刷新率的关系。
     *
     * 多数 TDDI 屏是 1:1；少数面板是 2 倍（240Hz 触摸 + 120Hz 显示）。
     * 这里保持 1:1，因为实测本机真实手指间隔与 120Hz 一致。
     */
    fun resolveHz(displayHz: Float, overrideHz: Int): Int {
        val base = if (overrideHz > 0) overrideHz.toFloat() else displayHz
        val hz = if (base.isFinite() && base > 1f) base else FALLBACK_HZ
        return hz.toInt().coerceIn(MIN_HZ, MAX_HZ)
    }

    /**
     * 一条采样之间应间隔的毫秒数（向下取整到整毫秒）。
     *
     * 向下取整而不是四舍五入：宁可略快一点，也不要让采样密度低于面板。
     * 结果至少 4ms（与 [InjectionPacer.MIN_EVENT_GAP_MS] 对齐）。
     */
    fun stepMs(hz: Int): Long {
        val safe = hz.coerceIn(MIN_HZ, MAX_HZ)
        val ms = (1000.0 / safe).toLong()
        return ms.coerceAtLeast(InjectionPacer.MIN_EVENT_GAP_MS)
    }
}
