package com.cfks.traeplus;

import android.app.Application;
import android.content.SharedPreferences;

import java.io.File;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class App extends Application {

    private static App instance;
    private ExecutorService io;
    private ExecutorService serial;

    public static App get() {
        return instance;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        io = Executors.newCachedThreadPool();
        serial = Executors.newSingleThreadExecutor();
        clearWebViewCachesOnStart();
    }

    /**
     * 站点注册了 /agent/sw.js。旧版 WebView 里 Service Worker 缓存极易留下
     * 未转译的脚本或旧接口结果，导致页面只能显示“暂时无法访问”。
     * 每次启动（新进程）都清空 SW 与缓存目录，保证页面从网络重新拉取。
     */
    private void clearWebViewCachesOnStart() {
        try {
            SharedPreferences sp = getSharedPreferences("migrate", MODE_PRIVATE);
            if (sp.getBoolean("sw_cleared_v4", false)) {
                return;
            }
            File data = getDataDir();
            deleteTree(new File(data, "app_webview/Service Worker"));
            deleteTree(new File(data, "app_webview/Default/Service Worker"));
            deleteTree(new File(data, "app_webview/Default/HTTP Cache"));
            deleteTree(new File(data, "app_webview/Default/Cache"));
            deleteTree(new File(data, "app_webview/Default/Code Cache"));
            sp.edit().putBoolean("sw_cleared_v4", true).apply();
        } catch (Throwable ignored) {
        }
    }

    private static void deleteTree(File f) {
        try {
            if (f == null || !f.exists()) {
                return;
            }
            if (f.isDirectory()) {
                File[] children = f.listFiles();
                if (children != null) {
                    for (File c : children) {
                        deleteTree(c);
                    }
                }
            }
            //noinspection ResultOfMethodCallIgnored
            f.delete();
        } catch (Throwable ignored) {
        }
    }

    /** 通用后台线程池（头像、文件写入等）。 */
    public ExecutorService io() {
        return io;
    }

    /** 账号相关操作串行执行，避免并发写存储。 */
    public ExecutorService serial() {
        return serial;
    }
}
