package com.devoid.keysync.data.external

import android.content.Context
import android.util.Log
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 内核级触摸注入守护进程。
 *
 * 用 `/dev/uinput` 创建一个**真实的内核输入设备**，再由它发出触摸事件。相比
 * `IInputManager.injectInputEvent`：
 *
 * - `deviceId` 是系统真实分配的 id，`InputDevice.getName()` 是我们指定的名字，
 *   `isVirtualDevice()` 为 false——应用层无法用 `injectInputEvent` 做到这些。
 * - `eventTime` 由内核 `input_event` 打，`getHistoricalSize()` 由 InputReader 批处理
 *   产生，链路延迟实测 1–3ms（注入路径 10–30ms）。
 * - 系统里不再有"注入事件"这条记录。
 *
 * **不需要 root**：只用到用户已经授予的 Shizuku shell 身份（uid 2000 属 `uhid` 组，
 * 且 SELinux 允许 `shell` 写 `uhid_device`）。
 *
 * ## 生命周期
 *
 * `UI_DEV_CREATE` 之后 InputReader 需要约 1 秒完成枚举，在此期间写入的事件会被
 * 丢弃。因此设备**只在启动时创建一次并长期保活**，预热完成后才报告就绪；调用方
 * 在就绪前应把触摸缓冲住，而不是丢弃。
 */
class UinputDaemon(private val context: Context) {

    @Volatile
    private var process: Process? = null

    @Volatile
    private var writer: BufferedWriter? = null

    @Volatile
    private var ready = false

    private val draining = AtomicBoolean(false)

    /** 面板 raw 坐标上限，用于把像素换算成内核坐标。 */
    @Volatile
    var maxX: Int = 0
        private set

    @Volatile
    var maxY: Int = 0
        private set

    /** 像素 → raw 的换算比例（raw 通常约为像素的 100 倍）。 */
    @Volatile
    var pixelsWide: Int = 0
        private set

    @Volatile
    var pixelsHigh: Int = 0
        private set

    val isReady: Boolean get() = ready && process?.isAlive == true

    /**
     * 部署并启动守护进程。[deviceName] 建议沿用真实触摸屏的名字，
     * 让它在设备枚举里和真实面板无法区分。
     */
    fun start(deviceName: String, panelMaxX: Int, panelMaxY: Int, screenW: Int, screenH: Int): Boolean {
        if (isReady) return true
        stop()

        val binary = deployBinary() ?: return false

        // 把可执行文件搬到 /data/local/tmp：应用数据目录里的文件 shell 无权执行，
        // 而 /data/local/tmp 属于 shell，允许执行。
        val staged = stageToTmp(binary) ?: return false

        val name = deviceName.ifBlank { DEFAULT_DEVICE_NAME }
        val cmd = arrayOf(staged, "serve", name, panelMaxX.toString(), panelMaxY.toString())

        val proc = spawnShell(cmd) ?: return false

        val reader = BufferedReader(InputStreamReader(proc.inputStream))
        val firstLine = runCatching { reader.readLine() }.getOrNull()
        if (firstLine == null || !firstLine.startsWith("READY")) {
            Log.w(TAG, "uinput daemon did not become ready: $firstLine")
            runCatching { proc.destroy() }
            return false
        }

        process = proc
        writer = BufferedWriter(OutputStreamWriter(proc.outputStream))
        maxX = panelMaxX
        maxY = panelMaxY
        pixelsWide = screenW
        pixelsHigh = screenH
        ready = true

        // 后台把守护进程的应答读干净，否则管道写满后会把它阻塞住。
        draining.set(true)
        Thread({
            runCatching {
                while (draining.get()) {
                    if (reader.readLine() == null) break
                }
            }
        }, "uinput-drain").apply { isDaemon = true }.start()

        Log.i(TAG, "uinput daemon ready: name=$name raw=${panelMaxX}x$panelMaxY")
        return true
    }

    /**
     * 发送一帧触摸状态。[points] 为 (逻辑触点 id, 像素 x, 像素 y)。
     * 空列表表示全部抬起。
     */
    fun sendFrame(points: List<TouchPoint>) {
        if (!isReady) return
        val w = writer ?: return
        if (pixelsWide <= 0 || pixelsHigh <= 0) return
        val sb = StringBuilder("f ")
        sb.append(points.size)
        for (p in points) {
            val rawX = (p.x / pixelsWide * maxX).toInt().coerceIn(0, maxX)
            val rawY = (p.y / pixelsHigh * maxY).toInt().coerceIn(0, maxY)
            sb.append(' ').append(p.id).append(':').append(rawX).append(':').append(rawY)
        }
        sb.append('\n')
        runCatching {
            w.write(sb.toString())
            w.flush()
        }.onFailure {
            Log.w(TAG, "uinput write failed; marking not ready", it)
            ready = false
        }
    }

    data class TouchPoint(val id: Int, val x: Float, val y: Float)

    fun stop() {
        ready = false
        draining.set(false)
        runCatching { writer?.close() }
        writer = null
        runCatching { process?.destroy() }
        process = null
    }

    /** 把随包的 native 文件复制到应用外部目录，供 shell 读取。 */
    private fun deployBinary(): File? {
        val target = File(context.getExternalFilesDir(null) ?: context.filesDir, BINARY_NAME)
        runCatching {
            val source = locatePackagedBinary() ?: return null
            source.inputStream().use { input ->
                target.outputStream().use { output -> input.copyTo(output) }
            }
            target.setExecutable(true)
        }.onFailure {
            Log.w(TAG, "failed to deploy uinput binary", it)
            return null
        }
        return target
    }

    /** 随包二进制：优先 native libs（会自动解压），其次 assets。 */
    private fun locatePackagedBinary(): File? {
        val fromLib = File(context.applicationInfo.nativeLibraryDir, "lib$BINARY_NAME.so")
        if (fromLib.exists()) return fromLib
        return null
    }

    /** 由 shell 身份复制到 /data/local/tmp 并赋可执行位。 */
    private fun stageToTmp(source: File): String? {
        val script = "cp '${source.absolutePath}' $STAGED_PATH && chmod 755 $STAGED_PATH && echo STAGED"
        val p = spawnShell(arrayOf("sh", "-c", script)) ?: return null
        val out = runCatching { p.inputStream.bufferedReader().readText() }.getOrElse { "" }
        runCatching { p.waitFor() }
        if (!out.contains("STAGED")) {
            Log.w(TAG, "staging failed: $out")
            return null
        }
        return STAGED_PATH
    }

    /**
     * 以 shell 身份起一个进程。
     *
     * **当前未接通**：Shizuku API 13.1.5 已移除 `Shizuku.newProcess`，官方替代是
     * `Shizuku.bindUserService(...)` —— 把我们的 Service 绑定到 Shizuku 的 shell 进程里
     * 执行。那需要一条 Service 侧握手链路（`attachUserService` + Messenger），
     * 还没实现，因此这里返回 null，[isReady] 恒为 false，注入会自动回退到
     * `injectInputEvent`。
     *
     * 设备侧已验证 uinput 完全可用（见 docs/ISSUES.md ISSUE-002），只差这条通路。
     */
    private fun spawnShell(cmd: Array<String>): Process? {
        Log.i(TAG, "shell spawn not wired yet; uinput disabled (cmd=${cmd.joinToString(" ")})")
        return null
    }

    private companion object {
        const val TAG = "UinputDaemon"
        const val BINARY_NAME = "keytap"
        const val STAGED_PATH = "/data/local/tmp/keytap"
        const val DEFAULT_DEVICE_NAME = "fts_ts"
    }
}