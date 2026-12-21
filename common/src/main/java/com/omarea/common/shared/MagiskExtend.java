package com.omarea.common.shared;

import android.content.Context;

import com.omarea.common.shell.KeepShellPublic;
import com.omarea.common.shell.RootFile;

import java.io.File;
import java.util.Map;

public class MagiskExtend {
    // source /data/adb/util_functions.sh

    public static String MAGISK_PATH = "/sbin/.core/img/scene_systemless/";
    private static String MAGISK_PATH_19 = "/data/adb/modules"; //  "/sbin/.magisk/modules";
    private static String MAGISK_ROOT_PATH1 = "/sbin/.core/img";
    private static String MAGISK_ROOT_PATH2 = "/sbin/.magisk/img";

    private static String MAGISK_MODULE_NAME = "scene_systemless";
    //magisk 19 /data/adb/modules
    private static int supported = -1;
    private static int MagiskVersion = 0;

    // 递归方式 计算文件的大小
    private static long getTotalSizeOfFilesInDir(final File file) {
        if (file.isFile())
            return file.length();
        final File[] children = file.listFiles();
        long total = 0;
        if (children != null)
            for (final File child : children)
                total += getTotalSizeOfFilesInDir(child);
        return total;
    }

    /**
     * 自动调整镜像大小
     *
     * @param require
     */
    private static boolean spaceValidation(long require) {
        // magisk 19开始，不用镜像了，理论上空间无限
        if (MagiskVersion >= 19 || MAGISK_PATH.startsWith("/data")) {
            return true;
        }

        long space = new File(MAGISK_PATH).getFreeSpace();
        // 镜像空间不足
        if (space < (require + 4096)) {
            return false;
        }

        return true;
    }

