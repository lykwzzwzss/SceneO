package com.omarea.common.shell

import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.os.SystemClock
import java.io.BufferedReader
import java.io.InputStreamReader

/**
 * 轻量 Abstract Unix Domain Socket 客户端：
 * 直连 Rust scene_daemon（\0scene_o_daemon），用于零 fork 读取 /sys、/proc 内核节点及推送前台包名。
 * 若守护进程未运行或受 SELinux 策略限制连接失败，自动进入 30s 退避并返回 null，由调用方透明回退。
 */
object DaemonKernelClient {
    private const val SOCKET_NAME = "scene_o_daemon"
    private const val BACKOFF_MS = 30_000L
    // 与 daemon CLI 的 8s 对齐：A11Y_SET/COMMIT/CHARGE_* 等慢命令内部执行上限约 5s，
    // 之前 1s 会在正常慢命令上误报超时并让调用方回退
    private const val SOCKET_TIMEOUT_MS = 8_000

    @Volatile
    private var unavailableUntilMs: Long = 0L

    fun resetBackoff() {
        unavailableUntilMs = 0L
    }

    fun sendCommand(command: String): String? {
        val now = SystemClock.elapsedRealtime()
        if (now < unavailableUntilMs) {
            return null
        }
        val socket = LocalSocket()
        return try {
            socket.connect(LocalSocketAddress(SOCKET_NAME, LocalSocketAddress.Namespace.ABSTRACT))
            if (socket.peerCredentials.uid != 0) {
                unavailableUntilMs = now + BACKOFF_MS
                return null
            }
            socket.soTimeout = SOCKET_TIMEOUT_MS
            val out = socket.outputStream
            out.write((command + "\n").toByteArray(Charsets.UTF_8))
            out.flush()
            val reader = BufferedReader(InputStreamReader(socket.inputStream, Charsets.UTF_8))
            reader.readLine().also {
                if (it == null) unavailableUntilMs = now + BACKOFF_MS
            }
        } catch (_: java.net.SocketTimeoutException) {
            // 守护进程在忙着处理别的命令：这是"慢"不是"不在"，不能触发 30 秒全局退避，
            // 否则一次慢命令会让通知、sysfs 读取全部哑掉半分钟
            null
        } catch (_: Exception) {
            unavailableUntilMs = now + BACKOFF_MS
            null
        } finally {
            try {
                socket.close()
            } catch (_: Throwable) {
            }
        }
    }

    fun readKernelProp(path: String): String? {
        // 与批量读取共用同一套校验：拒绝 /sys、/proc 之外的路径以及换行/竖线/空白等行协议注入字符
        if (!KernelPathValidator.isValidReadPath(path)) {
            return null
        }
        val reply = sendCommand("KGET $path") ?: return null
        return when {
            reply.startsWith("OK ") -> unescapeInline(reply.substring(3))
            reply == "ERR enoent" -> ""
            else -> null
        }
    }

    fun readKernelProps(paths: List<String>): List<String?>? {
        if (paths.isEmpty() || paths.size > 32) return null
        if (paths.any { !KernelPathValidator.isValidReadPath(it) }) return null
        val reply = sendCommand("KGETM2 " + paths.joinToString("|")) ?: return null
        if (!reply.startsWith("OK ")) return null
        return reply.substring(3).split('\t').map { field ->
            when {
                field.startsWith("+") -> unescapeInline(field.substring(1))
                field == "-" -> ""
                field == "!" -> null
                else -> return null
            }
        }
    }

    private fun unescapeInline(value: String): String {
        if (!value.contains('\\')) return value
        val sb = StringBuilder(value.length)
        var i = 0
        while (i < value.length) {
            val ch = value[i]
            if (ch == '\\' && i + 1 < value.length) {
                when (value[i + 1]) {
                    'n' -> {
                        sb.append('\n')
                        i += 2
                    }
                    't' -> {
                        sb.append('\t')
                        i += 2
                    }
                    '\\' -> {
                        sb.append('\\')
                        i += 2
                    }
                    else -> {
                        sb.append(ch)
                        i++
                    }
                }
            } else {
                sb.append(ch)
                i++
            }
        }
        return sb.toString()
    }
}
