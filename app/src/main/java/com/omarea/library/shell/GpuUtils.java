package com.omarea.library.shell;

import com.omarea.common.shell.KeepShellPublic;
import com.omarea.common.shell.KernelProrp;
import com.omarea.common.shell.RootFile;
import com.omarea.model.CpuStatus;

import java.io.File;
import java.util.ArrayList;

public class GpuUtils {
    private static String GPU_LOAD_PATH = null;
    private static String GPU_FREQ_CMD = null;

    private static String GPU_MEMORY_CMD = null;
    private static String GPU_MEMORY_CMD1 = "cat /proc/mali/memory_usage | grep \"Total\" | cut -f2 -d \"(\" | cut -f1 -d \" \"";
    private static String GPU_MEMORY_CMD2 = null;

    // 这些字段被多个 TimerTask 线程（FloatMonitorMini:137、FloatFpsWatch:330）
    // 并发惰性初始化，原先是纯 check-then-set 且无任何可见性保证，
    // 一个线程可能看到"分支已定但内容未写"的中间态，
    // 从而把 Adreno 当 Mali 处理，且该错误会持续到进程结束。
    private static volatile String platform;
    private static volatile boolean kgsGM = true;
    private static volatile Boolean $isAdrenoGPU = null;
    private static volatile Boolean $isMaliGPU = null;
    private static String gpuParamsDirAdreno = "/sys/class/kgsl/kgsl-3d0";
    private static String gpuParamsDirMali = "/sys/class/devfreq/gpufreq";
    private static volatile String gpuParamsDir = null;

    private static boolean isMTK() {
        if (platform == null) {
            platform = new PlatformUtils().getCPUName();
        }
        return platform.startsWith("mt");
    }

    public static String getMemoryUsage() {
        // MTK cat /proc/mali/memory_usage | grep "Total" | cut -f2 -d "(" | cut -f1 -d " "
        if (isMTK()) {
            String bytes = KeepShellPublic.INSTANCE.doCmdSync(GPU_MEMORY_CMD1);
            try {
                return (Long.parseLong(bytes) / 1024 / 1024) + "MB";
            } catch (Exception ex) {
                return "?MB";
            }
        } else if (kgsGM) {
            // /sys/devices/virtual/kgsl/kgsl/page_alloc
            String bytes = KeepShellPublic.INSTANCE.doCmdSync("cat /sys/devices/virtual/kgsl/kgsl/page_alloc");
            try {
                long b = (Long.parseLong(bytes));
                return (b / 1024 / 1024) + "MB";
            } catch (Exception ex) {
                // 只在"节点确实不存在"时才永久关闭；瞬时失败（su 忙 / doCmdSync 返回 "error"）
                // 不该把本进程后续所有 GPU 显存读取一并废掉。
                if (!RootFile.INSTANCE.fileExists("/sys/devices/virtual/kgsl/kgsl/page_alloc")) {
                    kgsGM = false;
                }
            }
        }
        return null;
    }

    public static String getGpuFreq() {
        if (GPU_FREQ_CMD == null) {
            String path1 = getGpuParamsDir() + "/cur_freq"; // 骁龙
            String path2 = "/sys/kernel/gpu/gpu_clock";
            String path3 = "/sys/kernel/debug/ged/hal/current_freqency"; // 天玑820
            String path4 = "/sys/kernel/ged/hal/current_freqency"; // 天玑1200
            if (RootFile.INSTANCE.fileExists(path1)) {
                GPU_FREQ_CMD = "cat " + path1;
            } else if (RootFile.INSTANCE.fileExists(path2)) {
                GPU_FREQ_CMD = "cat " + path2;
            } else if (RootFile.INSTANCE.fileExists(path3)) {
                // 天玑820
                GPU_FREQ_CMD = "echo $((`cat /sys/kernel/debug/ged/hal/current_freqency | cut -f2 -d ' '` / 1000))";
            } else if (RootFile.INSTANCE.fileExists(path4)) {
                // 天玑1200
                GPU_FREQ_CMD = "echo $((`cat /sys/kernel/ged/hal/current_freqency | cut -f2 -d ' '` / 1000))";
            } else {
                GPU_FREQ_CMD = "";
            }
        }

        if (GPU_FREQ_CMD.isEmpty()) {
            return "";
        } else {
            String freq = KeepShellPublic.INSTANCE.doCmdSync(GPU_FREQ_CMD);
            // doCmdSync 失败返回哨兵 "error"（5 个字符），正好短于下面的 6 字符裁剪阈值，
            // 会被原样返回给 UI —— 首页/悬浮窗显示 "errorMhz"。
            if (freq == null || "error".equals(freq)) {
                return "";
            }
            if (freq.length() > 6) {
                return freq.substring(0, freq.length() - 6);
            }
            return freq;
        }
    }

