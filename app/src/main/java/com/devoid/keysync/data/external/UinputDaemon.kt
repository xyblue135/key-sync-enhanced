package com.devoid.keysync.data.external

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.util.Log
import com.devoid.keysync.service.KeytapUserService
import rikka.shizuku.Shizuku
import java.io.File

/**
 * 内核级触摸注入的控制端。
 *
 * 真正的注入发生在 [KeytapUserService] —— 它由 Shizuku 绑定进 shell 进程执行，
 * 用 `/dev/uinput` 建一个**真实的内核输入设备**，再由那个设备发触摸。相比
 * `IInputManager.injectInputEvent`，应用侧看到的差别是：
 *
 * | 字段 | 注入路径 | uinput 路径 | 真实手指 |
 * | --- | --- | --- | --- |
 * | `deviceId` | -1 | 系统真实分配 | 真实分配 |
 * | `devName` | Virtual | 与真实面板同名 | 面板名 |
 * | `isVirtualDevice` | true | false | false |
 * | 事件延迟 | 10–30ms | 1–3ms（内核打时间戳） | 1–12ms |
 *
 * **不需要 root**：只用到用户已授予的 Shizuku shell 身份。
 *
 * ## 生命周期
 *
 * 设备只在绑定成功后创建一次并长期保活。`UI_DEV_CREATE` 之后 InputReader 约需
 * 1 秒完成枚举，这段时间内的帧会被丢弃；由于每帧都是**完整触点状态**而不是增量，
 * 就绪后的第一帧就能自愈，不会留下卡住的触点。
 */
class UinputDaemon(private val context: Context) {

    @Volatile
    private var messenger: Messenger? = null

    @Volatile
    private var ready = false

    /** 上一次发送的触点 id 集合，仅用于变化时打日志。 */
    private var lastPointerIds: String = ""

    @Volatile
    private var pendingParams: Params? = null

    private var binding = false

    /** 像素尺寸，用于把触点坐标换算成内核 raw 坐标。 */
    private var pixelsWide = 0
    private var pixelsHigh = 0

    /** 面板 raw 坐标上限（实测 fts_ts 约为像素的 100 倍）。 */
    @Volatile
    private var rawMaxX = 0

    @Volatile
    private var rawMaxY = 0

    private data class Params(
        val name: String,
        val maxX: Int,
        val maxY: Int,
        val width: Int,
        val height: Int,
        val binary: ByteArray,
    )

    private val replyHandler = object : Handler(Looper.getMainLooper()) {
        override fun handleMessage(msg: Message) {
            if (msg.what != MSG_REPLY) return
            val ok = msg.data.getBoolean(KEY_OK)
            if (ok) {
                ready = true
                Log.i(TAG, "uinput ready via user service")
            } else {
                ready = false
                Log.w(TAG, "uinput init failed: ${msg.data.getString(KEY_ERROR)}")
            }
        }
    }