    /**
     * 创建简单的文件替换模块
     *
     * @param newfile
     * @param orginPath
     * @param moduleName
     * @return
     */
    public static boolean createFileReplaceModule(String orginPath, String newfile, String moduleName, String moduleTitle) {
        if (MagiskExtend.magiskSupported() && RootFile.INSTANCE.itemExists(newfile)) {
            String moduleProp = "id=" + moduleName + "\\n" +
                    "name=" + moduleTitle + "\\n" +
                    "version=v1\\n" +
                    "versionCode=1\\n" +
                    "author=嘟嘟ski\\n" +
                    "description=用于将第三方应用转换成系统应用的模块，由Scene创建并添加\n" +
                    "minMagisk=17000\\n";

            if (MagiskVersion < 19) {
                long require = getTotalSizeOfFilesInDir(new File(newfile));

                if (!RootFile.INSTANCE.fileExists("/data/adb/magisk.img")) {
                    KeepShellPublic.INSTANCE.doCmdSync("imgtool create /data/adb/magisk.img 64");
                }
                if (!RootFile.INSTANCE.fileExists("/data/adb/magisk_merge.img")) {
                    KeepShellPublic.INSTANCE.doCmdSync("imgtool create /data/adb/magisk_merge.img 256");
                }

                KeepShellPublic.INSTANCE.doCmdSync("mkdir -p /data/adb/magisk_merge_tmnt\n" +
                        "LOOP=`imgtool mount /data/adb/magisk_merge.img /data/adb/magisk_merge_tmnt`\n");

                long currentSize = new File("/data/adb/magisk_merge_tmnt").getTotalSpace();
                long space = new File("/data/adb/magisk_merge_tmnt").getFreeSpace();
                if (space < (require + 2097152)) {
                    long sizeMB = ((currentSize - space + require) / 1024 / 1024) + 2;
                    KeepShellPublic.INSTANCE.doCmdSync(
                            "imgtool umount /data/adb/magisk_merge_tmnt $LOOP\n" +
                                    "imgtool resize /data/adb/magisk_merge.img " + sizeMB +
                                    "LOOP=`imgtool mount /data/adb/magisk_merge.img /data/adb/magisk_merge_tmnt`\n");
                }

                String output = "/data/adb/magisk_merge_tmnt/" + moduleName + ((orginPath.startsWith("/vendor") || orginPath.startsWith("/product")) ? ("/system" + orginPath) : orginPath);
                String dir = new File(output).getParent();
                KeepShellPublic.INSTANCE.doCmdSync(
                        "mkdir -p \"" + dir + "\"\n" +
                                "echo \"" + moduleProp + "\" > \"/data/adb/magisk_merge_tmnt/" + moduleName + "/module.prop\"\n" +
                                "echo '' > \"/data/adb/magisk_merge_tmnt/" + moduleName + "/auto_mount\"\n" +
                                "cp -pdrf \"" + newfile + "\" \"" + output + "\"\n" +
                                "chmod -R 777 \"" + output + "\"");
                if (RootFile.INSTANCE.dirExists(MAGISK_ROOT_PATH1)) {
                    KeepShellPublic.INSTANCE.doCmdSync("mkdir -p " + MAGISK_ROOT_PATH1 + "/" + moduleName + "\n" +
                            "echo \"" + moduleProp + "\" > \"" + MAGISK_ROOT_PATH1 + "/" + moduleName + "/module.prop\"\n" +
                            "echo '' > " + MAGISK_ROOT_PATH1 + "/" + moduleName + "/update");
                } else if (RootFile.INSTANCE.dirExists(MAGISK_ROOT_PATH2)) {
                    KeepShellPublic.INSTANCE.doCmdSync("mkdir -p " + MAGISK_ROOT_PATH2 + "/" + moduleName + "\n" +
                            "echo \"" + moduleProp + "\" > \"" + MAGISK_ROOT_PATH2 + "/" + moduleName + "/module.prop\"\n" +
                            "echo '' > " + MAGISK_ROOT_PATH2 + "/" + moduleName + "/update");
                }
                KeepShellPublic.INSTANCE.doCmdSync("imgtool umount /data/adb/magisk_merge_tmnt $LOOP");
            } else {
                String output = MAGISK_PATH_19 + "/" + moduleName + ((orginPath.startsWith("/vendor") || orginPath.startsWith("/product")) ? ("/system" + orginPath) : orginPath);
                String dir = new File(output).getParent();
                String propPath = MAGISK_PATH_19 + "/" + moduleName + "/module.prop";
                String cleanProp = "id=" + moduleName + "\n" +
                        "name=" + moduleTitle + "\n" +
                        "version=v1\n" +
                        "versionCode=1\n" +
                        "author=SceneO\n" +
                        "description=用于将第三方应用转换成系统应用的模块，由SceneO创建并添加\n";
                KeepShellPublic.INSTANCE.doCmdSync(
                        "mkdir -p " + shellLiteral(dir) + "\n" +
                                "printf '%s' " + shellLiteral(cleanProp) + " > " + shellLiteral(propPath) + "\n" +
                                "chmod 644 " + shellLiteral(propPath) + "\n" +
                                "cp -af " + shellLiteral(newfile) + " " + shellLiteral(output) + "\n" +
                                "chmod -R 755 " + shellLiteral(output));
            }

            return true;
        }
        return false;
    }

