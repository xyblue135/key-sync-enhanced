package com.devoid.keysync.domain

/**
 * 疾跑闸门：只阻止「纯后退 S」。
 *
 * 旧实现用 cancelled 闩锁：只要按下过 S，就必须重新按一次 Shift 才能恢复疾跑，
 * 于是 S+A / S+D、甚至之后改按 W 都不再疾跑。现在改为只看**当前生效的方向**：
 *   - S 单独按住        → 不疾跑（游戏里后退 + Shift 没有疾跑档）
 *   - S+A / S+D         → 疾跑（斜向后退有疾跑条目）
 *   - 松开 S 后         → 立即恢复疾跑，不需要重按 Shift
 */
internal class SprintGate {
    fun allowed(backwardHeld: Boolean, lateralHeld: Boolean): Boolean =
        !backwardHeld || lateralHeld
}
