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

    @Volatile
    private var startAttempted = false

    fun isAlive(): Boolean = request("PING") == "PONG"

    fun ensureStarted(context: Context): Boolean {
        if (isAlive()) return true
        if (!CheckRootStatus.lastCheckResult || startAttempted) return false
        startAttempted = true

        val bin = File(context.applicationInfo.nativeLibraryDir, "libscene_sampler.so")
        if (!bin.exists()) return false

        val uid = Process.myUid()
        KeepShellPublic.doCmdSync("nohup \"${bin.absolutePath}\" --uid $uid >/dev/null 2>&1 &")
        return isAlive()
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