    public static void magiskModuleInstall(Context context) {
        String moduleProp = "id=scene_systemless\n" +
                "name=Scene的附加模块\n" +
                "version=v2\n" +
                "versionCode=2\n" +
                "author=嘟嘟ski\n" +
                "description=Scene提供的Systemless拓展模块（支持Magisk / KernelSU），可在不修改系统分区的情况下调整参数\n";
        String systemProp = "# This file will be read by resetprop\n" +
                "# 示例: 更改 dpi\n" +
                "# ro.sf.lcd_density=410\n" +
                "# vendor.display.lcd_density=410\n";
        String service = "#!/system/bin/sh\n" +
                "# 请不要硬编码模块路径，请使用 $MODDIR/...\n" +
                "MODDIR=${0%/*}\n" +
                "\n" +
                "# 该脚本将在设备开机后作为延迟服务启动\n" +
                "\n" +
                "# 下面，你也可以添加一些自己的代码\n";
        String fsPostData = "#!/system/bin/sh\n" +
                "# 请不要硬编码模块路径，请使用 $MODDIR/...\n" +
                "MODDIR=${0%/*}\n" +
                "\n" +
                "# 此脚本将在post-fs-data模式下执行\n";

        if (MagiskVersion < 19) {
            if (!RootFile.INSTANCE.fileExists("/data/adb/magisk.img")) {
                KeepShellPublic.INSTANCE.doCmdSync("imgtool create /data/adb/magisk.img 64");
            }
            if (!RootFile.INSTANCE.fileExists("/data/adb/magisk_merge.img")) {
                KeepShellPublic.INSTANCE.doCmdSync("imgtool create /data/adb/magisk_merge.img 128");
            }

            KeepShellPublic.INSTANCE.doCmdSync("mkdir -p /data/adb/magisk_merge_tmnt\n" +
                    "LOOP=`imgtool mount /data/adb/magisk_merge.img /data/adb/magisk_merge_tmnt`\n");

            // 写入 模块_update 目录
            writeModuleFile(moduleProp, "module.prop", context, "644");
            writeModuleFile("", "auto_mount", context, "644");
            writeModuleFile("", "update", context, "644");

            MAGISK_PATH = "/data/adb/magisk_merge_tmnt/scene_systemless/";
            writeModuleFile("", "auto_mount", context, "644");
        }

        // 写入模块目录
        writeModuleFile(moduleProp, "module.prop", context, "644");
        if (!RootFile.INSTANCE.fileExists(MAGISK_PATH + "system.prop")) {
            writeModuleFile(systemProp, "system.prop", context, "644");
        }
        if (!RootFile.INSTANCE.fileExists(MAGISK_PATH + "service.sh")) {
            writeModuleFile(service, "service.sh", context, "755");
        }
        if (!RootFile.INSTANCE.fileExists(MAGISK_PATH + "post-fs-data.sh")) {
            writeModuleFile(fsPostData, "post-fs-data.sh", context, "755");
        }
    }

    private static void writeModuleFile(String text, String name, Context context, String mode) {
        if (!moduleInstalled()) {
            KeepShellPublic.INSTANCE.doCmdSync("mkdir -p " + MAGISK_PATH + "\nchmod 755 " + MAGISK_PATH);
        }
        if (FileWrite.INSTANCE.writePrivateFile(text.getBytes(), name, context)) {
            String path = FileWrite.INSTANCE.getPrivateFilePath(context, name);
            String output = MAGISK_PATH + name;
            KeepShellPublic.INSTANCE.doCmdSync("cp \"" + path + "\" \"" + output + "\"\nchmod " + mode + " \"" + output + "\"");
            File cache = new File(path);
            if (cache.exists()) {
                cache.delete();
            }
        }
    }

    /**
     * 是否已经安装 Magisk / KernelSU / APatch 且支持模块
     *
     * @return 是否已支持
     */
    public static boolean magiskSupported() {
        if (supported == -1 || MagiskVersion < 1) {
            String magiskVersion = KeepShellPublic.INSTANCE.doCmdSync("magisk -V 2>/dev/null").trim();
            if (!magiskVersion.isEmpty() && !magiskVersion.equals("error")) {
                try {
                    MagiskVersion = Integer.parseInt(magiskVersion) / 1000;
                    supported = MagiskVersion >= 17 ? 1 : 0;

                    if (supported == 1) {
                        if (MagiskVersion >= 19) {
                            MAGISK_PATH = MAGISK_PATH_19 + "/" + MAGISK_MODULE_NAME + "/";
                        } else if (RootFile.INSTANCE.dirExists(MAGISK_ROOT_PATH1)) {
                            MAGISK_PATH = MAGISK_ROOT_PATH1 + "/" + MAGISK_MODULE_NAME + "/";
                        } else if (RootFile.INSTANCE.dirExists(MAGISK_ROOT_PATH2)) {
                            MAGISK_PATH = MAGISK_ROOT_PATH2 + "/" + MAGISK_MODULE_NAME + "/";
                        }
                    }
                } catch (Exception ignored) {
                }
            }

            if (supported != 1) {
                boolean hasKsu = RootFile.INSTANCE.dirExists("/data/adb/ksu")
                        || RootFile.INSTANCE.fileExists("/data/adb/ksud")
                        || !KeepShellPublic.INSTANCE.doCmdSync("which ksud 2>/dev/null").trim().isEmpty();
                boolean hasApatch = RootFile.INSTANCE.dirExists("/data/adb/ap")
                        || RootFile.INSTANCE.fileExists("/data/adb/apd");
                if (hasKsu || hasApatch) {
                    MagiskVersion = 27;
                    MAGISK_PATH = MAGISK_PATH_19 + "/" + MAGISK_MODULE_NAME + "/";
                    supported = 1;
                } else {
                    supported = 0;
                }
            }
        }
        return supported == 1;
    }

