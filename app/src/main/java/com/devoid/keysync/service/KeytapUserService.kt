package com.devoid.keysync.service

import android.content.Context
import android.os.Binder
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.Parcel
import android.util.Log
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStreamWriter

/**
 * 运行在 **Shizuku shell 进程**里的用户服务，负责内核级触摸注入。
 *
 * ## 为什么继承 `Binder` 而不是 `Service`
 *
 * Shizuku 13.x 的服务端启动逻辑（反编译自设备上的 `ShizukuServiceStarter`）是：
 *
 * ```
 * loadClass(className)
 * getConstructor(Context.class)
 *   ├─ 存在 → newInstance(context) → check-cast IBinder
 *   └─ 不存在 → newInstance()      → check-cast IBinder
 * ```
 *
 * 也就是**被加载的类本身必须是一个 `IBinder`**，并且优先使用 `(Context)` 构造器。
 * 继承 `Service` 会两个分支都失败（`Service` 不是 `IBinder`），实测抛
 * `ClassCastException: ... cannot be cast to android.os.IBinder`。
 *
 * 因此这里继承 [Binder]，由构造器接收 Shizuku 传入的应用 Context，并把
 * `onTransact` 委托给内部 [Messenger]，客户端即可用 `Messenger(binder)` 直接收发。
 *
 * ## 为什么能碰 /dev/uinput
 *
 * 本类被 Shizuku 加载进 **shell（uid 2000）** 进程执行，而 shell 属于 `uhid` 组、
 * 且 SELinux 允许它写 `/dev/uinput`。于是这里可以建立一个**真实的内核输入设备**，
 * 事件的 deviceId、时间戳、历史采样都由内核与 InputReader 产生。
 *
 * **不需要 root。**
 */
class KeytapUserService(private val context: Context) : Binder() {

    private var daemon: Process? = null
    private var daemonIn: BufferedWriter? = null
    private var ready = false
    private var error: String? = null
    private var deviceName = DEFAULT_NAME
    private var maxX = DEFAULT_MAX_X
    private var maxY = DEFAULT_MAX_Y

    private val handler = object : Handler(Looper.getMainLooper()) {
        override fun handleMessage(msg: Message) {
            when (msg.what) {
                MSG_INIT -> {
                    msg.data.getString(KEY_NAME)?.let { deviceName = it.ifBlank { DEFAULT_NAME } }
                    if (msg.data.containsKey(KEY_MAX_X)) maxX = msg.data.getInt(KEY_MAX_X)
                    if (msg.data.containsKey(KEY_MAX_Y)) maxY = msg.data.getInt(KEY_MAX_Y)
                    val ok = startDaemon(msg.data.getByteArray(KEY_BINARY))
                    reply(msg, ok, error)
                }
                MSG_FRAME -> writeFrame(msg.data.getString(KEY_FRAME))
                MSG_STOP -> {
                    stopDaemon()
                    reply(msg, true, null)
                }
            }
        }
    }

    private val messenger = Messenger(handler)

