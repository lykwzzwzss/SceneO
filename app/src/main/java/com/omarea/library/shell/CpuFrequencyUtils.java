package com.omarea.library.shell;

import com.omarea.common.shell.KeepShellPublic;
import com.omarea.common.shell.KernelProrp;
import com.omarea.model.CpuClusterStatus;
import com.omarea.model.CpuStatus;
import com.omarea.vtools.SceneJNI;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Objects;

public class CpuFrequencyUtils {
    private static String platform;
    private final String cpu_dir = "/sys/devices/system/cpu/cpu0/";
    private final String cpufreq_sys_dir = "/sys/devices/system/cpu/cpu0/cpufreq/";
    private final String scaling_min_freq = cpufreq_sys_dir + "scaling_min_freq";
    private final String scaling_cur_freq = cpufreq_sys_dir + "scaling_cur_freq";
    // private  final  String scaling_cur_freq = cpufreq_sys_dir + "cpuinfo_cur_freq";
    private final String scaling_max_freq = cpufreq_sys_dir + "scaling_max_freq";
    private final String scaling_governor = cpufreq_sys_dir + "scaling_governor";
    // 簇信息是设备级不可变事实，实例化一次即可全局复用。
    // 原来是实例字段，每 new 一个 CpuFrequencyUtil 都要重新读一遍 related_cpus
    //（每个 policy 目录一条 root 往返），FloatFpsWatch 一处就连 new 了两个。
    private static volatile ArrayList<String[]> cpuClusterInfo;
    private static volatile java.util.Set<String> existingOnlineNodes;
    private static final ArrayList<String> clusterPaths = new ArrayList<>();
    private static final String PPM_MIN = "/proc/ppm/policy/hard_userlimit_min_cpu_freq";
    private static final String PPM_MAX = "/proc/ppm/policy/hard_userlimit_max_cpu_freq";
    private SceneJNI JNI = new SceneJNI();
    private int coreCount = -1;

    private boolean isMTK() {
        if (platform == null) {
            platform = new PlatformUtils().getCPUName();
        }
        return platform.startsWith("mt");
    }

    /**
     * cluster 是否可安全用于索引 getClusterInfo() / clusterPaths。
     *
     * 原来这几个 getter 只判了上界（cluster >= size()），负数照样放行，
     * 随后 ArrayList.get(-1) 抛 IndexOutOfBoundsException。
     * setMin/Max/Governor 已经做了双边界，这里补齐 getter 侧的一致性。
     */
    private boolean validCluster(Integer cluster) {
        return cluster != null && cluster >= 0 && cluster < getClusterInfo().size();
    }

    private String getCpuFreqValue(String path) {
        long freqValue = JNI.getKernelPropLong(path);
        if (freqValue > -1) {
            return "" + freqValue;
        }
        return "";
    }

    public String[] getAvailableFrequencies(Integer cluster) {
        if (!validCluster(cluster)) {
            return new String[]{};
        }
        String[] frequencies;
        String available = clusterPaths.get(cluster) + "/scaling_available_frequencies";
        if (new File(available).exists()) {
            frequencies = KernelProrp.INSTANCE.getProp(available).trim().split("\\s+");
            return Arrays.stream(frequencies).filter(CpuFrequencyUtils::validFrequency).toArray(String[]::new);
        } else if (new File("/sys/devices/system/cpu/cpufreq/mp-cpufreq/cluster" + cluster + "_freq_table").exists()) {
            frequencies = KernelProrp.INSTANCE.getProp("/sys/devices/system/cpu/cpufreq/mp-cpufreq/cluster" + cluster + "_freq_table")
                    .split("[ ]+");
            return Arrays.stream(frequencies).filter(CpuFrequencyUtils::validFrequency).toArray(String[]::new);
        } else {
            return new String[]{};
        }
    }

    public String getCurrentMaxFrequency(Integer cluster) {
        if (!validCluster(cluster)) {
            return "";
        }
        return KernelProrp.INSTANCE.getProp(clusterPaths.get(cluster) + "/scaling_max_freq");
    }

    public String getCurrentMaxFrequency(String core) {
        return KernelProrp.INSTANCE.getProp(scaling_max_freq.replace("cpu0", core));
    }

