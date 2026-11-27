package com.omarea.common.shared

import android.content.Context
import java.nio.charset.Charset

object RawText {
    fun getRawText(context: Context, id: Int): String {
        return try {
            context.resources.openRawResource(id).use { stream ->
                String(stream.readBytes(), Charset.defaultCharset())
                    .replace(Regex("\r\n"), "\n")
                    .replace(Regex("\r\t"), "\t")
                    .replace(Regex("\r"), "\n")
            }
        } catch (ex: Exception) {
            ""
        }
    }
}
