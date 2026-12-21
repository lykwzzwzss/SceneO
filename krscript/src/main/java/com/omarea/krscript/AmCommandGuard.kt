package com.omarea.krscript

import com.omarea.common.shell.ShellQuote

/**
 * activity 配置以 "am " 开头时，原实现会把整段字符串原样交给 root shell。
 * 这里只接受 "am start"/"am start-activity" 以及白名单参数，并把每个 token 单独做 shell 转义，
 * 其他写法一律 fail-closed，避免页面/快捷方式配置变成任意 root 命令执行。
 */
object AmCommandGuard {
    // 不允许空白、引号、反斜杠、$、反引号、; | & < > ( ) 换行等会改变 shell 语义的字符
    private val SAFE_TOKEN = Regex("^[A-Za-z0-9._/:@?=#%,+~!-]+$")
    private val SUBCOMMANDS = setOf("start", "start-activity")
    private val ALLOWED_FLAGS = setOf(
            "-W", "-D", "-S", "-n", "-a", "-d", "-t", "-c", "-f", "-e",
            "--wait", "--stop",
            "--es", "--ez", "--ei", "--el", "--ef", "--eu",
            "--grant-read-uri-permission", "--grant-write-uri-permission",
            "--activity-clear-top", "--activity-clear-task", "--activity-new-task",
            "--activity-single-top", "--activity-no-history", "--activity-reorder-to-front",
            "--activity-reset-task-if-needed", "--activity-exclude-from-recents",
            "--activity-launched-from-history", "--user"
    )

    /**
     * @return 可以安全交给 shell 的、逐 token 单引号转义后的命令；不合法时返回 null
     */
    @JvmStatic
    fun toSafeCommand(raw: String?): String? {
        if (raw == null) return null
        // 原命令必须是单行；换行/制表符等控制字符一律拒绝（不接受 "am start ...\nreboot" 这类多行写法）
        for (ch in raw) {
            if (ch.code < 0x20 || ch.code == 0x7f) return null
        }
        val text = raw.trim()
        if (text.isEmpty()) return null
        val tokens = text.split(Regex(" +")).filter { it.isNotEmpty() }
        if (tokens.size < 3) return null
        if (tokens[0] != "am") return null
        if (tokens[1] !in SUBCOMMANDS) return null
        for (token in tokens) {
            if (!SAFE_TOKEN.matches(token)) return null
        }
        for (index in 2 until tokens.size) {
            val token = tokens[index]
            if (token.startsWith("-") && token !in ALLOWED_FLAGS) return null
        }
        return tokens.joinToString(" ") { ShellQuote.quote(it) }
    }
}
