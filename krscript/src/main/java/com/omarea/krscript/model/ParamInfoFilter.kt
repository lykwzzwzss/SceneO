package com.omarea.krscript.model

import android.text.InputFilter
import android.text.Spanned
import java.util.regex.Pattern

class ParamInfoFilter(private val paramInfo: ActionParamInfo) : InputFilter {
    override fun filter(source: CharSequence?, start: Int, end: Int, dest: Spanned, dstart: Int, dend: Int): CharSequence? {
        // 之前只在 keep <= 0 时拒绝：当本次写入长度超过剩余额度时返回 null（全部接受），
        // 会直接突破 maxLength；现在按剩余额度截断，仍超出则只保留可写入的前缀
        val limited = limitSource(source, dest.length, dend - dstart, paramInfo.maxLength)
        if (limited == null || limited.isEmpty()) {
            return limited
        }

        val type = paramInfo.type
        if (!type.isNullOrEmpty()) {
            val text = limited.toString()
            if (type == "int") {
                val regex = Pattern.compile("^[0-9]{0,}$")
                if (!regex.matcher(text).matches()) {
                    return ""
                }
            } else if (type == "number") {
                val regex = Pattern.compile("^[\\-.,0-9]{0,}$")
                if (!regex.matcher(text).matches()) {
                    return ""
                }
            }
        }
        return limited
    }

    companion object {
        /**
         * 计算本次插入允许保留的内容。
         * @param source 即将插入的文本（删除时为 null）
         * @param destLength 修改后（不含本次插入）的目标文本长度
         * @param replacedLength 本次被替换掉的长度
         * @param maxLength 最大长度，< 0 表示不限制
         * @return null/原样表示不限制；空串表示拒绝；否则为需要截断后的插入内容
         */
        @JvmStatic
        fun limitSource(source: CharSequence?, destLength: Int, replacedLength: Int, maxLength: Int): CharSequence? {
            if (source == null || maxLength < 0) {
                return source
            }
            val keep = maxLength - (destLength - replacedLength)
            if (keep <= 0) {
                return ""
            }
            return if (source.length > keep) source.subSequence(0, keep) else source
        }
    }
}
