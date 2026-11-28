package com.cfks.traeplus;

import android.util.Log;
import android.webkit.JavascriptInterface;
import android.widget.Toast;

/** 注入到「使用账号」WebView 的原生桥：blob 文件保存、日志。 */
public class WebBridge {

    private final WebActivity activity;

    WebBridge(WebActivity activity) {
        this.activity = activity;
    }

    @JavascriptInterface
    public void saveBlob(String name, String dataUrl) {
        activity.handleBlobDownload(name, dataUrl);
    }

    @JavascriptInterface
    public void toast(String msg) {
        activity.runOnUiThread(() ->
                Toast.makeText(activity.getApplicationContext(), msg, Toast.LENGTH_SHORT).show());
    }

    @JavascriptInterface
    public void log(String msg) {
        Log.d("TraeToolsWeb", String.valueOf(msg));
        activity.onPageLog(String.valueOf(msg));
    }

    @JavascriptInterface
    public void sessionExpired(String msg) {
        activity.onSessionExpired(msg);
    }

    @JavascriptInterface
    public void tokenUnauthorized(String url) {
        activity.onTokenUnauthorized();
    }

    @JavascriptInterface
    public void tokenOk(String url) {
        activity.onTokenOk();
    }
}
