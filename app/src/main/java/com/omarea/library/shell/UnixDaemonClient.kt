package com.omarea.library.shell

import android.content.Context
import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.os.Process
import com.omarea.common.shell.KeepShellPublic
import com.omarea.permissions.CheckRootStatus
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets

/**
 * Lightweight client for the persistent native sampling daemon over an abstract Unix Domain Socket.
 * One-off operations continue using KeepShellPublic CLI; high-frequency polling can query here first.
 */
object UnixDaemonClient {
    private const val SOCKET_NAME = "scene_vtools_sampler_v1"
    private const val TIMEOUT_MS = 200

    // 原来叫 startAttempted，语义是"试过一次就永不再试"：
    // 启动 daemon 的 nohup 是异步的，isAlive() 紧接着探测大概率还没起来，
    // 于是这一次失败就把本进程后续所有高频采样永久钉在 CLI 回退路径上
    // ——正是本轮反复出现的"一次瞬时失败 → 永久降级"模式。
    // 改为失败后按退避重试（与 PlatformUtils 的处理保持一致）。
    private const val RETRY_INTERVAL_MS = 15_000L

    @Volatile
    private var lastFailTime = 0L

    @Volatile
    private var starting = false

    fun isAlive(): Boolean = request("PING") == "PONG"

    fun ensureStarted(context: Context): Boolean {
        if (isAlive()) return true
        if (!CheckRootStatus.lastCheckResult) return false
        // 退避期内不重复拉起，避免 su 抖动时每次轮询都 fork 一个进程
        val now = System.currentTimeMillis()
        if (lastFailTime != 0L && now - lastFailTime < RETRY_INTERVAL_MS) return false
        // 多线程（悬浮窗 TimerTask + 前台采集）同时进来会各 fork 一次，
        // 后者绑定同一个 abstract socket 必然失败。
        synchronized(this) {
            if (starting) return false
            starting = true
        }
        try {
            val bin = File(context.applicationInfo.nativeLibraryDir, "libscene_sampler.so")
            if (!bin.exists()) {
                lastFailTime = now
                return false
            }

            val uid = Process.myUid()
            KeepShellPublic.doCmdSync("nohup \"${bin.absolutePath}\" --uid $uid >/dev/null 2>&1 &")
            val alive = isAlive()
            if (!alive) {
                lastFailTime = System.currentTimeMillis()
            }
            return alive
        } finally {
            starting = false
        }
    }

    fun readSysfs(path: String): String? {
        val resp = request("READ $path") ?: return null
        return if (resp == "ERR") null else resp
    }

    fun sampleBattery(): Map<String, String>? = parseKv(request("BAT"))

    fun sample(): Map<String, String>? = parseKv(request("SAMPLE"))

    private fun parseKv(resp: String?): Map<String, String>? {
        if (resp == null || resp == "ERR" || resp.isEmpty()) return null
        val map = HashMap<String, String>()
        resp.split("|").forEach { part ->
            val idx = part.indexOf('=')
            if (idx > 0) {
                map[part.substring(0, idx)] = part.substring(idx + 1)
            }
        }
        return map
    }

    private fun request(command: String): String? {
        return try {
            LocalSocket().use { socket ->
                socket.connect(LocalSocketAddress(SOCKET_NAME, LocalSocketAddress.Namespace.ABSTRACT))
                socket.soTimeout = TIMEOUT_MS
                val out = socket.outputStream
                out.write((command + "\n").toByteArray(StandardCharsets.UTF_8))
                out.flush()
                BufferedReader(InputStreamReader(socket.inputStream, StandardCharsets.UTF_8)).readLine()
            }
        } catch (_: Exception) {
            null
        }
    }
}