    /** 客户端用 `Messenger(binder)` 发送消息，因此把 transact 转交给内部 Messenger。 */
    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        return messenger.binder.transact(code, data, reply, flags)
    }

    /**
     * 部署并启动守护进程。
     *
     * 二进制由应用通过 INIT 消息直接传进来（约 14KB，远小于 Binder 1MB 上限），
     * 这里写到 `/data/local/tmp` 再执行——应用数据目录下的文件 shell 无权执行。
     *
     * 不走外部存储中转：本服务虽然也是 uid 2000，但缺少 `ext_data_rw` 组，
     * 读不了 `/sdcard/Android/data/<pkg>/files`（实测 cp 失败）。
     */
    private fun startDaemon(binary: ByteArray?): Boolean {
        if (ready && daemon?.isAlive == true) return true
        stopDaemon()
        // 必须先清后建：清理规则是「名字像守护进程、且不是自己或自己的孩子」，
        // 建完再清会把自己刚起的进程一起杀掉。
        killStaleSiblings()

        if (binary == null || binary.isEmpty()) {
            error = "应用没有传来二进制内容"
            Log.w(TAG, error!!)
            return false
        }

        val staged = File(STAGED_PATH)
        if (staged.exists()) {
            // 旧文件可能由别的身份创建，先删再写；删不掉也要把原因记下来。
            val deleted = staged.delete()
            Log.i(TAG, "existing $STAGED_PATH deleted=$deleted")
        }
        val writeError = runCatching {
            staged.outputStream().use { it.write(binary) }
            staged.setExecutable(true)
        }.exceptionOrNull()
        if (writeError != null) {
            error = "写入 $STAGED_PATH 失败：${writeError.javaClass.simpleName}: ${writeError.message}"
            Log.w(TAG, error!!, writeError)
            return false
        }
        Log.i(TAG, "staged binary ${binary.size} bytes -> $STAGED_PATH")

        val proc = runCatching {
            ProcessBuilder(STAGED_PATH, "serve", deviceName, maxX.toString(), maxY.toString())
                .redirectErrorStream(true)
                .start()
        }.getOrElse {
            error = "启动守护进程失败：${it.message}"
            Log.w(TAG, error!!, it)
            return false
        }

        val reader = BufferedReader(InputStreamReader(proc.inputStream))
        val first = runCatching { reader.readLine() }.getOrNull()
        if (first == null || !first.startsWith("READY")) {
            error = "守护进程未就绪：$first"
            Log.w(TAG, error!!)
            runCatching { proc.destroy() }
            return false
        }

        daemon = proc
        daemonIn = BufferedWriter(OutputStreamWriter(proc.outputStream))
        ready = true
        error = null
        Log.i(TAG, "keytap ready: name=$deviceName raw=${maxX}x$maxY uid=${android.os.Process.myUid()}")

        Thread({
            runCatching { while (reader.readLine() != null) Unit }
        }, "keytap-drain").apply { isDaemon = true }.start()

        return true
    }

    private fun stopDaemon() {
        ready = false
        runCatching { daemonIn?.close() }
        daemonIn = null
        runCatching { daemon?.destroy() }
        daemon = null
    }

    /**
     * 清理上一次安装/重启留下的孤儿守护进程。
     *
     * Shizuku 的用户服务进程**独立于应用生命周期**：应用被卸载重装、或进程被杀之后，
     * 老的 `com.mori.screenhelper:keytap` 连同它的 `keytap serve` 子进程会变成 `ppid=1`
     * 的孤儿，一直睡在 `epoll_wait` 里。每个孤儿都持有一个 `/dev/uinput` 虚拟触摸屏，
     * 于是 `dumpsys input` 里会残留一串同名设备——实测累积到 **11 个**，全部带 uinput
     * 的默认标识 `bus=0x0006 vendor=0x1234 product=0x5678`。
     *
     * 这比任何轨迹特征都容易被读到：反作弊枚举 `InputDevice` 就能看到重复的触摸屏，
     * 而且 `vendor=0x1234 product=0x5678` 是所有 uinput 示例代码的默认值。
     *
     * 只杀「名字是本守护进程、且既不是自己也不是自己的孩子」的进程；`keytap serve`
     * 由本进程启动时父 pid 就是自己，因此不会被误伤。
     */
    private fun killStaleSiblings() {
        val self = android.os.Process.myPid()
        val killed = runCatching {
            val ps = ProcessBuilder("sh", "-c", "ps -A -o PID,PPID,NAME").start()
            val lines = ps.inputStream.bufferedReader().use { it.readLines() }
            ps.waitFor()
            val targets = lines.mapNotNull { line ->
                val columns = line.trim().split(WHITESPACE)
                if (columns.size < 3) return@mapNotNull null
                val pid = columns[0].toIntOrNull() ?: return@mapNotNull null
                val parent = columns[1].toIntOrNull() ?: return@mapNotNull null
                val name = columns[2]
                val looksLikeDaemon = name == DAEMON_NAME || name.endsWith(SERVICE_NAME_SUFFIX)
                val isSelf = pid == self || parent == self
                if (looksLikeDaemon && !isSelf && pid > 1) pid else null
            }
            targets.forEach { pid ->
                runCatching { ProcessBuilder("kill", "-9", pid.toString()).start().waitFor() }
            }
            targets
        }.getOrElse {
            Log.w(TAG, "stale keytap cleanup failed", it)
            emptyList<Int>()
        }
        if (killed.isNotEmpty()) {
            Log.i(TAG, "killed ${killed.size} stale keytap processes: $killed")
        }
    }

    private fun writeFrame(frame: String?) {
        if (!ready || frame.isNullOrEmpty()) return
        val w = daemonIn ?: return
        runCatching {
            w.write(frame)
            if (!frame.endsWith("\n")) w.write("\n")
            w.flush()
        }.onFailure {
            Log.w(TAG, "frame write failed", it)
            ready = false
            error = "写入守护进程失败：${it.message}"
        }
    }

    private fun reply(msg: Message, ok: Boolean, message: String?) {
        val replyTo: Messenger = msg.replyTo ?: return
        val data = Bundle().apply {
            putBoolean(KEY_OK, ok)
            message?.let { putString(KEY_ERROR, it) }
        }
        runCatching {
            replyTo.send(Message.obtain(null, MSG_REPLY).apply { this.data = data })
        }
    }

    private companion object {
        const val TAG = "KeytapUserService"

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
        /** shell 可执行位置。 */
        const val STAGED_PATH = "/data/local/tmp/keytap"

        const val DEFAULT_NAME = "fts_ts"
        const val DEFAULT_MAX_X = 119999
        const val DEFAULT_MAX_Y = 260799

        /** 守护进程二进制名（`ps` 里显示为 `keytap`）。 */
        const val DAEMON_NAME = "keytap"
        /** Shizuku 用户服务进程名的后缀（完整名是 `<包名>:keytap`）。 */
        const val SERVICE_NAME_SUFFIX = ":keytap"
        val WHITESPACE = Regex("\\s+")
    }
}