    public static int getGpuLoad() {
        if (GPU_LOAD_PATH == null) {
            String[] paths = new String[]{
                    // 旧骁龙
                    "/sys/kernel/gpu/gpu_busy",
                    // 骁龙
                    "/sys/class/kgsl/kgsl-3d0/devfreq/gpu_load",
                    "/sys/class/kgsl/kgsl-3d0/gpu_busy_percentage",
                    "/sys/class/kgsl/kgsl-3d0/gpuload",

                    "/sys/class/devfreq/gpufreq/mali_ondemand/utilisation", // 麒麟
                    "/sys/kernel/debug/ged/hal/gpu_utilization", // 天玑820（cat /sys/kernel/debug/ged/hal/gpu_utilization | cut -f1 -d ' '）
                    "/sys/kernel/ged/hal/gpu_utilization", // 天玑1100 1200（cat /sys/kernel/ged/hal/gpu_utilization | cut -f1 -d ' '）
                    "/sys/module/ged/parameters/gpu_loading" // 天玑820 数值比较好看，但是值经常为0，莫名其妙
            };
            GPU_LOAD_PATH = "";
            for (String path : paths) {
                if (RootFile.INSTANCE.fileExists(path)) {
                    GPU_LOAD_PATH = path;
                    break;
                }
            }
        }

        if (GPU_LOAD_PATH.equals("")) {
            return -1;
        } else {
            String load = KernelProrp.INSTANCE.getProp(GPU_LOAD_PATH);
            try {
                return Integer.parseInt(load.replace("%", "").trim().split(" ")[0]);
            } catch (Exception ex) {
                return -1;
            }
        }
    }

    public static String[] getAvailableFreqs() {
        String freqs = KernelProrp.INSTANCE.getProp(getGpuParamsDir() + "/available_frequencies");
        return freqs.isEmpty() ? (new String[]{}) : freqs.split("[ ]+");
    }

    // Adreno /sys/class/kgsl/kgsl-3d0/freq_table_mhz
    public static String[] getFreqTableMhz() {
        if (isAdrenoGPU()) {
            String freqs = KernelProrp.INSTANCE.getProp(gpuParamsDirAdreno + "/freq_table_mhz");
            if (!freqs.isEmpty()) {
                return freqs.split("[ ]+");
            }
        }
        return new String[]{};
    }

    public static boolean supported() {
        return isAdrenoGPU() || isMaliGPU();
    }

    public static boolean isAdrenoGPU() {
        if ($isAdrenoGPU == null) {
            $isAdrenoGPU = new File(gpuParamsDirAdreno).exists() || RootFile.INSTANCE.dirExists(gpuParamsDirAdreno);
        }
        return $isAdrenoGPU;
    }

    private static boolean isMaliGPU() {
        if ($isMaliGPU == null) {
            $isMaliGPU = new File(gpuParamsDirMali).exists() || RootFile.INSTANCE.dirExists(gpuParamsDirMali);
        }
        return $isMaliGPU;
    }

    private static String getGpuParamsDir() {
        if (gpuParamsDir == null) {
            if (isAdrenoGPU()) {
                gpuParamsDir = gpuParamsDirAdreno + "/devfreq";
            } else if (isMaliGPU()) {
                gpuParamsDir = gpuParamsDirMali;
            } else {
                gpuParamsDir = "";
            }
        }
        return gpuParamsDir;
    }

    /**
     * 写 sysfs 节点并回读校验。
     *
     * 原来的 setMinFreq / setMaxFreq / setGovernor / setAdrenoGPU* 都是
     * "chmod + echo" 两条命令且完全不看返回值，写失败时 UI 仍显示"已设置"，
     * 要到下次读回才发现没生效。
     * 这里统一走 ( 写入 && 回读比对 ) && echo OK 的模式，
     * 与 CpuFrequencyUtils.writeFrequency / SwapUtils.setVmParameter 保持一致。
     *
     * @return 是否确认写入成功
     */
    private static boolean writeAndVerify(String path, String value) {
        if (value == null || value.isEmpty()) {
            return false;
        }
        // 值只允许数字/字母/下划线/空格/短横线，避免命令注入
        if (!value.matches("[A-Za-z0-9_ .-]+")) {
            return false;
        }
        // 写入后在同一条 shell 里把节点读回来，由 Java 侧比对，
        // 避免在 $( ) 里再嵌一层引号（可读性差、后续改动容易改坏）。
        String cmd = "chmod 0664 \"" + path + "\" 2>/dev/null; "
                + "echo \"" + value + "\" > \"" + path + "\" 2>/dev/null; "
                + "cat \"" + path + "\" 2>/dev/null";
        String result = KeepShellPublic.INSTANCE.doCmdSync(cmd);
        if (result == null || "error".equals(result)) {
            return false;
        }
        return result.trim().equals(value);
    }