    private val replyMessenger by lazy { Messenger(replyHandler) }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            Log.i(TAG, "user service connected")
            val m = service?.let { Messenger(it) }
            messenger = m
            val params = pendingParams
            if (m != null && params != null) {
                sendInit(m, params)
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            Log.w(TAG, "user service disconnected")
            ready = false
            messenger = null
        }
    }

    private val args: Shizuku.UserServiceArgs by lazy {
        Shizuku.UserServiceArgs(ComponentName(context.packageName, KeytapUserService::class.java.name))
            // daemon 模式在部分 Shizuku 版本上会走另一条期望 IBinder 的分支，
            // 实测报 ClassCastException，因此使用普通（非 daemon）绑定。
            .daemon(false)
            .processNameSuffix("keytap")
            .tag(TAG)
            .version(VERSION)
            .debuggable(false)
    }

    val isReady: Boolean get() = ready && messenger != null

    /**
     * 部署二进制并绑定用户服务。
     *
     * 返回 true 表示"绑定请求已发出"；真正的就绪由 [isReady] 反映，
     * 在那之前注入方应回退到 `injectInputEvent`。
     */
    fun start(name: String, panelMaxX: Int, panelMaxY: Int, screenW: Int, screenH: Int): Boolean {
        if (isReady) return true
        if (binding) return false

        rawMaxX = if (panelMaxX > 0) panelMaxX else DEFAULT_MAX_X
        rawMaxY = if (panelMaxY > 0) panelMaxY else DEFAULT_MAX_Y
        pixelsWide = screenW
        pixelsHigh = screenH

        // 二进制随 INIT 消息直接走 Binder 传过去（约 14KB，远小于 1MB 事务上限）。
        // 不走外部存储：Shizuku 的服务进程是 uid 2000 但缺少 ext_data_rw 组，
        // 读不了 /sdcard/Android/data/<pkg>/files（实测 cp 失败）。
        val binary = readPackagedBinary() ?: run {
            Log.w(TAG, "packaged binary missing from assets")
            return false
        }
        pendingParams = Params(name, rawMaxX, rawMaxY, screenW, screenH, binary)

        val ok = runCatching {
            Shizuku.bindUserService(args, connection)
        }.onFailure {
            Log.w(TAG, "bindUserService failed", it)
        }.isSuccess

        binding = ok
        return ok
    }

    fun sendFrame(points: List<TouchPoint>) {
        val m = messenger ?: return
        if (!ready) return
        val spanX = rawMaxX.coerceAtLeast(1)
        val spanY = rawMaxY.coerceAtLeast(1)

        // 每帧取当前方向的逻辑尺寸：旋转后宽高会互换，用绑定时缓存的值会算错。
        val metrics = context.resources.displayMetrics
        val logicalW = metrics.widthPixels.coerceAtLeast(1)
        val logicalH = metrics.heightPixels.coerceAtLeast(1)
        val rotation = currentRotation()

        val sb = StringBuilder("f ").append(points.size)
        for (p in points) {
            val (nx, ny) = toPanelSpace(p.x, p.y, logicalW, logicalH, spanX, spanY, rotation)
            sb.append(' ').append(p.id).append(':').append(nx).append(':').append(ny)
        }
        sb.append('\n')

        // 触点数变化时打一条日志，便于排查"按下 C 却从 WASD 拖过去"这类问题：
        // 正常情况下新按键应当以**新增触点**出现，而不是把已有触点的坐标改掉。
        val ids = points.joinToString(",") { it.id.toString() }
        if (ids != lastPointerIds) {
            lastPointerIds = ids
            Log.i(TAG, "frame ids=[$ids] $sb".trim())
        }

        val data = Bundle().apply { putString(KEY_FRAME, sb.toString()) }
        val msg = Message.obtain(null, MSG_FRAME).apply { this.data = data }
        runCatching { m.send(msg) }.onFailure {
            Log.w(TAG, "send frame failed", it)
            ready = false
        }
    }

    /**
     * 把屏幕像素坐标换算成触摸面板的原始坐标，并按屏幕旋转做**反向旋转**。
     *
     * 虚拟设备沿用真实面板的坐标空间（竖屏 1199×2607）。系统在横屏下会对原始坐标
     * 应用 90° 旋转再交给应用，因此注入侧必须先反着转回去，否则方向会整体偏 90°
     * ——实测表现是「鼠标往左、准心往上」。
     *
     * ROT_90 的系统变换是 `xl = Hr - yr, yl = xr`，其逆为 `xr = yl, yr = Hr - xl`；
     * 其余角度同理。
     */
    private fun toPanelSpace(
        x: Float,
        y: Float,
        logicalW: Int,
        logicalH: Int,
        spanX: Int,
        spanY: Int,
        rotation: Int,
    ): Pair<Int, Int> {
        val u = (x / logicalW).coerceIn(0f, 1f)
        val v = (y / logicalH).coerceIn(0f, 1f)
        return when (rotation) {
            1 -> { // ROTATION_90：横屏
                // 本机型实测的系统变换是 xl = yr, yl = Wr - xr，因此逆变换是
                // xr = Wr - yl, yr = xl。注意与 ROTATION_270 的公式互为对调：
                // 之前按 AOSP 的另一套旋转方向推导，结果整体翻了 180°
                // （左下角的摇杆跑到右上角）。
                (((1f - v) * spanX).toInt().coerceIn(0, spanX)) to
                    ((u * spanY).toInt().coerceIn(0, spanY))
            }
            2 -> { // ROTATION_180
                (((1f - u) * spanX).toInt().coerceIn(0, spanX)) to
                    (((1f - v) * spanY).toInt().coerceIn(0, spanY))
            }
            3 -> { // ROTATION_270
                ((v * spanX).toInt().coerceIn(0, spanX)) to
                    (((1f - u) * spanY).toInt().coerceIn(0, spanY))
            }
            else -> { // ROTATION_0：竖屏
                ((u * spanX).toInt().coerceIn(0, spanX)) to
                    ((v * spanY).toInt().coerceIn(0, spanY))
            }
        }
    }

    /** 当前显示旋转（Surface.ROTATION_0/90/180/270）。 */
    private fun currentRotation(): Int {
        return runCatching {
            val dm = context.getSystemService(android.hardware.display.DisplayManager::class.java)
            dm?.getDisplay(android.view.Display.DEFAULT_DISPLAY)?.rotation ?: 0
        }.getOrDefault(0)
    }

    data class TouchPoint(val id: Int, val x: Float, val y: Float)

    fun stop() {
        // 先让用户服务关掉守护进程：uinput 设备是守护进程持有的 fd 建出来的，
        // 进程活着设备就一直在 `dumpsys input` 里。只 unbind 不会回收它。
        runCatching { messenger?.send(Message.obtain(null, MSG_STOP)) }
        ready = false
        messenger = null
        pendingParams = null
        if (binding) {
            runCatching { Shizuku.unbindUserService(args, connection, true) }
            binding = false
        }
    }

    private fun sendInit(target: Messenger, params: Params) {
        val data = Bundle().apply {
            putString(KEY_NAME, params.name)
            putInt(KEY_MAX_X, params.maxX)
            putInt(KEY_MAX_Y, params.maxY)
            putByteArray(KEY_BINARY, params.binary)
        }
        val msg = Message.obtain(null, MSG_INIT).apply {
            this.data = data
            replyTo = replyMessenger
        }
        runCatching { target.send(msg) }.onFailure {
            Log.w(TAG, "send init failed", it)
        }
    }

    /** 读取随包二进制（assets，约 14KB 的动态链接版本）。 */
    private fun readPackagedBinary(): ByteArray? = runCatching {
        context.assets.open(BINARY_NAME).use { it.readBytes() }
    }.onFailure {
        Log.w(TAG, "read packaged binary failed", it)
    }.getOrNull()

    internal companion object {
        const val TAG = "UinputDaemon"
        const val VERSION = 1
        const val BINARY_NAME = "keytap"

        const val MSG_INIT = 1
        const val MSG_FRAME = 2
        const val MSG_STOP = 3
        const val MSG_REPLY = 100

        const val KEY_NAME = "name"
        const val KEY_MAX_X = "maxX"
        const val KEY_MAX_Y = "maxY"
        const val KEY_FRAME = "frame"
        const val KEY_OK = "ok"
        const val KEY_ERROR = "error"
        const val KEY_BINARY = "binary"

        const val DEFAULT_MAX_X = 119999
        const val DEFAULT_MAX_Y = 260799
    }
}