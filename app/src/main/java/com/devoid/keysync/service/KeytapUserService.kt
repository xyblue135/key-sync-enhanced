package com.devoid.keysync.service

import android.app.Service
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.util.Log
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStreamWriter

/**
 * 运行在 **Shizuku shell 进程**里的用户服务，负责内核级触摸注入。
 *
 * Shizuku API 13 起移除了 `Shizuku.newProcess`，应用无法直接起 shell 进程；
 * 官方替代是 `Shizuku.bindUserService(...)`：把本 Service 绑定到 Shizuku 的
 * shell（uid 2000）进程里执行。于是这里拥有 shell 身份，可以：
 *
 * 1. 把随包的 `keytap` 可执行文件复制到 `/data/local/tmp`（shell 可写、允许执行）
 * 2. 以 shell 身份启动它，由它通过 `/dev/uinput` 建立真实的内核触摸设备
 * 3. 持续把应用发来的触摸帧写进守护进程的 stdin
 *
 * 设备侧能力已单独验证：建出的设备在系统中表现为 `IsVirtualDevice=false`、
 * `Classes: TOUCH|TOUCH_MT`，应用侧收到真实分配的 deviceId 与内核时间戳。
 *
 * 注意：本类会被加载进 Shizuku 的进程，**不能引用应用内的单例或全局状态**，
 * 一切输入都通过 [Messenger] 传递。
 */
class KeytapUserService : Service() {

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
                    val ok = startDaemon()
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

    private val messenger by lazy { Messenger(handler) }

    override fun onBind(intent: Intent?): IBinder? {
        Log.i(TAG, "user service bound (uid=${android.os.Process.myUid()})")
        return messenger.binder
    }

    override fun onDestroy() {
        stopDaemon()
        super.onDestroy()
    }

    /**
     * 部署并启动守护进程。
     *
     * 源文件由应用写到自己的外部目录（shell 可读），这里复制到 `/data/local/tmp`
     * 再执行——应用数据目录下的文件 shell 无权执行。
     */
    private fun startDaemon(): Boolean {
        if (ready && daemon?.isAlive == true) return true
        stopDaemon()

        val source = File(SOURCE_PATH)
        if (!source.exists()) {
            error = "找不到 $SOURCE_PATH（应用未部署二进制）"
            Log.w(TAG, error!!)
            return false
        }

        val staged = File(STAGED_PATH)
        val copied = runCatching {
            source.inputStream().use { input ->
                staged.outputStream().use { output -> input.copyTo(output) }
            }
            staged.setExecutable(true)
        }.isSuccess
        if (!copied) {
            error = "复制二进制到 $STAGED_PATH 失败"
            Log.w(TAG, error!!)
            return false
        }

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
        Log.i(TAG, "keytap ready: name=$deviceName raw=${maxX}x$maxY")

        // 把守护进程的应答读干净，避免管道写满把它阻塞住。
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
        val replyTo = msg.replyTo ?: return
        val data = Bundle().apply {
            putBoolean(KEY_OK, ok)
            message?.let { putString(KEY_ERROR, it) }
        }
        runCatching {
            val m = Message.obtain(null, MSG_REPLY)
            m.data = data
            replyTo.send(m)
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

        /** 应用写出的二进制位置；shell 身份可读。 */
        const val SOURCE_PATH = "/sdcard/Android/data/com.mori.screenhelper/files/keytap"

        /** shell 可执行位置。 */
        const val STAGED_PATH = "/data/local/tmp/keytap"

        const val DEFAULT_NAME = "fts_ts"
        const val DEFAULT_MAX_X = 119999
        const val DEFAULT_MAX_Y = 260799
    }
}