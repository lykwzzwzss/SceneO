package com.omarea.krscript.ui

import android.content.Context
import com.omarea.krscript.executor.ScriptEnvironmen
import com.omarea.krscript.model.PageMenuOption
import com.omarea.krscript.model.PageNode

class PageMenuLoader(private val applicationContext: Context, private val pageNode: PageNode) {
    private var menuOptions:ArrayList<PageMenuOption>? = null;

    fun load (): ArrayList<PageMenuOption>? {
        pageNode.run {
            if (menuOptions == null) {
                pageNode.run {
                    if (pageMenuOptionsSh.isNotEmpty()) {
                        val result = ScriptEnvironmen.executeResultRoot(applicationContext, pageMenuOptionsSh, this)
                        if (result != "error") {
                            val options = ArrayList<PageMenuOption>()
                            val items = result.split("\n")
                            for (item in items) {
                                if (item.isBlank()) continue
                                val option = PageMenuOption(pageConfigPath)
                                if (item.contains("|")) {
                                    item.split("|").run {
                                        option.key = this[0]
                                        option.title = if (this.size > 1) this[1] else this[0]
                                    }
                                } else {
                                    option.key = item
                                    option.title = item
                                }
                                options.add(option)
                            }
                            menuOptions = options
                        }
                    } else if (pageMenuOptions != null) {
                        menuOptions = pageMenuOptions
                    }
                }
            }
        }

        return menuOptions
    }
}