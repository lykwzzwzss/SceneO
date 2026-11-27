package com.omarea.library.shell

/**
 * 读取处理器平台
 * Created by helloklf on 2017/6/3.
 */

class PlatformUtils {
    companion object {
        // 多个 TimerTask 线程并发读写，必须 volatile
        @Volatile
        private var cpu: String? = null

        // 区分"还没查过"与"查过了但确实是空"：
        // 部分 MTK / 无 root 机型上 ro.board.platform 就是空串，
        // 若只用 cpu.isNullOrEmpty() 判断，每次 getCPUName() 都会回源做一次
        // root 往返，GpuUtils.isMTK() 每轮轮询都踩一次，悬浮窗读数周期性变慢。
        @Volatile
        private var cpuResolved = false

        // 上次失败（"error" 哨兵）的时间戳：失败不能被永久缓存，
        // 但也不应该在 su 抖动期间被每一轮轮询反复重试。
        private const val RETRY_INTERVAL_MS = 10_000L
        @Volatile
        private var lastFailTime = 0L
    }

    //获取CPU型号，如msm8996
    fun getCPUName(): String {
        cpu?.let { return it }
        if (cpuResolved) {
            return ""
        }
        // doCmdSync 失败会返回哨兵字符串 "error"，绝不能进缓存：
        // 否则一次 su 抖动就把平台名永久钉成 "error"，isMTK() 随之永久误判，
        // GPU 显存 / CPU 频率路径全部走错分支（且被 GpuUtils 的 kgsGM 永久关闭放大）。
        // 但失败也不能每轮都重试，加 10 秒退避。
        val now = System.currentTimeMillis()
        if (lastFailTime != 0L && now - lastFailTime < RETRY_INTERVAL_MS) {
            return ""
        }
        val value = PropsUtils.getProp("ro.board.platform")
        if (value == "error") {
            lastFailTime = now
            return ""
        }
        cpuResolved = true
        if (!value.isNullOrEmpty()) {
            cpu = value
            return value
        }
        return ""
    }
}
