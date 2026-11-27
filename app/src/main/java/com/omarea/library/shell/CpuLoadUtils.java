package com.omarea.library.shell;

import android.annotation.SuppressLint;

import com.omarea.common.shell.KernelProrp;

import java.util.HashMap;

/**
 * CPU负载计算器
 */
public class CpuLoadUtils {
    private static String lastCpuState = "";
    private static HashMap<Integer, Double> lastCpuStateMap;
    // lastCpuStateSum 在 getCpuLoadSum() 改为复用 getCpuLoad() 后已无读取方，删除。
    private static long lastCpuStateTime = 0L;

    public CpuLoadUtils() {
        // 原来的构造器里同步做了一次 root 往返（getProp("/proc/stat")）。
        // 而 FragmentHome 把 CpuLoadUtils() 写成字段初始化器，构造发生在主线程，
        // 冷启动未授权时可达秒级阻塞 —— 首帧掉帧 / 转场卡顿。
        // getCpuLoad() 自身已处理 lastCpuState 为空的情况（读一次 → sleep(100) → 再读），
        // 不需要在这里提前预热。
    }

    /** 由两份 /proc/stat 快照计算各核负载。纯函数，便于单测覆盖。
     *
     * 返回 { -1: 整体占用率, 0..N: 各核占用率 }。
     * 关键约定（对应 B2-03）：**采不到数据的核不出现在结果里**，
     * 绝不编造 0%（0% 是合法真实值，调用方无从区分"真闲"与"没采到"）。
     */
    static HashMap<Integer, Double> computeLoads(String prevSnapshot, String curSnapshot) {
        @SuppressLint("UseSparseArrays") HashMap<Integer, Double> loads = new HashMap<>();
        if (prevSnapshot == null || curSnapshot == null || prevSnapshot.isEmpty() || curSnapshot.isEmpty()) {
            return loads;
        }
        String[] curTick = curSnapshot.split("\n");
        String[] prevTick = prevSnapshot.split("\n");

        for (String cpuCurrentTime : curTick) {
            String[] cols1 = cpuCurrentTime.trim().replaceAll(" {2}", " ").split(" ");
            // 至少要 cpu + 4 个时间列才能安全取 cols[4]（idle）
            if (cols1.length < 5 || !cols1[0].startsWith("cpu")) {
                continue;
            }
            String[] cols0 = null;
            // 根据前缀匹配上一个时段的cpu时间数据
            for (String cpu : prevTick) {
                // startsWith条件必须加个空格，因为搜索cpu的时候 "cpu0 ..."、"cpu1 ..."等都会匹配
                if (cpu.startsWith(cols1[0] + " ") || cpu.equals(cols1[0])) {
                    String[] candidate = cpu.trim().replaceAll(" {2}", " ").split(" ");
                    if (candidate.length >= 5) {
                        cols0 = candidate;
                    }
                    break;
                }
            }
            if (cols0 == null) {
                // 上一份快照里没有这个核，无法做差，跳过而不是编造 0%
                continue;
            }
            try {
                long total1 = totalTime(cols1);
                long idel1 = Long.parseLong(cols1[4]);
                long total0 = totalTime(cols0);
                long idel0 = Long.parseLong(cols0[4]);
                long timePoor = total1 - total0;
                int index = cpuIndex(cols1);
                if (timePoor <= 0) {
                    // 采样间隔为 0 = 该核刚上线/离线；
                    // 为负 = 计数器回绕或快照错位。两种情况都没有可信数据。
                    // 原来只判 ==0，负值时把负分母带进除法，
                    // 会算出 600% 这类越界值（再被钳到 100，等于谎报满载）。
                    continue;
                }
                long idelTimePoor = idel1 - idel0;
                if (idelTimePoor < 1) {
                    loads.put(index, 100d);
                } else {
                    double load = 100 - (idelTimePoor * 100.0 / timePoor);
                    // 计时器回绕/快照错位时可能算出界，钳到合法区间
                    loads.put(index, Math.max(0d, Math.min(100d, load)));
                }
            } catch (NumberFormatException ignored) {
                // 单个核解析失败不影响其它核
            }
        }
        return loads;
    }

