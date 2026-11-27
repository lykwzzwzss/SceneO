package com.omarea.library.shell

import android.content.Context

abstract class TripleCacheValue(private val context: Context, private val storageKey: String) {
    // 由多个线程读取（含 TimerTask 与 UI 线程），必须 volatile
    @Volatile
    private var cache: String? = null // 内存缓存

    private val value: String?
        get() {
            // 双重检查 + 加锁：initValue() 通常是 root 往返的耗时操作，
            // 原来无任何同步，并发调用会各自跑一遍（且并发写 SharedPreferences）。
            val cached = cache
            if (cached != null) {
                return cached
            }
            synchronized(this) {
                return loadLocked()
            }
        }

    private fun loadLocked(): String? {
        cache?.let { return it }
        // 磁盘缓存
        val storage = context.getSharedPreferences("TripleCacheValues", Context.MODE_PRIVATE)
        if (!storage.contains(storageKey)) {
            // 重新生成值（通常是耗时操作）
            cache = initValue()
            if (cache?.isNotEmpty() == true) {
                storage.edit().putString(storageKey, cache).apply()
            }
        } else {
            cache = storage.getString(storageKey, "")
        }
        return cache
    }

    abstract fun initValue(): String?

    override fun toString(): String {
        val value = this.value
        return value ?: ""
    }

    public fun toInt(): Int {
        val value = this.value
        if (value.isNullOrEmpty()) {
            return 0
        }
        // SharedPreferences 是持久化的：旧版本残留一条非数字值，
        // 就会在 Fragment 字段初始化器里抛 NumberFormatException，
        // 首页直接起不来。用 toIntOrNull 兜住，1 行成本换掉一个不可恢复的启动崩溃面。
        return value.toIntOrNull() ?: 0
    }
}