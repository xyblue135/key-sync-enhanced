package com.devoid.keysync.debug

import android.app.Activity
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.devoid.keysync.domain.injection.TouchDeviceResolver
import java.util.Locale

/**
 * 事件特征采集器（debug 构建专有）。
 *
 * 目的不是"再做一个游戏"，而是把反作弊能读到的那几个字段变成可对比的数字：
 *
 * 1. 手指直接按屏幕 —— 拿到原厂触摸事件的基准值；
 * 2. 用映射按键注入 —— 拿到同字段的注入值；
 * 3. 对照 [TouchDeviceResolver] 解析出的 deviceId，确认 `getDeviceId()` 是否
 *    对得上真实触摸屏、`getDevice()` 是否仍为 null。
 *
 * 采集的字段与判定方式见 docs/DETECTION_SURFACE.md。采完的文本可以直接
 * 复制到认领记录里，作为每次改动的对照基线。
 *
 * 只在 debug 源集里存在，release 包不会包含这个类。
 */
class EventProbeActivity : Activity() {

    private lateinit var output: TextView
    private lateinit var deviceLine: TextView
    private val log = StringBuilder()
    private var gestureDownTime = 0L
    private var maxLatencyMs = 0L
    private var minLatencyMs = Long.MAX_VALUE
    private var eventCount = 0
    private var historyCount = 0
    private var eventCountWithHistory = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
        }

        deviceLine = TextView(this).apply {
            setTextColor(Color.CYAN)
            textSize = 12f
            setPadding(24, 24, 24, 12)
            text = describeDevices()
        }
        root.addView(deviceLine, LinearLayout.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)

        val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        buttons.addView(actionButton("清空") {
            log.setLength(0)
            resetStats()
            output.text = ""
        })
        buttons.addView(actionButton("导出汇总") { output.text = summary() })
        buttons.addView(actionButton("重新枚举") { deviceLine.text = describeDevices() })
        root.addView(buttons, LinearLayout.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)

        output = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 11f
            setPadding(24, 24, 24, 24)
            typeface = android.graphics.Typeface.MONOSPACE
        }
        val scroll = ScrollView(this).apply { addView(output) }
        root.addView(
            scroll,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f),
        )

        // 触摸统一在 dispatchTouchEvent 入口记录。不要同时挂 OnTouchListener：
        // 那样同一条事件会被记两次（listener 由根布局的 dispatchTouchEvent 触发，
        // 而 Activity.dispatchTouchEvent 里已经记过一次）。
        setContentView(root)
    }

    /**
     * 所有触摸都在这里记录一次。
     *
     * 不能依赖子 View 的消费结果：ScrollView / Button 都会把事件吃掉，根布局的
     * OnTouchListener 收到的是"没人要"的那部分。分发入口才是唯一完整的位置。
     */
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        record(ev)
        return super.dispatchTouchEvent(ev)
    }

    private fun actionButton(label: String, onClick: () -> Unit): Button =
        Button(this).apply {
            text = label
            setOnClickListener { onClick() }
        }

    private fun resetStats() {
        gestureDownTime = 0L
        maxLatencyMs = 0L
        minLatencyMs = Long.MAX_VALUE
        eventCount = 0
        historyCount = 0
        eventCountWithHistory = 0
    }

    private fun describeDevices(): String = buildString {
        appendLine("设备枚举（getDeviceIds）")
        runCatching {
            InputDevice.getDeviceIds().forEach { id ->
                val device = InputDevice.getDevice(id)
                if (device == null) {
                    appendLine("  id=$id 无对应设备")
                } else {
                    appendLine(
                        "  id=$id ${device.name} sources=0x${device.sources.toString(16)} " +
                            "virtual=${device.isVirtual}"
                    )
                }
            }
        }.onFailure { appendLine("  枚举失败: ${it.message}") }
        append("解析选中: ${TouchDeviceResolver.describe(TouchDeviceResolver.touchscreenDeviceId())}")
        appendLine()
        append("注入画像: ${TouchDeviceResolver.panelProfile()}")
        appendLine()
        append(TouchDeviceResolver.describePanelAxes())
    }

    private fun record(event: MotionEvent) {
        val now = SystemClock.uptimeMillis()
        val latency = now - event.eventTime
        val pointerCount = event.pointerCount
        val historical = event.historySize
        val obscured = (event.flags and MotionEvent.FLAG_WINDOW_IS_OBSCURED) != 0
        val partialObscured =
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                (event.flags and MotionEvent.FLAG_WINDOW_IS_PARTIALLY_OBSCURED) != 0
        val device = runCatching { InputDevice.getDevice(event.deviceId) }.getOrNull()

        eventCount++
        if (historical > 0) {
            eventCountWithHistory++
            historyCount += historical
        }
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            gestureDownTime = event.downTime
            minLatencyMs = Long.MAX_VALUE
            maxLatencyMs = 0L
        }
        if (event.actionMasked != MotionEvent.ACTION_DOWN) {
            if (latency in 0..600) {
                if (latency < minLatencyMs) minLatencyMs = latency
                if (latency > maxLatencyMs) maxLatencyMs = latency
            }
        }
        if (log.length < 24000) {
            val line = String.format(
                Locale.US,
                "%s src=0x%x dev=%d devName=%s tool=%d n=%d hist=%d latency=%d ms " +
                    "x=%.0f y=%.0f down=%d dDown=%d p=%.2f size=%.2f major=%.1f obs=%s part=%s",
                actionName(event.actionMasked),
                event.source,
                event.deviceId,
                device?.name ?: "null",
                event.getToolType(0),
                pointerCount,
                historical,
                latency,
                event.getX(0),
                event.getY(0),
                event.downTime,
                event.downTime - gestureDownTime,
                event.getPressure(0),
                event.getSize(0),
                event.getTouchMajor(0),
                obscured,
                partialObscured,
            )
            log.append(line).append('\n')
            // 同时写 logcat：截图和 uiautomator 都受可见区域限制，logcat 不会丢。
            Log.i(TAG, line)
            output.text = summary() + "\n---- 明细 ----\n" + log
        }
    }

    private fun summary(): String {
        val avgHistory = if (eventCountWithHistory == 0) 0.0
        else historyCount.toDouble() / eventCountWithHistory
        return buildString {
            appendLine("事件数=$eventCount  带历史采样=$eventCountWithHistory  平均历史点=%.2f".format(avgHistory))
            if (minLatencyMs != Long.MAX_VALUE) {
                appendLine("eventTime 延迟区间=${minLatencyMs}–${maxLatencyMs} ms")
            }
            appendLine("解析 deviceId=${TouchDeviceResolver.touchscreenDeviceId()}")
            append("对照要点：原厂手指事件 latency 6–25ms、hist≥1、devName 非 null；注入事件若 latency=0、hist=0、devName=null，即为可分字段。")
        }
    }

    private fun actionName(action: Int): String = when (action) {
        MotionEvent.ACTION_DOWN -> "DOWN"
        MotionEvent.ACTION_UP -> "UP"
        MotionEvent.ACTION_MOVE -> "MOVE"
        MotionEvent.ACTION_CANCEL -> "CANCEL"
        MotionEvent.ACTION_POINTER_DOWN -> "P_DOWN"
        MotionEvent.ACTION_POINTER_UP -> "P_UP"
        else -> "0x${Integer.toHexString(action)}"
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        // 事件已在 dispatchTouchEvent 里记录，这里只声明消费，避免重复计数。
        return true
    }

    private companion object {
        const val TAG = "EventProbe"
    }
}
