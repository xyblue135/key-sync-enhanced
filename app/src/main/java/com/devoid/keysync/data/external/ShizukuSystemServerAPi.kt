package com.devoid.keysync.data.external

import android.content.Context
import android.os.IBinder
import android.util.Log
import android.view.InputDevice
import android.view.InputEvent
import android.view.MotionEvent
import com.devoid.keysync.domain.EventHandler
import com.devoid.keysync.domain.EventInjectorImpl
import com.devoid.keysync.domain.injection.TouchDeviceResolver
import rikka.shizuku.ShizukuBinderWrapper
import rikka.shizuku.SystemServiceHelper
import java.lang.reflect.Method

class ShizukuSystemServerAPi(private val context: Context) {
    private val daemon = UinputDaemon(context)
    private val TAG = "ShizukuSystemServerApi"
    private var injectInputEventFunction : Method? = null
    private  var inputManagerInstance:Any? =null

    @Synchronized
    private fun connectInputApi() {
        if (injectInputEventFunction != null && inputManagerInstance != null) {
            return
        }

        val inputManagerBinder: IBinder =
            ShizukuBinderWrapper(SystemServiceHelper.getSystemService("input"))
        val inputManagerStub = Class.forName("android.hardware.input.IInputManager\$Stub")
        val inputManagerClass = Class.forName("android.hardware.input.IInputManager")
        inputManagerInstance =
            inputManagerStub.getMethod("asInterface", IBinder::class.java)
                .invoke(null, inputManagerBinder)
        injectInputEventFunction = inputManagerClass.getMethod(
            "injectInputEvent",
            InputEvent::class.java,
            Int::class.java
        )
    }

    @Synchronized
    private fun resetInputApi() {
        injectInputEventFunction = null
        inputManagerInstance = null
    }

    private fun injectInputEvent(event: InputEvent) {
        try {
            connectInputApi()
            injectInputEventFunction!!.invoke(inputManagerInstance, event, INJECT_MODE_ASYNC)
        } catch (first: Throwable) {
            // The proxy becomes stale when Shizuku/system_server restarts.
            // Drop the cached proxy so the *next* input re-acquires it. Do not
            // retry the same event here: if the remote side accepted it before
            // the binder failed, replaying a DOWN/UP could duplicate an edge.
            Log.w(TAG, "input proxy failed; next event will reconnect", first)
            resetInputApi()
            throw first
        }
    }

    /**
     * Injection mode passed to `IInputManager.injectInputEvent`.
     *
     * `INJECT_INPUT_EVENT_MODE_ASYNC` (0) returns immediately and lets the
     * InputDispatcher drain events in FIFO order. Keymappers such as 熊猫映射
     * use ASYNC to keep the mouse-aim hot path latency low; the old code used
     * `WAIT_FOR_RESULT` (1), which blocks the injecting thread on every single
     * DOWN/MOVE/UP until the event has been dispatched — enough to make a
     * high-polling-rate mouse feel laggy ("不跟手").
     *
     * Recycle-after-ASYNC is safe here: the event crosses a Shizuku binder, so
     * it is marshalled into a Parcel and the system server works on its own
     * deserialised copy; the local MotionEvent is no longer referenced after
     * the call returns.
     */
    private companion object {
        const val INJECT_MODE_ASYNC = 0
    }

    /**
     * 与 [getEventHandler] 共用的注入器。
     *
     * 回放（[com.devoid.keysync.service.ReplayCoordinator]）必须复用同一个实例，
     * 否则两套 EventManager 各自维护触点集合，会在游戏里出现重复/卡住的手指。
     */
    val injector: EventInjectorImpl = object : EventInjectorImpl() {
        override fun inject(event: InputEvent) {
            // 优先走内核级注入（uinput）。它建的是真实输入设备：deviceId 由系统
            // 真实分配、时间戳由内核打、系统里没有"注入事件"记录。不可用或未开启
            // 时回退到 injectInputEvent。
            if (uinputEnabled && event is MotionEvent && daemon.isReady) {
                val frame = toDaemonFrame(event)
                if (frame != null) {
                    daemon.sendFrame(frame)
                    return
                }
            }
            // 用户明确要求内核注入、但设备没建起来：严格模式下**不允许**自动降级。
            // injectInputEvent 的 deviceId 不是真实设备，等于主动暴露；宁可丢弃事件
            // 让用户看到首页警示，也不要静默降级。手动关闭内核注入开关才会走这里。
            if (noFallback && uinputRequested && event is MotionEvent) {
                Log.w(TAG, "uinput requested but unavailable; event dropped (fallback disabled)")
                return
            }
            injectInputEvent(event)
        }
    }

