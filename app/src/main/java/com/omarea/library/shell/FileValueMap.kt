package com.omarea.library.shell

import com.omarea.common.shell.KeepShellPublic

class FileValueMap {
    fun mapFileValue(dir: String): HashMap<String, String> {
        val hashMap = HashMap<String, String>()

        // 路径必须加引号，否则含空格等字符的目录会让整段脚本语义错乱
        val cmds = StringBuilder("if [[ -e \"$dir\" ]]; then\n")
        cmds.append("cd \"$dir\"\n")
        // 不能用 for item in `ls`：命令替换是按空白分词的，文件名含空格时
        // "a b" 会变成两个 item，键值对被拆坏。用 * 通配并对 $item 全部加引号。
        // cat 加上 2>/dev/null，避免个别节点不可读时把错误信息混进值里。
        cmds.append("for item in *\n" +
                "do\n" +
                "\tif [[ -f \"\$item\" ]] then\n" +
                "\t\techo \"\$item:`cat \"\$item\" 2>/dev/null`\"\n" +
                "\t\techo '----'\n" +
                "\tfi\n" +
                "done\n")
        cmds.append("\nfi\n")
        val content = KeepShellPublic.doCmdSync(cmds.toString())
        if (content != "error") {
            val rows = content.split("----")
            for (row in rows) {
                val item = row.trim()
                if (!item.isEmpty() && item.indexOf(":") > -1) {
                    val end = item.indexOf(":")
                    val name = item.substring(0, end)
                    if (end < item.length - 1) {
                        val value = item.substring(end + 1)
                        hashMap.put(name, value)
                    } else {
                        hashMap.put(name, "")
                    }
                }
            }
        }

        return hashMap
    }
}