    public String getCurrentFrequency(Integer cluster) {
        if (!validCluster(cluster)) {
            return "";
        }

        return getCpuFreqValue(clusterPaths.get(cluster) + "/scaling_cur_freq");
    }

    public String getCurrentFrequency(String cpu) {
        return getCpuFreqValue(scaling_cur_freq.replace("cpu0", cpu));
    }

    public String getCurrentMinFrequency(Integer cluster) {
        if (!validCluster(cluster)) {
            return "";
        }
        return KernelProrp.INSTANCE.getProp(clusterPaths.get(cluster) + "/scaling_min_freq");
    }

    public String getCurrentMinFrequency(String core) {
        return KernelProrp.INSTANCE.getProp(scaling_min_freq.replace("cpu0", core));
    }

    public String[] getAvailableGovernors(Integer cluster) {
        if (!validCluster(cluster)) {
            return new String[]{};
        }
        return KernelProrp.INSTANCE.getProp(clusterPaths.get(cluster) + "/scaling_available_governors").trim().split("\\s+");
    }

    public String getCurrentScalingGovernor(Integer cluster) {
        if (!validCluster(cluster)) {
            return "";
        }
        return KernelProrp.INSTANCE.getProp(clusterPaths.get(cluster) + "/scaling_governor");
    }

    private String getCurrentScalingGovernor(String core) {
        return KernelProrp.INSTANCE.getProp(scaling_governor.replace("cpu0", core));
    }

    public String getCoreGovernor(int core) {
        String gov = getCurrentScalingGovernor("cpu" + core);
        if (gov == null) {
            return "";
        }
        gov = gov.trim();
        return "error".equals(gov) ? "" : gov;
    }

    public HashMap<String, String> getCurrentScalingGovernorParams(Integer cluster) {
        if (!validCluster(cluster)) {
            return null;
        }
        String cpu = "cpu" + getClusterInfo().get(cluster)[0];
        String governor = getCurrentScalingGovernor(cpu);
        if (governor == null || governor.trim().isEmpty() || "error".equals(governor.trim())) {
            return new HashMap<>();
        }
        governor = governor.trim();
        HashMap<String, String> params = new FileValueMap().mapFileValue(cpu_dir.replace("cpu0", cpu) + "cpufreq/" + governor);
        if (params == null || params.isEmpty()) {
            HashMap<String, String> globalParams = new FileValueMap().mapFileValue("/sys/devices/system/cpu/cpufreq/" + governor);
            if (globalParams != null && !globalParams.isEmpty()) {
                return globalParams;
            }
        }
        return params;
    }

    public HashMap<String, String> getCoregGovernorParams(Integer cluster) {
        String cpu = "cpu" + cluster;
        String governor = getCoreGovernor(cluster);
        if (governor.isEmpty()) {
            return new HashMap<>();
        }
        HashMap<String, String> params = new FileValueMap().mapFileValue(cpu_dir.replace("cpu0", cpu) + "cpufreq/" + governor);
        if (params == null || params.isEmpty()) {
            HashMap<String, String> globalParams = new FileValueMap().mapFileValue("/sys/devices/system/cpu/cpufreq/" + governor);
            if (globalParams != null && !globalParams.isEmpty()) {
                return globalParams;
            }
        }
        return params;
    }

    public boolean setMinFrequency(String minFrequency, Integer cluster) {
        return writeFrequency(cluster, minFrequency, "scaling_min_freq", PPM_MIN);
    }

    /*
    public String getInputBoosterFreq() {
        return KernelProrp.INSTANCE.getProp("/sys/module/cpu_boost/parameters/input_boost_freq");
    }

    public void setInputBoosterFreq(String freqs) {
        ArrayList<String> commands = new ArrayList<>();
        commands.add("chmod 0755 /sys/module/cpu_boost/parameters/input_boost_freq");
        commands.add("echo " + freqs + " > /sys/module/cpu_boost/parameters/input_boost_freq");

        KeepShellPublic.INSTANCE.doCmdSync(commands);
    }

    public String getInputBoosterTime() {
        return KernelProrp.INSTANCE.getProp("/sys/module/cpu_boost/parameters/input_boost_ms");
    }

    public void setInputBoosterTime(String time) {
        ArrayList<String> commands = new ArrayList<>();
        commands.add("chmod 0755 /sys/module/cpu_boost/parameters/input_boost_ms");
        commands.add("echo " + time + " > /sys/module/cpu_boost/parameters/input_boost_ms");

        KeepShellPublic.INSTANCE.doCmdSync(commands);
    }
    */