    fun getEventHandler(): EventHandler = EventHandler(injector)

    /**
     * 把一条 MotionEvent 的**当前触点集合**翻译成守护进程的一帧。
     *
     * 关键：必须按 action 过滤。MotionEvent 的 ACTION_UP / ACTION_POINTER_UP 事件里
     * **仍然包含正在抬起的那个触点**，如果照抄 `pointerCount` 个触点发出去，
     * 守护进程会认为这个触点还在按着，于是下一次在别处按下就变成"同一个触点移动过去"，
     * 轨迹上表现为两个独立按钮之间连了一条线。
     *
     * 正确语义：
     * - `ACTION_UP` / `ACTION_CANCEL` → 空帧（全部抬起）
     * - `ACTION_POINTER_UP` → 去掉 `actionIndex` 对应的那个触点
     * - 其余（DOWN / POINTER_DOWN / MOVE） → 全部触点
     */
    private fun toDaemonFrame(event: MotionEvent): List<UinputDaemon.TouchPoint>? {
        val count = event.pointerCount
        if (count <= 0) return emptyList()

        val liftIndex = when (event.actionMasked) {
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> -1
            MotionEvent.ACTION_POINTER_UP -> event.actionIndex
            else -> Int.MIN_VALUE
        }
        if (liftIndex == -1) return emptyList()

        val points = ArrayList<UinputDaemon.TouchPoint>(count)
        for (i in 0 until count) {
            if (i == liftIndex) continue
            points.add(
                UinputDaemon.TouchPoint(
                    id = event.getPointerId(i),
                    x = event.getX(i),
                    y = event.getY(i),
                )
            )
        }
        return points
    }

    /** 是否启用内核级注入。由设置项控制，默认关闭（需用户显式确认）。 */
    @Volatile
    var uinputEnabled: Boolean = false

    /**
     * 用户“想走内核注入”的意图。与 [uinputEnabled] 的区别：
     * 后者是**实际建立成功**，前者只表示设置里开着。
     * 严格模式靠它区分“用户开了但失败”和“用户手动关闭”。
     */
    @Volatile
    var uinputRequested: Boolean = false

    /**
     * 禁止自动回退：请求了内核注入但设备不可用时，直接丢弃 MotionEvent，
     * 不退回 injectInputEvent。默认开启。
     */
    @Volatile
    var noFallback: Boolean = true

    /** 启动内核级注入守护进程；失败返回 false，调用方应回退到注入路径。 */
    fun startUinput(deviceName: String): Boolean {
        val screen = context.resources.displayMetrics
        val panel = resolvePanelRange()
        val ok = daemon.start(
            name = deviceName,
            panelMaxX = panel.maxX,
            panelMaxY = panel.maxY,
            screenW = screen.widthPixels,
            screenH = screen.heightPixels,
        )
        uinputEnabled = ok
        return ok
    }

    fun stopUinput() {
        uinputEnabled = false
        daemon.stop()
    }

    /**
     * 读取真实触摸屏的 raw 坐标上限。
     *
     * 面板 raw 空间通常是像素的整数倍（实测 fts_ts：1200×2608 → 119999×260799）。
     * 取不到时按 100 倍兜底。
     */
    private fun resolvePanelRange(): PanelRange {
        val id = TouchDeviceResolver.touchscreenDeviceId()
        val device = runCatching { InputDevice.getDevice(id) }.getOrNull()
            ?: return PanelRange(119999, 260799)
        val x = device.getMotionRange(MotionEvent.AXIS_X, InputDevice.SOURCE_TOUCHSCREEN)
        val y = device.getMotionRange(MotionEvent.AXIS_Y, InputDevice.SOURCE_TOUCHSCREEN)
        return PanelRange(
            maxX = x?.max?.toInt()?.takeIf { it > 0 } ?: 119999,
            maxY = y?.max?.toInt()?.takeIf { it > 0 } ?: 260799,
        )
    }

    private data class PanelRange(val maxX: Int, val maxY: Int)

}