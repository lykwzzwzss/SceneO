package com.omarea.library.shell

import com.omarea.common.shell.KeepShell
import com.omarea.common.shell.KeepShellPublic
import com.omarea.common.shell.RootFile.fileExists

/**
 * 帧率检测
 */
class FpsUtils(private val keepShell: KeepShell = KeepShellPublic.secondaryKeepShell) {
    // 该字段由下方的后台探测线程写入、由采样线程读取（见 :41-60 / :21 / :25），
    // 没有 join 或回调同步，必须 volatile 才能保证写回对其他线程可见。
    @Volatile
    private var fpsFilePath: String? = null
    private var subStrCommand = "| awk '{print \$2}'"

    private var fpsCommand2 = "service call SurfaceFlinger 1013"
    private var lastTime = -1L
    private var lastFrames = -1

    val currentFps: String?
        get() {
            // 优先使用GPU的内核级帧数数据
            if (!fpsFilePath.isNullOrEmpty()) {
                val raw = keepShell.doCmdSync("cat $fpsFilePath $subStrCommand")
                // doCmdSync 失败返回哨兵 "error"，会被悬浮窗原样显示成 "#FPS error"。
                return if (raw == "error") null else raw
            }
            // 如果系统帧率不可用使用GPU的内核级帧数数据
            else if (fpsFilePath == null) {
                when {
                    fileExists("/sys/class/drm/sde-crtc-0/measured_fps") -> {
                        fpsFilePath = "/sys/class/drm/sde-crtc-0/measured_fps"
                    }
                    fileExists("/sys/class/graphics/fb0/measured_fps") -> {
                        fpsFilePath = "/sys/class/graphics/fb0/measured_fps"
                        subStrCommand = ""
                    }
                    else -> {
                        fpsFilePath = ""
                        // 原来这里 new 了一个独立的 KeepShell（即新开一个 su 进程），
                        // 而 tryExit() 只在 try 的末行执行 —— 两条 find 任一抛异常时
                        // su 进程与管道就永久驻留了。
                        // 改为复用全局实例：不再新建进程，也就不需要 tryExit()。
                        val shell = KeepShellPublic.secondaryKeepShell
                        Thread(Runnable {
                            try {
                                shell.doCmdSync("find /sys -name measured_fps 2>/dev/null")
                                        .trim { it <= ' ' }.split("\n").filter { it.contains("crtc") }.min()?.run {
                                            fpsFilePath = this
                                        }

                                if (fpsFilePath == null || fpsFilePath == "") {
                                    shell.doCmdSync("find /sys -name fps 2>/dev/null")
                                            .trim { it <= ' ' }.split("\n").filter { it.contains("crtc") }.min()?.run {
                                                fpsFilePath = this
                                            }
                                }
                                if (fpsFilePath == null) {
                                    fpsFilePath = ""
                                }
                            } catch (ex: Exception) {
                                fpsFilePath = ""
                            }
                        }).start()
                    }
                }
            }
            // 使用系统帧率
            else if (fpsCommand2.isNotEmpty()) {
                val result = keepShell.doCmdSync(fpsCommand2).trim()
                if (result != "error" && !result.contains("Parcel")) {
                    fpsCommand2 = ""
                } else {
                    try {
                        val index = result.indexOf("(") + 1
                        val frames = Integer.parseInt(result.substring(index, index + 8), 16)
                        val time = System.currentTimeMillis()
                        var fps = 0F
                        if (lastTime > 0 && lastFrames > 0) {
                            fps = (frames - lastFrames) * 1000.0f / (time - lastTime)
                        }
                        lastFrames = frames
                        lastTime = time
                        return String.format("%.1f", fps)
                    } catch (ex: Exception) {
                        if (!(lastTime > 0 && lastFrames > 0)) {
                            fpsCommand2 = ""
                        }
                    }
                }
            }
            return null
        }

    val fps: Float
        get() {
            val fpsStr = currentFps
            if (fpsStr != null) {
                try {
                    return fpsStr.toFloat()
                } catch (ex: java.lang.Exception) {
                }
            }
            return -0f
        }
}