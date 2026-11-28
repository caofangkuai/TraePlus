package com.cfks.traeplus;

import android.annotation.SuppressLint;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.webkit.JavascriptInterface;
import android.webkit.WebSettings;
import android.webkit.WebView;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * 内置 Babel standalone：在隐藏 WebView 中把站点脚本里的 class static block
 * 转成 Chrome 91 能解析的静态字段初始化。
 *
 * 输入/输出都通过 128KB 分片走 JavascriptInterface，避免 evaluateJavascript
 * 超过 Binder 大字符串限制。
 */
public final class BabelEngine {

    private static final String TAG = "TraeToolsBabel";
    private static volatile BabelEngine sInstance;

    public static BabelEngine get(Context ctx) {
        BabelEngine e = sInstance;
        if (e == null) {
            synchronized (BabelEngine.class) {
                e = sInstance;
                if (e == null) {
                    e = new BabelEngine(ctx.getApplicationContext());
                    sInstance = e;
                }
            }
        }
        return e;
    }

    private final Context ctx;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Object lock = new Object();
    private final CountDownLatch readyLatch = new CountDownLatch(1);
    private volatile boolean ready;
    private volatile String engineInfo = "";
    private volatile WebView webView;
    private volatile String input;
    private StringBuilder output;
    private volatile String error;
    private volatile CountDownLatch doneLatch;

    private BabelEngine(Context ctx) {
        this.ctx = ctx;
        main.post(this::init);
    }

    @SuppressLint({"SetJavaScriptEnabled", "AddJavascriptInterface"})
    private void init() {
        if (webView != null) {
            return;
        }
        try {
            WebView w = new WebView(ctx);
            WebSettings s = w.getSettings();
            s.setJavaScriptEnabled(true);
            s.setAllowFileAccess(true);
            s.setAllowFileAccessFromFileURLs(true);
            s.setAllowUniversalAccessFromFileURLs(true);
            s.setBlockNetworkLoads(false);
            w.addJavascriptInterface(new Bridge(), "TraeToolsBabel");
            w.loadUrl("file:///android_asset/babel_engine.html");
            webView = w;
            Log.i(TAG, "engine loading");
        } catch (Throwable t) {
            Log.e(TAG, "init failed", t);
        }
    }

    /** 转译 UTF-8 脚本；失败或超时返回 null。 */
    public byte[] transform(byte[] utf8, long timeoutMs) {
        if (!awaitReady(30000)) {
            Log.w(TAG, "engine not ready: " + engineInfo);
            return null;
        }
        synchronized (lock) {
            String src = new String(utf8, StandardCharsets.UTF_8);
            if (src.startsWith("\uFEFF")) {
                src = src.substring(1);
            }
            input = src;
            output = new StringBuilder(src.length());
            error = null;
            final CountDownLatch latch = new CountDownLatch(1);
            doneLatch = latch;
            final long start = System.currentTimeMillis();
            main.post(() -> {
                try {
                    WebView w = webView;
                    if (w == null) {
                        error = "engine destroyed";
                        latch.countDown();
                        return;
                    }
                    w.evaluateJavascript("window.__ttRun&&window.__ttRun()", null);
                } catch (Throwable t) {
                    error = "eval: " + t.getMessage();
                    latch.countDown();
                }
            });
            try {
                if (!latch.await(timeoutMs, TimeUnit.MILLISECONDS)) {
                    Log.w(TAG, "transform timeout, len=" + src.length());
                    resetEngine();
                    return null;
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return null;
            }
            String err = error;
            if (err != null && !err.isEmpty()) {
                Log.w(TAG, "transform error: " + (err.length() > 300 ? err.substring(0, 300) : err));
                input = null;
                output = null;
                return null;
            }
            String out = output == null ? "" : output.toString();
            input = null;
            output = null;
            Log.i(TAG, "transformed " + src.length() + " -> " + out.length()
                    + " in " + (System.currentTimeMillis() - start) + "ms");
            if (out.isEmpty()) {
                return null;
            }
            return out.getBytes(StandardCharsets.UTF_8);
        }
    }

    private boolean awaitReady(long ms) {
        if (ready) {
            return true;
        }
        try {
            readyLatch.await(ms, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return ready;
    }

    private void resetEngine() {
        synchronized (BabelEngine.class) {
            sInstance = null;
        }
        main.post(() -> {
            WebView w = webView;
            webView = null;
            ready = false;
            try {
                if (w != null) {
                    w.destroy();
                }
            } catch (Throwable ignored) {
            }
        });
    }

    private final class Bridge {
        @JavascriptInterface
        public void ready(String info) {
            engineInfo = info == null ? "" : info;
            ready = true;
            readyLatch.countDown();
            Log.i(TAG, "engine ready: " + engineInfo);
        }

        @JavascriptInterface
        public int inputLength() {
            String s = input;
            return s == null ? 0 : s.length();
        }

        @JavascriptInterface
        public String inputChunk(int start, int len) {
            String s = input;
            if (s == null || start < 0 || start >= s.length()) {
                return "";
            }
            int end = Math.min(s.length(), start + Math.max(0, len));
            return s.substring(start, end);
        }

        @JavascriptInterface
        public void outputChunk(String chunk) {
            StringBuilder b = output;
            if (b != null && chunk != null) {
                b.append(chunk);
            }
        }

        @JavascriptInterface
        public void done(String err) {
            error = err == null ? "" : err;
            CountDownLatch l = doneLatch;
            if (l != null) {
                l.countDown();
            }
        }
    }
}
