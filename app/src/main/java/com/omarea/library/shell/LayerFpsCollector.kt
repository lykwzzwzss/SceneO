package com.omarea.library.shell

import com.omarea.common.shell.KeepShell

/**
 * 基于 `dumpsys SurfaceFlinger --latency <Layer>` 的前台应用图层帧率与卡顿采集器。
 * 相比整屏 measured_fps / 1013：
 * 1. 只统计前台 App 自己的绘制图层，完全免疫悬浮窗/状态栏刷新干扰；
 * 2. 图层无新帧入队时可 100% 判定为静止画面（isIdle = true）；
 * 3. 基于纳秒级 actualPresentTime 间隔可直接统计真实 Jank（掉帧卡顿）次数。
 */
class LayerFpsCollector(private val keepShell: KeepShell) {

    data class LayerSample(
        val fps: Float,
        val isIdle: Boolean,
        val jankCount: Int,
        val valid: Boolean
    )

    private var cachedPkg: String? = null
    private var cachedLayer: String? = null
    private var lastResolveTimeMs: Long = 0L
    private var lastPresentTimeNs: Long = 0L
    private var lastPollTimeNs: Long = 0L
    private var consecutiveEmptyCount: Int = 0

    /**
     * 重置代数。sample() 在锁内做 1~2 次 root 往返（doCmdSync 没有读超时），
     * 而 reset() 由 UI 线程调用（FloatFpsWatch 的开始/停止录制），
     * 若 reset() 去抢同一把锁，UI 线程就会被 su 往返卡住 → 人为制造 ANR。
     * 因此 reset() 不取锁，只递增一个 volatile 代数；
     * sample() 在下次进入锁内时发现代数变化，再做真正的清零。
     */
    @Volatile
    private var resetGeneration: Long = 0L

    /** 已处理到的重置代数，只在 sample() 的锁内读写。 */
    private var observedGeneration: Long = 0L

    fun reset() {
        resetGeneration++
    }

    /** 真正清零字段。调用方必须持有 this 的锁。 */
    private fun clearState() {
        cachedPkg = null
        cachedLayer = null
        lastResolveTimeMs = 0L
        lastPresentTimeNs = 0L
        lastPollTimeNs = 0L
        consecutiveEmptyCount = 0
    }

    /**
     * 采集当前前台包名对应图层的 FPS、是否静止、Jank 次数。
     * 若无法定位图层或系统不支持，返回 valid = false，调用方可无缝回退到内核 measured_fps。
     */
    // sample() 由 TimerTask 线程调用、reset() 由 UI 线程调用，
    // 下面 6 个可变字段两边都读写且无任何同步。
    // 不加以保护时，一次 reset 插进 sample 的中间会造成
    // "缓存层名已清但 lastPresentTimeNs 未清"之类的错配，
    // 进而算出错误的 fps / 虚假的静止判定。
    @Synchronized
    fun sample(packageName: String?): LayerSample {
        // 先把期间累积的 reset 请求落地（见 resetGeneration 的说明）
        if (observedGeneration != resetGeneration) {
            observedGeneration = resetGeneration
            clearState()
        }

        if (packageName.isNullOrEmpty() || packageName == "android") {
            clearState()
            return LayerSample(0f, false, 0, false)
        }

        val nowMs = System.currentTimeMillis()
        if (packageName != cachedPkg) {
            cachedPkg = packageName
            cachedLayer = null
            lastPresentTimeNs = 0L
            lastPollTimeNs = 0L
            consecutiveEmptyCount = 0
        }

        if (cachedLayer.isNullOrEmpty() && nowMs - lastResolveTimeMs >= 3000L) {
            cachedLayer = resolveTargetLayer(packageName)
            lastResolveTimeMs = nowMs
            lastPresentTimeNs = 0L
            lastPollTimeNs = 0L
        } else if (!cachedLayer.isNullOrEmpty() && consecutiveEmptyCount >= 5 && nowMs - lastResolveTimeMs >= 5000L) {
            // 页面切换（如从游戏大厅切入战斗 SurfaceView）时重新定位活跃图层
            val refreshed = resolveTargetLayer(packageName)
            lastResolveTimeMs = nowMs
            if (!refreshed.isNullOrEmpty() && refreshed != cachedLayer) {
                cachedLayer = refreshed
                lastPresentTimeNs = 0L
                lastPollTimeNs = 0L
                consecutiveEmptyCount = 0
            }
        }

        val layer = cachedLayer ?: return LayerSample(0f, false, 0, false)
        val safeLayer = layer.replace("'", "")
        val raw = keepShell.doCmdSync("dumpsys SurfaceFlinger --latency '$safeLayer'")
        if (raw.isBlank() || raw == "error") {
            consecutiveEmptyCount++
            return LayerSample(0f, false, 0, false)
        }

        val lines = raw.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        if (lines.isEmpty()) {
            consecutiveEmptyCount++
            return LayerSample(0f, false, 0, false)
        }

        val refreshPeriodNs = lines[0].toLongOrNull() ?: return LayerSample(0f, false, 0, false)
        if (refreshPeriodNs <= 0L) {
            return LayerSample(0f, false, 0, false)
        }

        val presentTimes = ArrayList<Long>(lines.size)
        for (i in 1 until lines.size) {
            val parts = lines[i].split('\t')
            if (parts.size < 2) continue
            val actualPresent = parts[1].toLongOrNull() ?: continue
            if (actualPresent <= 0L || actualPresent == Long.MAX_VALUE) continue
            presentTimes.add(actualPresent)
        }

        if (presentTimes.isEmpty()) {
            // 图层存在但从未有帧记录（可能选到了空容器层）
            consecutiveEmptyCount++
            return LayerSample(0f, false, 0, false)
        }

        presentTimes.sort()
        val nowNs = System.nanoTime()

        // 首次采样只建立基准时间戳，不把历史缓冲区里的旧帧算进当前 1 秒
        if (lastPresentTimeNs <= 0L || lastPollTimeNs <= 0L) {
            lastPresentTimeNs = presentTimes.last()
            lastPollTimeNs = nowNs
            consecutiveEmptyCount = 0
            return LayerSample(0f, false, 0, false)
        }

        val elapsedSec = ((nowNs - lastPollTimeNs) / 1_000_000_000.0).coerceAtLeast(0.2)
        val newFrames = presentTimes.filter { it > lastPresentTimeNs }

        lastPollTimeNs = nowNs

        if (newFrames.isEmpty()) {
            // 图层有效且曾有帧，本周期内没有任何新帧提交 -> 确认静止画面
            consecutiveEmptyCount++
            return LayerSample(0f, true, 0, true)
        }

        consecutiveEmptyCount = 0
        val maxRefreshFps = (1_000_000_000.0 / refreshPeriodNs).toFloat().coerceIn(30f, 240f)
        val fps = (newFrames.size / elapsedSec).toFloat().coerceIn(0f, maxRefreshFps + 4f)

        // 计算真实 Jank：相邻两帧间隔超过 2.5 倍刷新周期且超过 42ms，同时小于 500ms（排除从静止唤醒的第一帧）
        val jankThresholdNs = maxOf((refreshPeriodNs * 2.5).toLong(), 42_000_000L)
        var jankCount = 0
        var prevTs = lastPresentTimeNs
        for (ts in newFrames) {
            val dt = ts - prevTs
            if (dt in (jankThresholdNs + 1)..500_000_000L) {
                jankCount++
            }
            prevTs = ts
        }

        lastPresentTimeNs = newFrames.last()
        return LayerSample(fps, false, jankCount, true)
    }