    public boolean setMaxFrequency(String maxFrequency, Integer cluster) {
        return writeFrequency(cluster, maxFrequency, "scaling_max_freq", PPM_MAX);
    }

    public boolean setGovernor(String governor, Integer cluster) {
        if (cluster < 0 || cluster >= getClusterInfo().size() ||
                governor == null || !governor.matches("[A-Za-z0-9_-]+") ||
                !Arrays.asList(getAvailableGovernors(cluster)).contains(governor)) return false;
        String node = clusterPaths.get(cluster) + "/scaling_governor";
        return writeAndVerify(governor, node, node);
    }

    private boolean writeFrequency(int cluster, String value, String attribute, String vendorNode) {
        if (cluster < 0 || cluster >= getClusterInfo().size() || !validFrequency(value)) return false;
        String node = clusterPaths.get(cluster) + "/" + attribute;
        return "OK".equals(KeepShellPublic.INSTANCE.doCmdSync(
                "(" + frequencyWriteCommand(cluster, value, node, vendorNode) + ") 2>/dev/null && echo OK"));
    }

    private boolean writeAndVerify(String value, String destination, String readback) {
        return "OK".equals(KeepShellPublic.INSTANCE.doCmdSync(
                "(" + verifiedWrite(value, destination, readback, value) + ") 2>/dev/null && echo OK"));
    }

    private String frequencyWriteCommand(int cluster, String value, String node, String vendorNode) {
        String generic = verifiedWrite(value, node, node, value);
        if (!isMTK()) return generic;
        return "(" + generic + ") || ([ -f '" + vendorNode + "' ] && " +
                verifiedWrite(cluster + " " + value, vendorNode, node, value) + ")";
    }

    private String verifiedWrite(String value, String destination, String readback, String expected) {
        return "printf '%s\\n' '" + value + "' > '" + destination +
                "' && [ \"$(cat '" + readback + "')\" = '" + expected + "' ]";
    }

    private static boolean validFrequency(String value) {
        return value != null && value.matches("[1-9][0-9]{0,8}");
    }

    /*
    public void setCoresOnlineState(boolean[] coreStates) {
        ArrayList<String> commands = new ArrayList<>();
        KeepShellPublic.INSTANCE.doCmdSync(commands);
    }
    */

    public boolean getCoreOnlineState(int coreIndex) {
        // cpu0 是 boot CPU，内核从不导出 /sys/devices/system/cpu/cpu0/online，
        // getProp 恒返回 "" -> 恒 false -> CPU 0 在界面上永远显示为"离线"。
        if (coreIndex == 0) {
            return true;
        }
        return KernelProrp.INSTANCE.getProp("/sys/devices/system/cpu/cpu0/online".replace("cpu0", "cpu" + coreIndex)).equals("1");
    }

    public void setCoreOnlineState(int coreIndex, boolean online) {
        // 同上：cpu0 不可热插拔，写一个不存在的节点是静默空操作。
        if (coreIndex == 0) {
            return;
        }
        ArrayList<String> commands = new ArrayList<>();
        if (exynosCpuhotplugSupport() && getExynosHotplug()) {
            commands.add("echo 0 > /sys/devices/system/cpu/cpuhotplug/enabled;");
        }
        commands.add("chmod 0755 /sys/devices/system/cpu/cpu0/online".replace("cpu0", "cpu" + coreIndex));
        commands.add("echo " + (online ? "1" : "0") + " > /sys/devices/system/cpu/cpu0/online".replace("cpu0", "cpu" + coreIndex));
        KeepShellPublic.INSTANCE.doCmdSync(commands);
    }

    public int getExynosHmpUP() {
        String up = KernelProrp.INSTANCE.getProp("/sys/kernel/hmp/up_threshold").trim();
        if (Objects.equals(up, "")) {
            return 0;
        }
        try {
            return Integer.parseInt(up);
        } catch (Exception ex) {
            return 0;
        }
    }

