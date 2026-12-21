package com.omarea.common.shell

/** 将任意字符串安全地转换为 POSIX shell 单引号字面量。 */
object ShellQuote {
    @JvmStatic
    fun quote(value: String): String = "'" + value.replace("'", "'\\''") + "'"
}
