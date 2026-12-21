package com.omarea.common.shell

/**
 * 操作内核参数节点
 * Created by Hello on 2017/11/01.
 */
object KernelProrp {
    private fun shellQuote(value: String): String = "'" + value.replace("'", "'\"'\"'") + "'"

    /**
     * 获取属性
     * @param propName 属性名称
     * @return
     */
    fun getProp(propName: String): String {
        DaemonKernelClient.readKernelProp(propName)?.let { return it }
        return readFromShell(propName)
    }

    fun getProps(paths: List<String>): List<String> {
        val batch = DaemonKernelClient.readKernelProps(paths)?.takeIf { it.size == paths.size }
        return paths.mapIndexed { index, path ->
            batch?.get(index) ?: readFromShell(path)
        }
    }

    private fun readFromShell(path: String): String {
        val quoted = shellQuote(path)
        return KeepShellPublic.doCmdSync("if [[ -e $quoted ]]; then cat $quoted; fi;")
    }

    fun getProp(propName: String, grep: String): String {
        val content = getProp(propName)
        if (content == "error") return content
        val prefix = if (grep.startsWith("^")) grep.substring(1) else null
        return content.lineSequence()
            .filter { if (prefix != null) it.startsWith(prefix) else it.contains(grep) }
            .joinToString("\n")
    }

    /**
     * 保存属性
     * @param propName 属性名称（要永久保存，请以persist.开头）
     * @param value    属性值,值尽量是简单的数字或字母，避免出现错误
     */
    fun setProp(propName: String, value: String): Boolean {
        val qProp = shellQuote(propName)
        val qVal = shellQuote(value)
        // 直接比较输出是否为 "error" 会把写入失败（空输出）误判为成功；显式回显写入结果
        val result = KeepShellPublic.doCmdSync(
                "chmod 664 $qProp 2>/dev/null\n" +
                "if echo $qVal > $qProp; then echo 1; else echo 0; fi"
        )
        return result.trim() == "1"
    }
}