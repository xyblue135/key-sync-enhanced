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
        deployBinary()

        rawMaxX = if (panelMaxX > 0) panelMaxX else DEFAULT_MAX_X
        rawMaxY = if (panelMaxY > 0) panelMaxY else DEFAULT_MAX_Y
        pixelsWide = screenW
        pixelsHigh = screenH
        pendingParams = Params(name, rawMaxX, rawMaxY, screenW, screenH)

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
        if (!ready || pixelsWide <= 0 || pixelsHigh <= 0) return

        val spanX = rawMaxX.coerceAtLeast(1)
        val spanY = rawMaxY.coerceAtLeast(1)
        val sb = StringBuilder("f ").append(points.size)
        for (p in points) {
            val rawX = (p.x / pixelsWide * spanX).toInt().coerceIn(0, spanX)
            val rawY = (p.y / pixelsHigh * spanY).toInt().coerceIn(0, spanY)
            sb.append(' ').append(p.id).append(':').append(rawX).append(':').append(rawY)
        }
        sb.append('\n')

        val data = Bundle().apply { putString(KEY_FRAME, sb.toString()) }
        val msg = Message.obtain(null, MSG_FRAME).apply { this.data = data }
        runCatching { m.send(msg) }.onFailure {
            Log.w(TAG, "send frame failed", it)
            ready = false
        }
    }

    data class TouchPoint(val id: Int, val x: Float, val y: Float)

    fun stop() {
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
        }
        val msg = Message.obtain(null, MSG_INIT).apply {
            this.data = data
            replyTo = replyMessenger
        }
        runCatching { target.send(msg) }.onFailure {
            Log.w(TAG, "send init failed", it)
        }
    }

    /**
     * 把随包的二进制写到应用外部目录。
     *
     * 用户服务跑在 shell 进程里，读不到应用私有目录；而 `/data/local/tmp`
     * 应用又写不进去。外部目录是两个身份都能访问的中间点。
     *
     * 二进制放在 assets 而不是 jniLibs：现代 AGP 默认 `extractNativeLibs=false`，
     * 原生库不会解压到 `nativeLibraryDir`，从那里读必然拿不到文件。
     */
    private fun deployBinary() {
        val dir = context.getExternalFilesDir(null) ?: context.filesDir
        val target = File(dir, BINARY_NAME)
        runCatching {
            context.assets.open(BINARY_NAME).use { input ->
                target.outputStream().use { output -> input.copyTo(output) }
            }
            target.setReadable(true, false)
            Log.i(TAG, "deployed binary to ${target.absolutePath} (${target.length()} bytes)")
        }.onFailure {
            Log.w(TAG, "deploy binary failed", it)
        }
    }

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

        const val DEFAULT_MAX_X = 119999
        const val DEFAULT_MAX_Y = 260799
    }
}