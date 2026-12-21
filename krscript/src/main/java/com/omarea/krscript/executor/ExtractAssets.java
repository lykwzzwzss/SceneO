package com.omarea.krscript.executor;

import android.content.Context;

import com.omarea.common.shared.FileWrite;

import java.util.concurrent.ConcurrentHashMap;

/**
 * Created by Hello on 2018/04/03.
 */

public class ExtractAssets {
    private static final String ASSETS_PREFIX = "file:///android_asset/";
    // 用于记录已经提取过的资源，避免重复提取浪费性能；可能被多个线程并发访问
    private static final ConcurrentHashMap<String, String> extractHisotry = new ConcurrentHashMap<>();

    private Context context;

    public ExtractAssets(Context context) {
        this.context = context;
    }

    private static String normalize(String path) {
        if (path.startsWith(ASSETS_PREFIX)) {
            return path.substring(ASSETS_PREFIX.length());
        }
        return path;
    }

    private String extractScript(String fileName) {
        if (fileName == null || fileName.isEmpty()) {
            return null;
        }
        // 先规范化再查缓存，否则 file:/// 形式与普通形式会被当成两个不同的键而重复提取
        fileName = normalize(fileName);

        String cached = extractHisotry.get(fileName);
        if (cached != null) {
            return cached;
        }

        String filePath = FileWrite.INSTANCE.writePrivateShellFile(fileName, fileName, context);

        if (filePath != null) {
            extractHisotry.put(fileName, filePath);
        }

        return filePath;
    }

    public String extractResource(String fileName) {
        if (fileName == null || fileName.isEmpty()) {
            return null;
        }
        fileName = normalize(fileName);

        String cached = extractHisotry.get(fileName);
        if (cached != null) {
            return cached;
        }

        if (fileName.endsWith(".sh")) {
            return extractScript(fileName);
        }
        String filePath = FileWrite.INSTANCE.writePrivateFile(context.getAssets(), fileName, fileName, context);

        if (filePath != null) {
            extractHisotry.put(fileName, filePath);
        }

        return filePath;
    }

    public String extractResources(String dir) {
        if (dir == null || dir.isEmpty()) {
            return null;
        }
        dir = normalize(dir);
        if (dir.endsWith("/")) {
            dir = dir.substring(0, dir.length() - 1);
        }

        String cached = extractHisotry.get(dir);
        if (cached != null) {
            return cached;
        }

        try {
            String[] files = context.getAssets().list(dir);
            if (files != null && files.length > 0) {
                for (String file : files) {
                    String relativePath = dir + "/" + file;
                    extractResources(relativePath);
                }
                String outputDir = getExtractPath(dir);
                extractHisotry.put(dir, outputDir);
                return outputDir;
            } else {
                return extractResource(dir);
            }
        } catch (Exception ignored) {
        }

        return "";
    }

    public String getExtractPath(String file) {
        return FileWrite.INSTANCE.getPrivateFilePath(context, normalize(file));
    }
}
