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
        val qProp = shellQuote(propName)
        return KeepShellPublic.doCmdSync("if [[ -e $qProp ]]; then cat $qProp; fi;")
    }

    fun getProp(propName: String, grep: String): String {
        val qProp = shellQuote(propName)
        val qGrep = shellQuote(grep)
        return KeepShellPublic.doCmdSync("if [[ -e $qProp ]]; then cat $qProp | grep -F $qGrep; fi;")
    }

    /**
     * 保存属性
     * @param propName 属性名称（要永久保存，请以persist.开头）
     * @param value    属性值,值尽量是简单的数字或字母，避免出现错误
     */
    fun setProp(propName: String, value: String): Boolean {
        val qProp = shellQuote(propName)
        val qVal = shellQuote(value)
        return KeepShellPublic.doCmdSync(
                "chmod 664 $qProp 2>/dev/null\n" +
                "echo $qVal > $qProp"
        ) != "error"
    }
}