    public void setExynosHmpUP(int up) {
        ArrayList<String> commands = new ArrayList<>();
        commands.add("chmod 0664 /sys/kernel/hmp/up_threshold;");
        commands.add("echo " + up + " > /sys/kernel/hmp/up_threshold;");
        KeepShellPublic.INSTANCE.doCmdSync(commands);
    }

    public int getExynosHmpDown() {
        String value = KernelProrp.INSTANCE.getProp("/sys/kernel/hmp/down_threshold").trim();
        if (Objects.equals(value, "")) {
            return 0;
        }
        try {
            return Integer.parseInt(value);
        } catch (Exception ex) {
            return 0;
        }
    }

    public void setExynosHmpDown(int down) {
        ArrayList<String> commands = new ArrayList<>();
        commands.add("chmod 0664 /sys/kernel/hmp/down_threshold;");
        commands.add("echo " + down + " > /sys/kernel/hmp/down_threshold;");
        KeepShellPublic.INSTANCE.doCmdSync(commands);
    }

    public boolean getExynosBooster() {
        String value = KernelProrp.INSTANCE.getProp("/sys/kernel/hmp/boost").trim().toLowerCase();
        return Objects.equals(value, "1") || Objects.equals(value, "true") || Objects.equals(value, "enabled");
    }

    public void setExynosBooster(boolean hotplug) {
        ArrayList<String> commands = new ArrayList<>();
        commands.add("chmod 0664 /sys/kernel/hmp/boost");
        commands.add("echo " + (hotplug ? 1 : 0) + " > /sys/kernel/hmp/boost");
        KeepShellPublic.INSTANCE.doCmdSync(commands);
    }

    public boolean getExynosHotplug() {
        String value = KernelProrp.INSTANCE.getProp("/sys/devices/system/cpu/cpuhotplug/enabled").trim().toLowerCase();
        return Objects.equals(value, "1") || Objects.equals(value, "true") || Objects.equals(value, "enabled");
    }

    public void setExynosHotplug(boolean hotplug) {
        ArrayList<String> commands = new ArrayList<>();
        commands.add("chmod 0664 /sys/devices/system/cpu/cpuhotplug/enabled;");
        commands.add("echo " + (hotplug ? 1 : 0) + " > /sys/devices/system/cpu/cpuhotplug/enabled;");
        KeepShellPublic.INSTANCE.doCmdSync(commands);
    }

    public int getCoreCount() {
        if (coreCount > -1) {
            return coreCount;
        }
        int cores = 0;
        while (true) {
            File file = new File(cpu_dir.replace("cpu0", "cpu" + cores));
            if (file.exists()) {
                cores++;
            } else {
                break;
            }
        }
        coreCount = cores;
        return coreCount;
    }

    public ArrayList<String[]> getClusterInfo() {
        if (cpuClusterInfo != null) return cpuClusterInfo;
        synchronized (CpuFrequencyUtils.class) {
            if (cpuClusterInfo != null) return cpuClusterInfo;
            ArrayList<String[]> clusters = new ArrayList<>();
            File[] policies = new File("/sys/devices/system/cpu/cpufreq")
                    .listFiles((dir, name) -> name.matches("policy[0-9]+"));
            if (policies != null) {
                Arrays.sort(policies, Comparator.comparingInt(file -> Integer.parseInt(file.getName().substring(6))));
                for (File policy : policies) addCluster(policy.getPath(), clusters);
            }
            if (clusters.isEmpty()) {
                for (int core = 0; core < getCoreCount(); core++) {
                    addCluster(cpufreq_sys_dir.replace("cpu0", "cpu" + core), clusters);
                }
            }
            cpuClusterInfo = clusters;
            return clusters;
        }
    }

    private void addCluster(String path, ArrayList<String[]> clusters) {
        String related = KernelProrp.INSTANCE.getProp(path + "/related_cpus").trim();
        if (!related.matches("[0-9]+(\\s+[0-9]+)*")) return;
        String[] cores = related.split("\\s+");
        for (String[] known : clusters) {
            if (Arrays.equals(known, cores)) return;
        }
        clusters.add(cores);
        clusterPaths.add(path);
    }