    private fun resolveTargetLayer(packageName: String): String? {
        val safePkg = packageName.replace(Regex("[^a-zA-Z0-9._]"), "")
        if (safePkg.isEmpty()) return null

        val raw = keepShell.doCmdSync("dumpsys SurfaceFlinger --list | grep '$safePkg'")
        if (raw.isBlank() || raw == "error") return null

        val blastSurfaceViews = ArrayList<String>()
        val surfaceViews = ArrayList<String>()
        val appWindows = ArrayList<String>()

        raw.lineSequence().forEach { line ->
            val name = extractLayerName(line) ?: return@forEach
            if (!name.contains(safePkg)) return@forEach
            if (isIgnoredLayer(name)) return@forEach

            when {
                name.startsWith("SurfaceView[") && name.contains("(BLAST)") -> blastSurfaceViews.add(name)
                name.startsWith("SurfaceView[") -> surfaceViews.add(name)
                name.startsWith("$safePkg/") -> appWindows.add(name)
            }
        }

        // 游戏优先选 BLAST SurfaceView -> 普通 SurfaceView -> 应用主窗口 Buffer 层
        val candidates = ArrayList<String>()
        candidates.addAll(blastSurfaceViews.asReversed())
        candidates.addAll(surfaceViews.asReversed())
        candidates.addAll(appWindows.asReversed())

        if (candidates.isEmpty()) return null
        if (candidates.size == 1) return candidates[0]

        // 若有多个候选层，优先选缓冲区里已有实际帧数据的层（最多检查前 3 个，避免耗时）
        for (candidate in candidates.take(3)) {
            if (hasFrameData(candidate)) {
                return candidate
            }
        }
        return candidates[0]
    }

    private fun hasFrameData(layer: String): Boolean {
        val safeLayer = layer.replace("'", "")
        val out = keepShell.doCmdSync("dumpsys SurfaceFlinger --latency '$safeLayer' | tail -n 3")
        if (out.isBlank() || out == "error") return false
        return out.lineSequence().any { line ->
            val parts = line.trim().split('\t')
            if (parts.size < 2) false
            else {
                val ts = parts[1].toLongOrNull() ?: 0L
                ts > 0L && ts != Long.MAX_VALUE
            }
        }
    }

    internal fun extractLayerName(rawLine: String): String? {
        val line = rawLine.trim()
        if (line.isEmpty()) return null
        // Android 16+ 格式: RequestedLayerState{<name> parentId=149 ...}
        if (line.startsWith("RequestedLayerState{")) {
            val body = line.removePrefix("RequestedLayerState{").removeSuffix("}")
            val parentIdx = body.indexOf(" parentId=")
            val name = if (parentIdx > 0) body.substring(0, parentIdx) else body
            return name.trim().takeIf { it.isNotEmpty() }
        }
        return line
    }

    internal fun isIgnoredLayer(name: String): Boolean {
        if (name.contains("ActivityRecord{") ||
            name.contains("ActivityRecordInputSink") ||
            name.startsWith("Background for ") ||
            name.startsWith("Bounds for ") ||
            name.contains("animation-leash") ||
            name.startsWith("Splash Screen") ||
            name.startsWith("SnapshotStartingWindow") ||
            name.startsWith("Dim layer") ||
            name.startsWith("Task=")
        ) {
            return true
        }
        // 排除带十六进制前缀的 WindowState 容器层（如 "760dce8 com.pkg/..."）
        if (HEX_WINDOW_PREFIX.containsMatchIn(name)) {
            return true
        }
        return false
    }

    companion object {
        private val HEX_WINDOW_PREFIX = Regex("^[0-9a-fA-F]{5,10}\\s+")
    }
}
