package com.omarea.ui.fps

/**
 * 多维静止画面分类器（方案 1 + 方案 2 联合判定）：
 * 1. 优先信任 SurfaceFlinger Layer 的零帧判定（isIdleFlag == 1），除非同时伴随高负载卡死；
 * 2. 回退/旧记录使用 FPS + CPU/GPU 负载联合判定，区分“低负载静止”与“高负载真卡死”；
 * 3. 上下文尖刺保护：高帧率渲染中途的 1 秒孤立掉帧不误判为静止。
 */
object FpsIdleClassifier {

    fun classify(
        fpsList: List<Float>,
        cpuLoadList: List<Float>,
        gpuLoadList: List<Float>,
        layerIdleFlags: List<Int>
    ): BooleanArray {
        val n = fpsList.size
        val result = BooleanArray(n)
        if (n == 0) return result

        for (i in 0 until n) {
            val fps = fpsList[i]
            val cpu = cpuLoadList.getOrNull(i) ?: -1f
            val gpu = gpuLoadList.getOrNull(i) ?: -1f
            val layerFlag = layerIdleFlags.getOrNull(i) ?: -1

            // 高负载真卡死保护：CPU >= 55% 或 GPU >= 35% 说明正在高负荷渲染/卡顿，不是静止画面
            val isHeavyLoad = (cpu >= 55f) || (gpu >= 35f)

            result[i] = when {
                isHeavyLoad -> false
                layerFlag == 1 -> true
                layerFlag == 0 && fps >= 5f -> false
                fps < 5f -> true
                fps < 15f && (gpu in 0f..10f) && (cpu in 0f..22f) -> true
                else -> false
            }
        }

        // 上下文尖刺保护：前后都在高帧率(>=30fps)活跃渲染，中间孤立 1 秒掉帧视为瞬时卡顿而非静止
        for (i in 1 until n - 1) {
            if (result[i] && !result[i - 1] && !result[i + 1]) {
                if (fpsList[i - 1] >= 30f && fpsList[i + 1] >= 30f) {
                    val layerFlag = layerIdleFlags.getOrNull(i) ?: -1
                    // 即便是图层 1 秒未出帧，前后都在 30+fps 跑也更像瞬间卡顿/切场景加载
                    if (layerFlag != 1 || (cpuLoadList.getOrNull(i) ?: 0f) >= 20f || (gpuLoadList.getOrNull(i) ?: 0f) >= 10f) {
                        result[i] = false
                    }
                }
            }
        }

        return result
    }
}