    /*
    private final String sched_boost = "/proc/sys/kernel/sched_boost";
    public String getSechedBoostState() {
        return KernelProrp.INSTANCE.getProp(sched_boost);
    }

    public void setSechedBoostState(boolean enabled) {
        String val = enabled ? "1" : "0";
        ArrayList<String> commands = new ArrayList<>();
        commands.add("chmod 0664 " + sched_boost);
        commands.add("echo " + val + " > " + sched_boost);
        KeepShellPublic.INSTANCE.doCmdSync(commands);
    }

    public String[] toMhz(String... values) {
        String[] frequency = new String[values.length];

        for (int i = 0; i < values.length; i++) {
            try {
                frequency[i] = (Integer.parseInt(values[i].trim()) / 1000) + " Mhz";
            } catch (NumberFormatException nfe) {
                nfe.printStackTrace();
            }
        }
        return frequency;
    }
    */

    // /sys/devices/system/cpu/cpuhotplug
    public boolean exynosCpuhotplugSupport() {
        return new File("/sys/devices/system/cpu/cpuhotplug").exists();
    }

    public boolean exynosHMP() {
        return new File("/sys/kernel/hmp/down_threshold").exists() && new File("/sys/kernel/hmp/up_threshold").exists() && new File("/sys/kernel/hmp/boost").exists();
    }

    public boolean matchesConfiguredCpuLimits(CpuStatus status) {
        if (status.cpuClusterStatuses == null) return true;
        for (int index = 0; index < status.cpuClusterStatuses.size(); index++) {
            CpuClusterStatus config = status.cpuClusterStatuses.get(index);
            if (config == null) return false;
            if (config.min_freq != null && !config.min_freq.isEmpty() &&
                    !config.min_freq.equals(getCurrentMinFrequency(index))) return false;
            if (config.max_freq != null && !config.max_freq.isEmpty() &&
                    !config.max_freq.equals(getCurrentMaxFrequency(index))) return false;
            if (config.governor != null && !config.governor.isEmpty() &&
                    !config.governor.equals(getCurrentScalingGovernor(index))) return false;
        }
        return true;
    }

