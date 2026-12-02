package com.devoid.keysync.service

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.TextView

/**
 * 回放期间悬浮在屏幕顶部的小按钮。
 *
 * 播放态主窗口是 `FLAG_NOT_TOUCHABLE` 的，不能把按钮画在里面，否则收不到点击；
 * 所以单独开一个很小的 overlay 窗口，只承载「回放中 · 停止」。回放结束立即移除。
 */
class ReplayStopPill(
    private val context: Context,
    private val onStop: () -> Unit,
) {
    private val windowManager: WindowManager =
        context.getSystemService(WindowManager::class.java)

    private var view: TextView? = null
    private var params: WindowManager.LayoutParams? = null

    fun show(text: String) {
        if (view != null) {
            update(text)
            return
        }
        val density = context.resources.displayMetrics.density
        val label = TextView(context).apply {
            this.text = text
            setTextColor(Color.WHITE)
            textSize = 13f
            gravity = Gravity.CENTER
            val padH = (14 * density).toInt()
            val padV = (8 * density).toInt()
            setPadding(padH, padV, padH, padV)
            background = GradientDrawable().apply {
                cornerRadius = 18 * density
                setColor(0xE61A2230.toInt())
                setStroke((1 * density).toInt(), 0xFF4EA1FF.toInt())
            }
            setOnClickListener { onStop() }
        }
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            android.graphics.PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = (56 * density).toInt()
        }
        runCatching {
            windowManager.addView(label, lp)
            view = label
            params = lp
        }
    }

    fun update(text: String) {
        view?.text = text
    }

    fun hide() {
        val v = view ?: return
        view = null
        params = null
        runCatching { windowManager.removeView(v) }
    }

    fun isShowing(): Boolean = view != null

    @Suppress("unused")
    private fun rootView(): View? = view
}
