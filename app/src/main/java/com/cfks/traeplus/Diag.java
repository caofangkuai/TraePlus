package com.cfks.traeplus;

import android.util.Log;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * 全局运行日志：同时输出到 logcat 和内存环形缓冲，
 * 设置页「查看诊断」读取的就是这里的缓冲。
 */
public final class Diag {

    private static final int MAX_LINES = 600;
    private static final List<String> LINES = Collections.synchronizedList(new ArrayList<>());

    private Diag() {
    }

    public static void log(String tag, String msg) {
        if (msg == null) {
            return;
        }
        Log.i(tag, msg);
        String line = new SimpleDateFormat("HH:mm:ss", Locale.getDefault())
                .format(new Date()) + " " + msg;
        synchronized (LINES) {
            LINES.add(line);
            while (LINES.size() > MAX_LINES) {
                LINES.remove(0);
            }
        }
    }

    public static List<String> lines() {
        synchronized (LINES) {
            return new ArrayList<>(LINES);
        }
    }
}