    public ArrayList<String> buildShell(CpuStatus cpuStatus) {
        ArrayList<String> commands = new ArrayList<>();
        if (cpuStatus != null) {
            // thermal
            // buildSetThermalParams 会把命令追加进传入的 commands 并原样返回同一个引用，
            // 再 addAll 等于把自己加到自己身上 —— 每条 thermal 命令会被下发两遍。
            new ThermalControlUtils().buildSetThermalParams(cpuStatus, commands);

            // core online
            if (cpuStatus.coreOnline != null && cpuStatus.coreOnline.size() > 0) {
                if (exynosCpuhotplugSupport() && getExynosHotplug()) {
                    commands.add("echo 0 > /sys/devices/system/cpu/cpuhotplug/enabled;");
                }
                for (int i = 0; i < cpuStatus.coreOnline.size(); i++) {
                    commands.add("chmod 0755 /sys/devices/system/cpu/cpu0/online".replace("cpu0", "cpu" + i));
                    commands.add("echo " + (cpuStatus.coreOnline.get(i) ? "1" : "0") + " > /sys/devices/system/cpu/cpu0/online".replace("cpu0", "cpu" + i));
                }
            }

            // CPU
            if (cpuStatus.cpuClusterStatuses != null && cpuStatus.cpuClusterStatuses.size() > 0) {
                ArrayList<CpuClusterStatus> params = cpuStatus.cpuClusterStatuses;
                if (params.size() <= getClusterInfo().size()) {
                    for (int cluster = 0; cluster < params.size(); cluster++) {
                        CpuClusterStatus config = params.get(cluster);
                        if (config == null) continue;
                        String dir = clusterPaths.get(cluster);
                        String governor = config.governor;
                        if (governor != null && governor.matches("[A-Za-z0-9_-]+")) {
                            String node = dir + "/scaling_governor";
                            commands.add(verifiedWrite(governor, node, node, governor));
                        }
                        String minNode = dir + "/scaling_min_freq";
                        String maxNode = dir + "/scaling_max_freq";
                        String min = validFrequency(config.min_freq) ?
                                "(" + frequencyWriteCommand(cluster, config.min_freq, minNode, PPM_MIN) + ")" : null;
                        String max = validFrequency(config.max_freq) ?
                                "(" + frequencyWriteCommand(cluster, config.max_freq, maxNode, PPM_MAX) + ")" : null;
                        if (min != null && max != null) {
                            commands.add("if [ \"$(cat '" + minNode + "')\" -gt " + config.max_freq +
                                    " ]; then " + min + " && " + max + "; else " + max + " && " + min + "; fi");
                        } else if (min != null || max != null) {
                            commands.add(min != null ? min : max);
                        }
                    }
                }
            }
            // Boost
            /*
            if (!(cpuStatus.boost == null || cpuStatus.boost.isEmpty())) {
                commands.add("chmod 0664 " + sched_boost);
                commands.add("echo " + cpuStatus.boost + " > " + sched_boost);
            }
            if (!(cpuStatus.boostFreq == null || cpuStatus.boostFreq.isEmpty())) {
                commands.add("chmod 0755 /sys/module/cpu_boost/parameters/input_boost_freq");
                commands.add("echo " + cpuStatus.boostFreq + " > /sys/module/cpu_boost/parameters/input_boost_freq");
            }
            if (!(cpuStatus.boostTime == null || cpuStatus.boostTime.isEmpty())) {
                commands.add("chmod 0755 /sys/module/cpu_boost/parameters/input_boost_ms");
                commands.add("echo " + cpuStatus.boostTime + " > /sys/module/cpu_boost/parameters/input_boost_ms");
            }
            */

            // GPU
            commands.addAll(GpuUtils.buildSetAdrenoGPUParams(cpuStatus));

            // exynos
            if (exynosHMP()) {
                commands.add("chmod 0664 /sys/devices/system/cpu/cpuhotplug/enabled;");
                commands.add("echo " + (cpuStatus.exynosHotplug ? 1 : 0) + " > /sys/devices/system/cpu/cpuhotplug/enabled;");

                commands.add("chmod 0664 /sys/kernel/hmp/down_threshold;");
                commands.add("echo " + cpuStatus.exynosHmpDown + " > /sys/kernel/hmp/down_threshold;");

                commands.add("chmod 0664 /sys/kernel/hmp/up_threshold;");
                commands.add("echo " + cpuStatus.exynosHmpUP + " > /sys/kernel/hmp/up_threshold;");

                commands.add("chmod 0664 /sys/kernel/hmp/boost");
                commands.add("echo " + (cpuStatus.exynosHmpBooster ? 1 : 0) + " > /sys/kernel/hmp/boost");
            }

            // cpuset
            if (!(cpuStatus.cpusetBackground == null || cpuStatus.cpusetBackground.isEmpty())) {
                commands.add("echo " + cpuStatus.cpusetBackground + " > /dev/cpuset/background/cpus");
            }
            if (!(cpuStatus.cpusetSysBackground == null || cpuStatus.cpusetSysBackground.isEmpty())) {
                commands.add("echo " + cpuStatus.cpusetSysBackground + " > /dev/cpuset/system-background/cpus");
            }
            if (!(cpuStatus.cpusetForeground == null || cpuStatus.cpusetForeground.isEmpty())) {
                commands.add("echo " + cpuStatus.cpusetForeground + " > /dev/cpuset/foreground/cpus");
            }
            if (!(cpuStatus.cpusetRestricted == null || cpuStatus.cpusetRestricted.isEmpty())) {
                commands.add("echo " + cpuStatus.cpusetRestricted + " > /dev/cpuset/restricted/cpus");
            }
            if (!(cpuStatus.cpusetTopApp == null || cpuStatus.cpusetTopApp.isEmpty())) {
                commands.add("echo " + cpuStatus.cpusetTopApp + " > /dev/cpuset/top-app/cpus");
            }
        }

        return commands;
    }