    private static int cpuIndex(String[] cols) {
        if ("cpu".equals(cols[0])) {
            return -1;
        }
        return Integer.parseInt(cols[0].substring(3));
    }

    private static long totalTime(String[] cols) {
        long totalTime = 0;
        for (int i = 1; i < cols.length; i++) {
            totalTime += Long.parseLong(cols[i]);
        }
        return totalTime;
    }


    // 返回数据如： { -1: 50.5, 0: 80.9, 1: 75.5 ... },  -1 表示所有核心的整体利用率，0~7则为正常的cpu序号
    public synchronized HashMap<Integer, Double> getCpuLoad() {
        if (lastCpuStateMap != null && System.currentTimeMillis() - lastCpuStateTime < 500) {
            return lastCpuStateMap;
        }

        @SuppressLint("UseSparseArrays") HashMap<Integer, Double> loads = new HashMap<>();
        String times = UnixDaemonClient.INSTANCE.readSysfs("/proc/stat");
        if (times == null || times.isEmpty()) {
            times = KernelProrp.INSTANCE.getProp("/proc/stat", "^cpu");
        }
        if (!times.equals("error") && times.startsWith("cpu")) {
            try {
                if (lastCpuState.isEmpty()) {
                    lastCpuState = times;
                    Thread.sleep(100);
                    return getCpuLoad();
                } else {
                    HashMap<Integer, Double> computed = computeLoads(lastCpuState, times);
                    loads.putAll(computed);
                    lastCpuState = times;
                    // 缓存状态以优化性能
                    lastCpuStateTime = System.currentTimeMillis();
                    lastCpuStateMap = loads;
                    return loads;
                }
            } catch (Exception ex) {
                return fail();
            }
        } else {
            return fail();
        }
    }

    /**
     * 读取失败时的返回值。
     * 原来直接 return 一个空 HashMap，而调用方（FloatFpsWatch / FragmentHome）
     * 用的是 loads.getValue(-1)，空 map 会抛 NoSuchElementException ——
     * 调用侧写的 `?: -1.0` 兜不住（getValue 是抛异常而不是返回 null）。
     * 而 FloatFpsWatch.updateInfo() 外层没有 try，异常会从 TimerTask.run()
     * 一路冒到 CrashHandler（GLOBAL_SPF_AUTO_EXIT 默认 true）→ 进程自杀。
     * 这里统一塞入 -1 哨兵，保持"读不到就返回 -1"的约定。
     */
    private static HashMap<Integer, Double> fail() {
        @SuppressLint("UseSparseArrays") HashMap<Integer, Double> loads = new HashMap<>();
        loads.put(-1, -1d);
        return loads;
    }

    /**
     * 整体 CPU 占用率（-1 表示读取失败）。
     *
     * 原先这里自己实现了一套解析，但成功分支只回写 lastCpuStateSum，
     * 从不更新 lastCpuStateMap / lastCpuStateTime，导致顶部那个 500ms 缓存判断
     * 只有在 getCpuLoad() 恰好在 500ms 内被调用过时才可能命中。
     * 而悬浮窗里 getCpuLoadSum 与 getCpuLoad 是紧挨着调用的，
     * 于是每次都各读一次 /proc/stat（两次独立 root 往返）。
     *
     * 现在直接复用 getCpuLoad()：既共享它的 500ms 缓存，也不再有第二套解析逻辑。
     */
    public Double getCpuLoadSum() {
        HashMap<Integer, Double> loads = getCpuLoad();
        if (loads != null && loads.containsKey(-1)) {
            return loads.get(-1);
        }
        return -1d;
    }
}