    /**
     * 是否已安装模块
     *
     * @return
     */
    public static boolean moduleInstalled() {
        return magiskSupported()
                && RootFile.INSTANCE.fileExists(MAGISK_PATH + "module.prop")
                && !RootFile.INSTANCE.fileExists(MAGISK_PATH + "remove")
                && !RootFile.INSTANCE.fileExists(MAGISK_PATH + "disable");
    }

    public static synchronized boolean setSystemProps(Map<String, String> updates) {
        if (updates.isEmpty() || !moduleInstalled()) return false;
        StringBuilder filter = new StringBuilder("1");
        StringBuilder values = new StringBuilder();
        StringBuilder checks = new StringBuilder();
        for (Map.Entry<String, String> entry : updates.entrySet()) {
            String name = entry.getKey();
            String value = entry.getValue();
            if (!name.matches("[A-Za-z0-9_.-]+") || value.isEmpty() ||
                    value.chars().anyMatch(ch -> ch < 32 || ch == 127)) return false;
            String line = shellLiteral(name + "=" + value);
            filter.append(" && $1 != \"").append(name).append("\"");
            values.append(" ").append(line);
            checks.append("grep -Fxq -- ").append(line).append(" \"$temp\" || exit 1\n");
        }
        if (!spaceValidation(values.length())) return false;
        String dir = shellLiteral(MAGISK_PATH);
        String command = "(\n" +
                "dir=" + dir + "\n" +
                "[ ! -e \"$dir/disable\" ] && [ ! -e \"$dir/remove\" ] || exit 1\n" +
                "props=\"$dir/system.prop\"\n" +
                "temp=$(mktemp \"$props.XXXXXX\") || exit 1\n" +
                "trap 'rm -f -- \"$temp\"' EXIT\n" +
                "if [ -e \"$props\" ]; then awk -F= '" + filter + "' \"$props\" > \"$temp\" || exit 1; fi\n" +
                "printf '%s\\n'" + values + " >> \"$temp\" || exit 1\n" +
                checks +
                "chmod 644 \"$temp\" && mv -f -- \"$temp\" \"$props\" && echo OK\n) 2>/dev/null";
        return "OK".equals(KeepShellPublic.INSTANCE.doCmdSync(command));
    }

    private static String shellLiteral(String value) {
        return "'" + value.replace("'", "'\"'\"'") + "'";
    }

    public static void deleteSystemPath(String orginPath) {
        if (RootFile.INSTANCE.itemExists(orginPath)) {
            String output = getMagiskReplaceFilePath(orginPath);
            String dir = new File(output).getParent();
            if (dir == null) return;
            KeepShellPublic.INSTANCE.doCmdSync("mkdir -p " + shellLiteral(dir) + " && echo '' > " + shellLiteral(output));
        }
    }