    private static java.util.Set<String> getExistingOnlineNodes() {
        java.util.Set<String> cached = existingOnlineNodes;
        if (cached != null) return cached;
        if (!com.omarea.permissions.CheckRootStatus.Companion.getLastCheckResult()) {
            return java.util.Collections.emptySet();
        }
        String out = KeepShellPublic.INSTANCE.doCmdSync("ls -d /sys/devices/system/cpu/cpu*/online 2>/dev/null");
        java.util.HashSet<String> found = new java.util.HashSet<>();
        if (out != null && !"error".equals(out.trim())) {
            for (String line : out.split("\\r?\\n")) {
                String trimmed = line.trim();
                if (trimmed.startsWith("/sys/devices/system/cpu/cpu") && trimmed.endsWith("/online")) {
                    found.add(trimmed);
                }
            }
        }
        if (!found.isEmpty()) {
            existingOnlineNodes = found;
        }
        return found;
    }

    public ArrayList<String> buildCustomModeOps(CpuStatus cpuStatus) {
        ArrayList<String> ops = new ArrayList<>();
        if (cpuStatus == null) return ops;

        // 1. Thermal
        if (cpuStatus.coreControl != null && !cpuStatus.coreControl.isEmpty()) {
            ops.add("w\t/sys/module/msm_thermal/core_control/enabled\t" + cpuStatus.coreControl);
        }
        if (cpuStatus.vdd != null && !cpuStatus.vdd.isEmpty()) {
            ops.add("w\t/sys/module/msm_thermal/vdd_restriction/enabled\t" + cpuStatus.vdd);
        }
        if (cpuStatus.msmThermal != null && !cpuStatus.msmThermal.isEmpty()) {
            ops.add("w\t/sys/module/msm_thermal/parameters/enabled\t" + cpuStatus.msmThermal);
        }

        // 2. Core online
        if (cpuStatus.coreOnline != null && cpuStatus.coreOnline.size() > 0) {
            if (exynosCpuhotplugSupport() && getExynosHotplug()) {
                ops.add("w\t/sys/devices/system/cpu/cpuhotplug/enabled\t0");
            }
            boolean anyOnlineNodeVisible = false;
            for (int i = 0; i < cpuStatus.coreOnline.size(); i++) {
                if (new File("/sys/devices/system/cpu/cpu" + i + "/online").exists()) {
                    anyOnlineNodeVisible = true;
                    break;
                }
            }
            java.util.Set<String> rootOnlineNodes = anyOnlineNodeVisible ? null : getExistingOnlineNodes();
            for (int i = 0; i < cpuStatus.coreOnline.size(); i++) {
                String path = "/sys/devices/system/cpu/cpu" + i + "/online";
                boolean exists = anyOnlineNodeVisible ? new File(path).exists() : rootOnlineNodes.contains(path);
                if (exists) {
                    ops.add("w\t" + path + "\t" + (cpuStatus.coreOnline.get(i) ? "1" : "0"));
                }
            }
        }

        // 3. CPU clusters
        if (cpuStatus.cpuClusterStatuses != null && cpuStatus.cpuClusterStatuses.size() > 0) {
            ArrayList<CpuClusterStatus> params = cpuStatus.cpuClusterStatuses;
            if (params.size() <= getClusterInfo().size()) {
                for (int cluster = 0; cluster < params.size(); cluster++) {
                    CpuClusterStatus config = params.get(cluster);
                    if (config == null) continue;
                    String dir = clusterPaths.get(cluster);
                    if (config.governor != null && config.governor.matches("[A-Za-z0-9_-]+")) {
                        ops.add("wv\t" + dir + "/scaling_governor\t" + config.governor);
                    }
                    String min = validFrequency(config.min_freq) ? config.min_freq : "";
                    String max = validFrequency(config.max_freq) ? config.max_freq : "";
                    if (!min.isEmpty() || !max.isEmpty()) {
                        ops.add("freq\t" + cluster + "\t" + dir + "\t" + min + "\t" + max);
                    }
                }
            }
        }

        // 4. GPU (Adreno)
        String gpuDir = GpuUtils.getGpuParamsDir();
        if (gpuDir != null && !gpuDir.isEmpty()) {
            if (cpuStatus.adrenoGovernor != null && !cpuStatus.adrenoGovernor.isEmpty()) {
                ops.add("wv\t" + gpuDir + "/governor\t" + cpuStatus.adrenoGovernor);
            }
            if (cpuStatus.adrenoMinFreq != null && !cpuStatus.adrenoMinFreq.isEmpty()) {
                ops.add("wv\t" + gpuDir + "/min_freq\t" + cpuStatus.adrenoMinFreq);
            }
            if (cpuStatus.adrenoMaxFreq != null && !cpuStatus.adrenoMaxFreq.isEmpty()) {
                ops.add("wv\t" + gpuDir + "/max_freq\t" + cpuStatus.adrenoMaxFreq);
            }
        }
        if (cpuStatus.adrenoMinPL != null && !cpuStatus.adrenoMinPL.isEmpty()) {
            ops.add("w\t/sys/class/kgsl/kgsl-3d0/min_pwrlevel\t" + cpuStatus.adrenoMinPL);
        }
        if (cpuStatus.adrenoMaxPL != null && !cpuStatus.adrenoMaxPL.isEmpty()) {
            ops.add("w\t/sys/class/kgsl/kgsl-3d0/max_pwrlevel\t" + cpuStatus.adrenoMaxPL);
        }
        if (cpuStatus.adrenoDefaultPL != null && !cpuStatus.adrenoDefaultPL.isEmpty()) {
            ops.add("w\t/sys/class/kgsl/kgsl-3d0/default_pwrlevel\t" + cpuStatus.adrenoDefaultPL);
        }

        // 5. Exynos HMP
        if (exynosHMP()) {
            ops.add("w\t/sys/devices/system/cpu/cpuhotplug/enabled\t" + (cpuStatus.exynosHotplug ? "1" : "0"));
            ops.add("w\t/sys/kernel/hmp/down_threshold\t" + cpuStatus.exynosHmpDown);
            ops.add("w\t/sys/kernel/hmp/up_threshold\t" + cpuStatus.exynosHmpUP);
            ops.add("w\t/sys/kernel/hmp/boost\t" + (cpuStatus.exynosHmpBooster ? "1" : "0"));
        }

        // 6. Cpuset
        if (cpuStatus.cpusetBackground != null && !cpuStatus.cpusetBackground.isEmpty()) {
            ops.add("w\t/dev/cpuset/background/cpus\t" + cpuStatus.cpusetBackground);
        }
        if (cpuStatus.cpusetSysBackground != null && !cpuStatus.cpusetSysBackground.isEmpty()) {
            ops.add("w\t/dev/cpuset/system-background/cpus\t" + cpuStatus.cpusetSysBackground);
        }
        if (cpuStatus.cpusetForeground != null && !cpuStatus.cpusetForeground.isEmpty()) {
            ops.add("w\t/dev/cpuset/foreground/cpus\t" + cpuStatus.cpusetForeground);
        }
        if (cpuStatus.cpusetRestricted != null && !cpuStatus.cpusetRestricted.isEmpty()) {
            ops.add("w\t/dev/cpuset/restricted/cpus\t" + cpuStatus.cpusetRestricted);
        }
        if (cpuStatus.cpusetTopApp != null && !cpuStatus.cpusetTopApp.isEmpty()) {
            ops.add("w\t/dev/cpuset/top-app/cpus\t" + cpuStatus.cpusetTopApp);
        }

        // 7. Verification (matchesConfiguredCpuLimits)
        if (cpuStatus.cpuClusterStatuses != null && cpuStatus.cpuClusterStatuses.size() <= getClusterInfo().size()) {
            for (int cluster = 0; cluster < cpuStatus.cpuClusterStatuses.size(); cluster++) {
                CpuClusterStatus config = cpuStatus.cpuClusterStatuses.get(cluster);
                if (config == null) continue;
                String dir = clusterPaths.get(cluster);
                if (config.min_freq != null && !config.min_freq.isEmpty()) {
                    ops.add("verify\t" + dir + "/scaling_min_freq\t" + config.min_freq);
                }
                if (config.max_freq != null && !config.max_freq.isEmpty()) {
                    ops.add("verify\t" + dir + "/scaling_max_freq\t" + config.max_freq);
                }
                if (config.governor != null && !config.governor.isEmpty()) {
                    ops.add("verify\t" + dir + "/scaling_governor\t" + config.governor);
                }
            }
        }
        return ops;
    }
}
