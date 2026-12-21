package com.omarea.common.shell;

import java.io.IOException;
import java.io.File;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.concurrent.TimeUnit;

public class ShellExecutor {
    private static volatile String extraEnvPath = "";
    private static volatile String defaultEnvPath = ""; // /sbin:/system/sbin:/system/bin:/system/xbin:/odm/bin:/vendor/bin:/vendor/xbin

    public static void setExtraEnvPath(String extraEnvPath) {
        ShellExecutor.extraEnvPath = extraEnvPath;
    }

    private static synchronized String getEnvPath() {
        // FIXME:非root模式下，默认的 TMPDIR=/data/local/tmp 变量可能会导致某些需要写缓存的场景（例如使用source指令）脚本执行失败！
        if (extraEnvPath != null && !extraEnvPath.isEmpty()) {
            if (defaultEnvPath.isEmpty()) {
                Process process = null;
                try {
                    process = Runtime.getRuntime().exec("sh");
                    OutputStream outputStream = process.getOutputStream();
                    outputStream.write("echo $PATH".getBytes());
                    outputStream.flush();
                    outputStream.close();

                    InputStream inputStream = process.getInputStream();
                    byte[] cache = new byte[16384];
                    int length = inputStream.read(cache);
                    inputStream.close();

                    if (length > 0) {
                        String path = new String(cache, 0, length).trim();
                        if (path.length() > 0) {
                            defaultEnvPath = path;
                        } else {
                            throw new RuntimeException("未能获取到$PATH参数");
                        }
                    } else {
                        throw new RuntimeException("未能获取到$PATH参数");
                    }
                } catch (Exception ex) {
                    defaultEnvPath = "/sbin:/system/sbin:/system/bin:/system/xbin:/odm/bin:/vendor/bin:/vendor/xbin";
                } finally {
                    if (process != null) {
                        try {
                            process.destroy();
                        } catch (Exception ignored) {
                        }
                    }
                }
            }

            String path = defaultEnvPath;

            return ("PATH=" + path + ":" + extraEnvPath);
        }

        return null;
    }

    private static Process getProcess(String run) throws IOException {
        String env = getEnvPath();
        Runtime runtime = Runtime.getRuntime();
        /*
        // 部分机型会有Aborted错误
        if (env != null) {
            return runtime.exec(run, new String[]{
                env
            });
        }
        */
        Process process = runtime.exec(run);
        if (env != null) {
            try {
                OutputStream outputStream = process.getOutputStream();
                outputStream.write("export ".getBytes());
                outputStream.write(env.getBytes());
                outputStream.write("\n".getBytes());
                outputStream.flush();
            } catch (IOException ex) {
                // 写环境变量失败时不能把已启动的 su/sh 进程遗留成孤儿进程
                process.destroyForcibly();
                throw ex;
            }
        }
        return process;
    }

    public static Process getSuperUserRuntime() throws IOException {
        return getProcess("su");
    }

    public static boolean runBoundedRootCommand(String command) {
        String path = extraEnvPath;
        String script = "[ \"$(id -u)\" = 0 ] || exit 1\n";
        if (path != null && !path.isEmpty()) {
            script += "export PATH=\"$PATH\":" + ShellQuote.quote(path) + "\n";
        }
        script += "exec /system/bin/toybox timeout -k 2 12 /system/bin/sh -c " + ShellQuote.quote(command);
        Process process = null;
        try {
            process = new ProcessBuilder("su", "-c", script)
                    .redirectErrorStream(true)
                    .redirectOutput(new File("/dev/null"))
                    .start();
            return process.waitFor(16, TimeUnit.SECONDS) && process.exitValue() == 0;
        } catch (IOException exception) {
            return false;
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            return false;
        } finally {
            if (process != null && process.isAlive()) process.destroyForcibly();
        }
    }

    public static Process getRuntime() throws IOException {
        return getProcess("sh");
    }
}