    public static String[] getGovernors() {
        String g = KernelProrp.INSTANCE.getProp(getGpuParamsDir() + "/available_governors");
        return g.isEmpty() ? (new String[]{}) : g.split("[ ]+");
    }

    public static String getMinFreq() {
        return KernelProrp.INSTANCE.getProp(getGpuParamsDir() + "/min_freq");
    }

    public static boolean setMinFreq(String value) {
        return writeAndVerify(getGpuParamsDir() + "/min_freq", value);
    }

    public static String getMaxFreq() {
        return KernelProrp.INSTANCE.getProp(getGpuParamsDir() + "/max_freq");
    }

    public static boolean setMaxFreq(String value) {
        return writeAndVerify(getGpuParamsDir() + "/max_freq", value);
    }

    public static String getGovernor() {
        return KernelProrp.INSTANCE.getProp(getGpuParamsDir() + "/governor");
    }

    public static boolean setGovernor(String value) {
        return writeAndVerify(getGpuParamsDir() + "/governor", value);
    }

    // #region Adreno GPU Power Level
    public static String getAdrenoGPUMinPowerLevel() {
        return KernelProrp.INSTANCE.getProp("/sys/class/kgsl/kgsl-3d0/min_pwrlevel");
    }

    public static boolean setAdrenoGPUMinPowerLevel(String value) {
        return writeAndVerify("/sys/class/kgsl/kgsl-3d0/min_pwrlevel", value);
    }

    public static String getAdrenoGPUMaxPowerLevel() {
        return KernelProrp.INSTANCE.getProp("/sys/class/kgsl/kgsl-3d0/max_pwrlevel");
    }

    public static boolean setAdrenoGPUMaxPowerLevel(String value) {
        return writeAndVerify("/sys/class/kgsl/kgsl-3d0/max_pwrlevel", value);
    }

    public static String getAdrenoGPUDefaultPowerLevel() {
        return KernelProrp.INSTANCE.getProp("/sys/class/kgsl/kgsl-3d0/default_pwrlevel");
    }

    public static boolean setAdrenoGPUDefaultPowerLevel(String value) {
        return writeAndVerify("/sys/class/kgsl/kgsl-3d0/default_pwrlevel", value);
    }

    public static String[] getAdrenoGPUPowerLevels() {
        String leves = KernelProrp.INSTANCE.getProp("/sys/class/kgsl/kgsl-3d0/num_pwrlevels");
        try {
            int max = Integer.parseInt(leves);
            ArrayList<String> arr = new ArrayList<>();
            for (int i = 0; i < max; i++) {
                arr.add("" + i);
            }
            return arr.toArray(new String[0]);
        } catch (Exception ignored) {
        }
        return new String[]{};
    }
    // #endregion Adreno GPU Power Level

    public static ArrayList<String> buildSetAdrenoGPUParams(CpuStatus cpuState) {
        ArrayList<String> commands = new ArrayList<>();
        // governor
        if (!cpuState.adrenoGovernor.equals("")) {
            commands.add("chmod 0664 " + getGpuParamsDir() + "/governor;");
            commands.add("echo " + cpuState.adrenoGovernor + " > " + getGpuParamsDir() + "/governor;");
        }
        // min feq
        if (!cpuState.adrenoMinFreq.equals("")) {
            commands.add("chmod 0664 " + getGpuParamsDir() + "/min_freq;");
            commands.add("echo " + cpuState.adrenoMinFreq + " > " + getGpuParamsDir() + "/min_freq;");
        }
        // max freq
        if (!cpuState.adrenoMaxFreq.equals("")) {
            commands.add("chmod 0664 " + getGpuParamsDir() + "/max_freq;");
            commands.add("echo " + cpuState.adrenoMaxFreq + " > " + getGpuParamsDir() + "/max_freq;");
        }

        // min power level
        if (!cpuState.adrenoMinPL.equals("")) {
            commands.add("chmod 0664 /sys/class/kgsl/kgsl-3d0/min_pwrlevel;");
            commands.add("echo " + cpuState.adrenoMinPL + " > /sys/class/kgsl/kgsl-3d0/min_pwrlevel;");
        }
        // max power level
        if (!cpuState.adrenoMaxPL.equals("")) {
            commands.add("chmod 0664 /sys/class/kgsl/kgsl-3d0/max_pwrlevel;");
            commands.add("echo " + cpuState.adrenoMaxPL + " > /sys/class/kgsl/kgsl-3d0/max_pwrlevel;");
        }
        // default power level
        if (!cpuState.adrenoDefaultPL.equals("")) {
            commands.add("chmod 0664 /sys/class/kgsl/kgsl-3d0/default_pwrlevel;");
            commands.add("echo " + cpuState.adrenoDefaultPL + " > /sys/class/kgsl/kgsl-3d0/default_pwrlevel;");
        }
        return commands;
    }
}