    public static boolean replaceSystemFile(String orginPath, String newfile) {
        if (!moduleInstalled()) {
            return false;
        }
        if (spaceValidation(getTotalSizeOfFilesInDir(new File(newfile)))) {
            if (RootFile.INSTANCE.itemExists(newfile)) {
                String output = getMagiskReplaceFilePath(orginPath);
                String dir = new File(output).getParent();
                if (dir == null) return false;
                String tmpOut = output + ".scene_tmp";
                String cmd = "mkdir -p " + shellLiteral(dir) +
                        " && cp -f " + shellLiteral(newfile) + " " + shellLiteral(tmpOut) +
                        " && chmod 644 " + shellLiteral(tmpOut) +
                        " && mv -f " + shellLiteral(tmpOut) + " " + shellLiteral(output) +
                        " && cmp -s " + shellLiteral(newfile) + " " + shellLiteral(output) +
                        " && echo OK";
                return "OK".equals(KeepShellPublic.INSTANCE.doCmdSync(cmd).trim());
            }
        }

        return false;
    }

    public static String getMagiskReplaceFilePath(String systemPath) {
        boolean needsSystemPrefix = systemPath.startsWith("/vendor/")
                || systemPath.startsWith("/product/")
                || systemPath.startsWith("/odm/")
                || systemPath.startsWith("/system_ext/");
        return MAGISK_PATH.substring(0, MAGISK_PATH.length() - 1) + (needsSystemPrefix ? ("/system" + systemPath) : systemPath);
    }

    public static boolean replaceSystemDir(String orginPath, String newfile) {
        if (spaceValidation(getTotalSizeOfFilesInDir(new File(newfile)))) {
            if (RootFile.INSTANCE.itemExists(newfile)) {
                String output = getMagiskReplaceFilePath(orginPath);
                String dir = new File(output).getParent();
                if (dir == null) return false;
                String cmd = "mkdir -p " + shellLiteral(dir) +
                        " && cp -a " + shellLiteral(newfile) + " " + shellLiteral(output) +
                        " && chmod -R 777 " + shellLiteral(output) +
                        " && echo OK";
                return "OK".equals(KeepShellPublic.INSTANCE.doCmdSync(cmd).trim());
            }
        }
        return false;
    }

    public static void cancelReplace(String orginPath) {
        String output = getMagiskReplaceFilePath(orginPath);
        KeepShellPublic.INSTANCE.doCmdSync("rm -f " + shellLiteral(output));
    }

    public static String getProps() {
        if (moduleInstalled()) {
            return KeepShellPublic.INSTANCE.doCmdSync("cat " + MAGISK_PATH + "system.prop");
        }
        return "";
    }

    public static boolean updateProps(String fromFile) {
        if (spaceValidation(getTotalSizeOfFilesInDir(new File(fromFile)))) {
            if (RootFile.INSTANCE.fileExists(fromFile)) {
                String target = MAGISK_PATH + "system.prop";
                String cmd = "cp " + shellLiteral(fromFile) + " " + shellLiteral(target) +
                        " && chmod 644 " + shellLiteral(target) + " && echo OK";
                return "OK".equals(KeepShellPublic.INSTANCE.doCmdSync(cmd).trim());
            }
        }
        return false;
    }

    public static String getServiceSH() {
        if (moduleInstalled()) {
            return KeepShellPublic.INSTANCE.doCmdSync("cat " + MAGISK_PATH + "service.sh");
        }
        return "";
    }

    public static boolean updateServiceSH(String fromFile) {
        return updateFile(fromFile, "service.sh");
    }

    public static String getFsPostDataSH() {
        if (moduleInstalled()) {
            return KeepShellPublic.INSTANCE.doCmdSync("cat " + MAGISK_PATH + "post-fs-data.sh");
        }
        return "";
    }

    public static boolean updateFsPostDataSH(String fromFile) {
        return updateFile(fromFile, "post-fs-data.sh");
    }

    private static boolean updateFile(String fromFile, String moduleFile) {
        if (spaceValidation(getTotalSizeOfFilesInDir(new File(fromFile)))) {
            if (RootFile.INSTANCE.fileExists(fromFile)) {
                String target = MAGISK_PATH + moduleFile;
                String cmd = "cp " + shellLiteral(fromFile) + " " + shellLiteral(target) +
                        " && chmod 777 " + shellLiteral(target) + " && echo OK";
                return "OK".equals(KeepShellPublic.INSTANCE.doCmdSync(cmd).trim());
            }
        }
        return false;
    }
}
