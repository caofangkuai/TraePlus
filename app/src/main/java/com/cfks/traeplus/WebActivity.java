package com.cfks.traeplus;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.AlertDialog;
import android.app.DownloadManager;
import android.content.SharedPreferences;
import android.content.ContentValues;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.MediaStore;
import android.util.Base64;
import android.util.Log;
import android.view.View;
import android.webkit.CookieManager;
import android.webkit.DownloadListener;
import android.webkit.JavascriptInterface;
import android.webkit.MimeTypeMap;
import android.webkit.URLUtil;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.ProgressBar;
import android.widget.TextView;

import androidx.activity.OnBackPressedCallback;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.webkit.WebViewCompat;
import androidx.webkit.WebViewFeature;

import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UnsupportedEncodingException;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.GZIPInputStream;
import java.util.zip.InflaterInputStream;

/**
 * 使用指定账号打开 Trae Agent：注入 X-Cloudide-Session Cookie，
 * 并注入通用 polyfill、blob 下载桥、普通文件下载支持。
 */
public class WebActivity extends AppCompatActivity {

    public static final String EXTRA_SESSION = "session";
    public static final String EXTRA_NAME = "name";

    private static final String TAG = "TraeToolsWeb";
    private static final String HOME_URL = "https://www.trae.cn/agent/";
    /** 保存/恢复 WebView 浏览状态，避免 Activity 重建后页面被重置。 */
    private static final String STATE_WEBVIEW = "traetools_webview_state";
    private static final int REQ_STORAGE = 10;
    private static final String DESKTOP_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) "
            + "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36";

    private WebView webView;
    private ProgressBar progressBar;
    private TextView titleView;
    private TextView warningView;
    private String polyfill;
    private boolean sessionExpiredNotified;
    private int chromeMajor;
    private String accountName;
    private String hook;
    private String session;
    private SharedPreferences prefs;
    private ActivityResultLauncher<String> saveDocLauncher;
    private ActivityResultLauncher<Intent> fileChooserLauncher;
    private ValueCallback<Uri[]> pendingFileChooser;
    private byte[] pendingSaveBytes;
    private String pendingSaveHttpUrl;
    private String pendingSaveUa;

    private String pendingUrl;
    private String pendingUserAgent;
    private String pendingContentDisposition;
    private String pendingMime;

    private int interceptedJs;
    private int failedRequests;
    private String originalUa;
    private boolean probed;
    private int reqCount;
    private boolean authRecovering;
    /** 新版内核支持 document-start 注入，主文档不必再用 HttpURLConnection 手工带 cookie 抓取。 */
    private boolean documentStartSupported;
    /** 上次因 302 到登录页做恢复的时间，防止死循环。 */
    private long lastLoginRecoverAt;
    /** 文件选择完成的时间，用于拦截选文件后页面多余的同页重载。 */
    private long lastFilePickAt;
    /** 页面导航计数，用于判断是否发生了重载。 */
    private int pageStartCount;
    /** 本次 Activity 是否从保存的 WebView 状态恢复（说明之前被系统回收过）。 */
    private boolean savedStateRestored;

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_web);
        Ui.applyEdgeToEdge(this, findViewById(R.id.root));

        webView = findViewById(R.id.webView);
        progressBar = findViewById(R.id.webProgress);
        titleView = findViewById(R.id.webTitle);
        warningView = findViewById(R.id.webWarning);

        session = getIntent().getStringExtra(EXTRA_SESSION);
        if (session == null) {
            session = "";
        }
        // 浏览期间提升进程优先级，避免 Android 8.x 在文件选择/切后台时回收进程导致页面重载。
        KeepAliveService.start(this);
        String name = getIntent().getStringExtra(EXTRA_NAME);
        accountName = name;
        titleView.setText(name == null || name.isEmpty() ? "Trae Agent" : name);

        polyfill = Utils.readAsset(this, "polyfill.js");
        hook = buildHook();
        prefs = getSharedPreferences("web_prefs", MODE_PRIVATE);
        saveDocLauncher = registerForActivityResult(
                new ActivityResultContracts.CreateDocument("*/*"), uri -> {
                    if (uri == null) {
                        pendingSaveBytes = null;
                        pendingSaveHttpUrl = null;
                        return;
                    }
                    if (pendingSaveHttpUrl != null) {
                        String u = pendingSaveHttpUrl;
                        String ua = pendingSaveUa;
                        pendingSaveHttpUrl = null;
                        downloadUrlTo(uri, u, ua);
                    } else if (pendingSaveBytes != null) {
                        byte[] b = pendingSaveBytes;
                        pendingSaveBytes = null;
                        writeBytesTo(uri, b);
                    }
                });

        fileChooserLauncher = registerForActivityResult(
                new ActivityResultContracts.StartActivityForResult(),
                result -> {
                    ValueCallback<Uri[]> cb = pendingFileChooser;
                    pendingFileChooser = null;
                    if (cb == null) {
                        diagLog("文件选择结果到达但无等待回调（Activity 可能已重建）");
                        return;
                    }
                    Uri[] uris = null;
                    Intent data = result.getData();
                    if (result.getResultCode() == RESULT_OK && data != null) {
                        if (data.getClipData() != null) {
                            int count = data.getClipData().getItemCount();
                            uris = new Uri[count];
                            for (int i = 0; i < count; i++) {
                                uris[i] = data.getClipData().getItemAt(i).getUri();
                            }
                        } else if (data.getData() != null) {
                            uris = new Uri[]{data.getData()};
                        }
                    }
                    lastFilePickAt = System.currentTimeMillis();
                    diagLog("文件选择完成 code=" + result.getResultCode()
                            + " uris=" + (uris == null ? 0 : uris.length));
                    cb.onReceiveValue(uris);
                });

        findViewById(R.id.btnWebBack).setOnClickListener(v -> finish());
        findViewById(R.id.btnWebReload).setOnClickListener(v -> {
            if (webView != null) {
                authRecovering = false;
                webView.reload();
            }
        });

        if (Build.VERSION.SDK_INT <= 28
                && checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE}, REQ_STORAGE);
        }

        setupWebView();
        // Android 8.x 内存紧张，启动文件选择器或切后台时 Activity 常被系统回收；
        // 若已有保存状态就恢复原页面，避免 onCreate 里重新 loadUrl 造成“刷新”。
        Bundle webState = savedInstanceState == null
                ? null : savedInstanceState.getBundle(STATE_WEBVIEW);
        if (webState != null && !webState.isEmpty()) {
            savedStateRestored = true;
            diagLog("onCreate 检测到保存状态：Activity 曾被系统回收，准备恢复");
            injectSessionCookie();
            // setCookie 是异步落盘的，必须等 CookieManager 能读到会话再恢复，
            // 否则主文档首包不带 cookie，会被服务端 302 到登录页。
            waitCookieThenRestore(webState, 0);
        } else {
            injectCookiesAndLoad();
        }

        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                if (webView != null && webView.canGoBack()) {
                    webView.goBack();
                } else {
                    setEnabled(false);
                    getOnBackPressedDispatcher().onBackPressed();
                }
            }
        });
    }

    @SuppressLint("SetJavaScriptEnabled")
    private void setupWebView() {
        WebSettings s = webView.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        s.setSupportZoom(true);
        s.setBuiltInZoomControls(true);
        s.setDisplayZoomControls(false);
        s.setCacheMode(WebSettings.LOAD_DEFAULT);
        s.setJavaScriptCanOpenWindowsAutomatically(true);
        // 同一窗口打开 target=_blank，登录态才不会跑丢
        s.setSupportMultipleWindows(false);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(true);
        s.setTextZoom(100);

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                // 默认策略是 BOUND + waivedWhenNotVisible=true，切后台渲染进程可被回收。
                // 这里改为 IMPORTANT + 不 waive，切回时页面无需重新加载。
                webView.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false);
            } catch (Throwable t) {
                Log.w(TAG, "setRendererPriorityPolicy: " + t.getMessage());
            }
        }

        originalUa = s.getUserAgentString();

        checkWebViewVersion(s.getUserAgentString());

        CookieManager cm = CookieManager.getInstance();
        cm.setAcceptCookie(true);
        cm.setAcceptThirdPartyCookies(webView, true);
        WebView.setWebContentsDebuggingEnabled(true);

        webView.addJavascriptInterface(new WebBridge(this), "TraeToolsBridge");
        documentStartSupported = WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT);
        installDocumentStartPolyfill();

        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onProgressChanged(WebView view, int newProgress) {
                progressBar.setProgress(newProgress);
            }

            @Override
            public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> filePathCallback,
                                             FileChooserParams params) {
                if (pendingFileChooser != null) {
                    pendingFileChooser.onReceiveValue(null);
                }
                pendingFileChooser = filePathCallback;
                String[] acceptTypes = params == null ? null : params.getAcceptTypes();
                diagLog("选择文件 onShowFileChooser mode=" + (params == null ? -1 : params.getMode())
                        + " accept=" + (acceptTypes == null ? "null" : String.join(",", acceptTypes)));

                Intent intent = new Intent(Intent.ACTION_GET_CONTENT);
                intent.addCategory(Intent.CATEGORY_OPENABLE);
                intent.setType("*/*");
                if (params != null && params.getMode() == FileChooserParams.MODE_OPEN_MULTIPLE) {
                    intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
                }

                List<String> types = new ArrayList<>();
                String[] accept = params == null ? null : params.getAcceptTypes();
                if (accept != null) {
                    for (String raw : accept) {
                        if (raw == null) {
                            continue;
                        }
                        String a = raw.trim().toLowerCase(Locale.ROOT);
                        if (a.isEmpty()) {
                            continue;
                        }
                        if (a.startsWith(".")) {
                            String mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(a.substring(1));
                            if (mime != null && !types.contains(mime)) {
                                types.add(mime);
                            }
                        } else if (a.contains("/") && !types.contains(a)) {
                            types.add(a);
                        }
                    }
                }
                if (types.size() == 1) {
                    intent.setType(types.get(0));
                } else if (types.size() > 1) {
                    intent.putExtra(Intent.EXTRA_MIME_TYPES, types.toArray(new String[0]));
                }

                try {
                    fileChooserLauncher.launch(intent);
                } catch (Exception e) {
                    pendingFileChooser = null;
                    filePathCallback.onReceiveValue(null);
                    Utils.toast(WebActivity.this, "未找到可用的文件选择器");
                    return false;
                }
                return true;
            }

            @Override
            public boolean onConsoleMessage(android.webkit.ConsoleMessage msg) {
                if (msg != null) {
                    String m = msg.message() == null ? "" : msg.message();
                    if (m.length() > 300) {
                        m = m.substring(0, 300) + "…";
                    }
                    diagLog("console[" + msg.messageLevel() + "] " + m
                            + " @" + msg.sourceId() + ":" + msg.lineNumber());
                }
                return false;
            }
        });

        webView.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageStarted(WebView view, String url, android.graphics.Bitmap favicon) {
                failedRequests = 0;
                pageStartCount++;
                if (pageStartCount > 1 && lastFilePickAt > 0
                        && System.currentTimeMillis() - lastFilePickAt < 3000) {
                    diagLog("检测到文件选择后的整页重载（未经过 URL 拦截）");
                }
                diagLog("onPageStarted #" + pageStartCount + " url=" + trimUrl(url)
                        + " 重建=" + (savedStateRestored) + " 首个=" + (pageStartCount == 1));
                // 会话 cookie 未就绪时服务端会 302 到 /api/login：
                // 补种会话后跳回原页面，而不是把用户丢在登录页。
                if (url != null && url.contains("/api/login")) {
                    String redirect = extractRedirectUrl(url);
                    long now = System.currentTimeMillis();
                    if (redirect != null && now - lastLoginRecoverAt > 8000) {
                        lastLoginRecoverAt = now;
                        diagLog("被重定向到登录页，补种会话后返回 " + redirect);
                        injectSessionCookie();
                        view.loadUrl(redirect);
                        return;
                    }
                    diagLog("停留在登录页（重定向恢复已用尽或缺少 redirect_url）");
                }
                // 网页端可能清掉会话 cookie，进入 trae.cn 页面时先确保它还在
                if (url != null && url.startsWith("https://www.trae.cn/")) {
                    ensureSessionCookie();
                }
                // document-start 不可用时尽早注入 hook，才能抓到页面早期的 WebSocket / 请求
                injectScripts(true);
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                injectScripts(true);
                logInjectionState();
                checkPageRendered(url);
                applyErrorBarPref();
                if (prefs.getBoolean("debug_mode", false)
                        && url != null && url.startsWith("https://www.trae.cn/")) {
                    injectEruda();
                }
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest request, android.webkit.WebResourceError error) {
                if (request == null) {
                    return;
                }
                boolean main = request.isForMainFrame();
                if (main || failedRequests < 25) {
                    diagLog((main ? "主页" : "资源") + "加载失败 " + request.getUrl()
                            + " code=" + (error == null ? "?" : error.getErrorCode())
                            + " desc=" + (error == null ? "?" : error.getDescription()));
                    if (!main) {
                        failedRequests++;
                    }
                }
            }

            @Override
            public void onReceivedHttpError(WebView view, WebResourceRequest request, WebResourceResponse errorResponse) {
                if (request == null) {
                    return;
                }
                boolean main = request.isForMainFrame();
                if (main || failedRequests < 25) {
                    diagLog((main ? "主页" : "资源") + " HTTP "
                            + (errorResponse == null ? "?" : errorResponse.getStatusCode())
                            + " " + request.getUrl());
                    if (!main) {
                        failedRequests++;
                    }
                }
            }

            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                try {
                    String reqUrl = request.getUrl() == null ? "" : request.getUrl().toString();
                    if (reqCount < 150 && !isAssetUrl(reqUrl)
                            && !reqUrl.contains("zijieapi.com")
                            && !reqUrl.contains("bytedance.com")) {
                        reqCount++;
                        diagLog("REQ " + request.getMethod() + " " + reqUrl);
                    }
                    if (reqUrl.contains("/cloudide/api/v3/trae/Logout")) {
                        // dashboard 的 UID 融合校验 429 后网页会主动调 Logout 注销会话；
                        // 本地拦截掉，避免服务端把 X-Cloudide-Session 作废。
                        Map<String, String> lh = new java.util.HashMap<>();
                        lh.put("Access-Control-Allow-Origin", "https://www.trae.cn");
                        lh.put("Access-Control-Allow-Credentials", "true");
                        lh.put("Access-Control-Allow-Methods", "POST, OPTIONS");
                        String reqHeaders = request.getRequestHeaders() == null ? null
                                : request.getRequestHeaders().get("Access-Control-Request-Headers");
                        lh.put("Access-Control-Allow-Headers",
                                reqHeaders == null ? "content-type" : reqHeaders);
                        lh.put("Cache-Control", "no-store");
                        if ("OPTIONS".equalsIgnoreCase(request.getMethod())) {
                            return new WebResourceResponse("text/plain", "utf-8",
                                    204, "No Content", lh, new ByteArrayInputStream(new byte[0]));
                        }
                        diagLog("已拦截网页端 Logout，避免会话被服务端注销");
                        byte[] lb = "{\"Result\":{}}".getBytes(StandardCharsets.UTF_8);
                        return new WebResourceResponse("application/json", "utf-8",
                                200, "OK", lh, new ByteArrayInputStream(lb));
                    }
                    if (!documentStartSupported
                            && request.isForMainFrame()
                            && "GET".equalsIgnoreCase(request.getMethod())
                            && reqUrl.startsWith("https://www.trae.cn/agent")) {
                        byte[] page = injectedMainHtml(reqUrl);
                        if (page != null) {
                            WebResourceResponse resp = new WebResourceResponse(
                                    "text/html", "utf-8", new ByteArrayInputStream(page));
                            Map<String, String> headers = new java.util.HashMap<>();
                            headers.put("Cache-Control", "no-cache");
                            resp.setResponseHeaders(headers);
                            diagLog("主页 HTML 已内联注入 polyfill/hook");
                            return resp;
                        }
                    }
                    if (reqUrl.contains("icube-api.bytedance.net")) {
                        // 内网探活/内网 RPC 域名，公网不可达：立即返回 404，避免 10 秒挂起与误判
                        Map<String, String> ih = new java.util.HashMap<>();
                        ih.put("Cache-Control", "no-store");
                        ih.put("Access-Control-Allow-Origin", "*");
                        return new WebResourceResponse("application/json", "utf-8",
                                404, "Not Found", ih, new ByteArrayInputStream(new byte[0]));
                    }
                    if (reqUrl.contains("/__traetools_eruda__.js")) {
                        WebResourceResponse eruda = new WebResourceResponse(
                                "application/javascript", "utf-8", getAssets().open("eruda.js"));
                        Map<String, String> eh = new java.util.HashMap<>();
                        eh.put("Cache-Control", "no-cache");
                        eruda.setResponseHeaders(eh);
                        return eruda;
                    }
                    if (request.isForMainFrame() || !"GET".equalsIgnoreCase(request.getMethod())) {
                        return null;
                    }
                    String url = reqUrl;
                    if (!PageCompat.isJsUrl(url)) {
                        return null;
                    }
                    byte[] body = PageCompat.cached(WebActivity.this, url);
                    if (body == null) {
                        return null;
                    }
                    interceptedJs++;
                    if (interceptedJs <= 30) {
                        diagLog("转译命中 " + url);
                    }
                    WebResourceResponse resp = new WebResourceResponse(
                            "application/javascript", "utf-8", new ByteArrayInputStream(body));
                    Map<String, String> headers = new java.util.HashMap<>();
                    headers.put("Cache-Control", "no-cache");
                    headers.put("Access-Control-Allow-Origin", "*");
                    resp.setResponseHeaders(headers);
                    return resp;
                } catch (Throwable t) {
                    Log.w(TAG, "intercept: " + t.getMessage());
                    return null;
                }
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                String u = request.getUrl() == null ? "" : request.getUrl().toString();
                if (blockSyncNavigation(view, u)) {
                    return true;
                }
                return handleUrl(u);
            }

            @SuppressWarnings("deprecation")
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                String u = url == null ? "" : url;
                if (blockSyncNavigation(view, u)) {
                    return true;
                }
                return handleUrl(u);
            }
        });

        webView.setDownloadListener(new DownloadListener() {
            @Override
            public void onDownloadStart(String url, String userAgent, String contentDisposition,
                                        String mimetype, long contentLength) {
                if (url != null && url.startsWith("blob:")) {
                    evaluateBlobDownload(url, URLUtil.guessFileName(url, contentDisposition, mimetype));
                    return;
                }
                promptSaveHttp(url, userAgent, contentDisposition, mimetype);
            }
        });
    }

    /**
     * 文件选择完成后 3 秒内，页面常会自己整页跳到当前页（等同刷新）。
     * 目标 host+path 与当前页一致时拦掉，避免丢失页面状态；跳转到其它页面不受影响。
     */
    private boolean blockSyncNavigation(WebView view, String url) {
        if (lastFilePickAt <= 0 || System.currentTimeMillis() - lastFilePickAt > 3000) {
            return false;
        }
        String cur = view == null ? null : view.getUrl();
        if (cur == null || cur.isEmpty()) {
            return false;
        }
        try {
            Uri a = Uri.parse(cur);
            Uri b = Uri.parse(url);
            String ah = a.getHost();
            String bh = b.getHost();
            String ap = a.getPath();
            String bp = b.getPath();
            if (ah != null && ah.equals(bh) && ap != null && ap.equals(bp)) {
                lastFilePickAt = 0;
                diagLog("拦截文件选择后的同页导航: " + trimUrl(url));
                return true;
            }
        } catch (Exception ignored) {
        }
        return false;
    }

    private boolean handleUrl(String url) {
        if (url == null || url.isEmpty()) {
            return false;
        }
        if (url.startsWith("blob:")) {
            evaluateBlobDownload(url, "download-" + System.currentTimeMillis());
            return true;
        }
        if (url.startsWith("http://") || url.startsWith("https://")
                || url.startsWith("about:") || url.startsWith("data:")
                || url.startsWith("javascript:")) {
            return false;
        }
        try {
            Intent i;
            if (url.startsWith("intent:")) {
                i = Intent.parseUri(url, Intent.URI_INTENT_SCHEME);
            } else {
                i = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            }
            startActivity(i);
        } catch (Exception e) {
            Utils.toast(this, "无法打开链接：" + url);
        }
        return true;
    }

    private void injectCookiesAndLoad() {
        diagLog("document-start 支持="
                + WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT));
        if (session != null) {
            session = session.trim();
            if (session.regionMatches(true, 0, "X-Cloudide-Session=", 0, 19)) {
                session = session.substring(19);
            }
            session = session.replaceAll("[\\r\\n\\t]", "");
        }
        injectSessionCookie();
        // setCookie 是异步落盘的，等 CookieManager 能读到再 loadUrl，避免首包没带 Session
        waitCookieThenLoad(0);
    }

    private void injectSessionCookie() {
        if (session == null || session.isEmpty()) {
            return;
        }
        try {
            CookieManager cm = CookieManager.getInstance();
            cm.setAcceptCookie(true);
            String cookie = "X-Cloudide-Session=" + session
                    + "; path=/; domain=.trae.cn; secure; HttpOnly; SameSite=Lax";
            cm.setCookie("https://www.trae.cn/", cookie);
            cm.setCookie("https://www.trae.cn/agent/", cookie);
            cm.flush();
        } catch (Exception e) {
            Log.w(TAG, "setCookie: " + e.getMessage());
        }
    }

    /** 导航前检查会话 cookie；已被网页端清掉就补种，已有非空值则不覆盖。 */
    private void ensureSessionCookie() {
        if (session == null || session.isEmpty()) {
            return;
        }
        String current = null;
        try {
            current = CookieManager.getInstance().getCookie("https://www.trae.cn/");
        } catch (Exception ignored) {
        }
        String value = cookieValue(current, "X-Cloudide-Session");
        if (value != null && !value.isEmpty()) {
            return;
        }
        diagLog("会话 cookie 缺失，导航前补种");
        injectSessionCookie();
    }

    private static String cookieValue(String cookieStr, String name) {
        if (cookieStr == null) {
            return null;
        }
        for (String part : cookieStr.split(";")) {
            String p = part.trim();
            int eq = p.indexOf('=');
            if (eq > 0 && p.substring(0, eq).equals(name)) {
                return p.substring(eq + 1);
            }
        }
        return null;
    }

    /** 网页的 GetUserToken 返回 401：补种会话并重载一次，仍 401 则提示重新登录。 */
    void onTokenUnauthorized() {
        runOnUiThread(() -> {
            if (isFinishing() || webView == null) {
                return;
            }
            if (!authRecovering) {
                authRecovering = true;
                diagLog("GetUserToken 401，补种会话并重试");
                Utils.toast(this, "会话 401，已重新注入并重试…");
                injectSessionCookie();
                webView.postDelayed(() -> {
                    if (webView != null && !isFinishing()) {
                        webView.reload();
                    }
                }, 150);
                return;
            }
            diagLog("GetUserToken 401（重试后仍失败）");
            showReauthDialog();
        });
    }

    void onTokenOk() {
        if (authRecovering) {
            diagLog("GetUserToken 200，会话已恢复");
            authRecovering = false;
        }
    }

    private void showReauthDialog() {
        if (sessionExpiredNotified) {
            return;
        }
        sessionExpiredNotified = true;
        try {
            new AlertDialog.Builder(this)
                    .setTitle("登录已过期")
                    .setMessage("重新注入会话后请求仍然 401，说明该账号的 X-Cloudide-Session "
                            + "已被服务端失效。\n请返回账号列表重新登录，再打开这个账号。")
                    .setPositiveButton("返回账号列表", (d, w) -> finish())
                    .setNegativeButton("取消", null)
                    .show();
        } catch (Throwable t) {
            Log.w(TAG, "reauth dialog: " + t.getMessage());
        }
    }

    /** 恢复 WebView 前等待会话 cookie 可读，避免主文档首包丢 cookie 被 302 到登录页。 */
    private void waitCookieThenRestore(final Bundle state, int attempt) {
        if (isFinishing() || webView == null) {
            return;
        }
        String check = null;
        try {
            check = CookieManager.getInstance().getCookie("https://www.trae.cn/agent/");
        } catch (Exception ignored) {
        }
        boolean ready = check != null && check.contains("X-Cloudide-Session=" + session);
        if (!ready && attempt < 15) {
            webView.postDelayed(() -> waitCookieThenRestore(state, attempt + 1), 100);
            return;
        }
        diagLog("恢复 WebView 状态 cookieReady=" + ready + " attempt=" + attempt);
        if (webView.restoreState(state) == null) {
            diagLog("WebView 状态恢复失败，回落到重新加载首页");
            injectCookiesAndLoad();
        }
    }

    /** 从 /api/login?redirect_url=... 中取出原始页面地址。 */
    private static String extractRedirectUrl(String url) {
        try {
            String r = Uri.parse(url).getQueryParameter("redirect_url");
            if (r != null && r.startsWith("https://www.trae.cn/")) {
                return r;
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private void waitCookieThenLoad(int attempt) {
        if (isFinishing() || webView == null) {
            return;
        }
        String check = null;
        try {
            check = CookieManager.getInstance().getCookie("https://www.trae.cn/agent/");
        } catch (Exception ignored) {
        }
        if ((check == null || !check.contains("X-Cloudide-Session=" + session)) && attempt < 15) {
            webView.postDelayed(() -> waitCookieThenLoad(attempt + 1), 100);
            return;
        }
        diagLog("cookie ready=" + (check != null && check.contains("X-Cloudide-Session=" + session))
                + " attempt=" + attempt + " sessionLength=" + (session == null ? 0 : session.length()));
        startPrepareThenLoad();
    }

    private void startPrepareThenLoad() {
        if (isFinishing() || webView == null) {
            return;
        }
        if (!probed) {
            probed = true;
            probeUas();
        }
        // Chrome 94+ 原生支持 class static block，无需预处理
        if (chromeMajor >= 94) {
            webView.loadUrl(HOME_URL);
            return;
        }
        titleView.setText("兼容准备中…");
        warningView.setText("首次打开需要把站点的新语法转译成 WebView " + chromeMajor
                + " 可执行的代码，可能需要 1-3 分钟，完成后会自动打开页面。");
        warningView.setVisibility(View.VISIBLE);
        progressBar.setVisibility(View.VISIBLE);
        new Thread(() -> {
            try {
                PageCompat.prepare(WebActivity.this, HOME_URL, text -> runOnUiThread(() -> {
                    if (!isFinishing()) {
                        titleView.setText(text);
                    }
                }));
            } catch (Throwable t) {
                diagLog("prepare 失败: " + t.getMessage());
            }
            runOnUiThread(() -> {
                if (!isFinishing() && webView != null) {
                    titleView.setText(accountName == null ? "使用账号" : accountName);
                    if (chromeMajor >= 80) {
                        warningView.setVisibility(View.GONE);
                    }
                    webView.loadUrl(HOME_URL);
                }
            });
        }, "compat-prepare").start();
    }

    /**
     * 抓取主文档 HTML，把 polyfill + hook 内联到 head 最前面。
     * WebView 91 不支持 addDocumentStartJavaScript，只能靠这种方式保证先于站点脚本执行。
     */
    @Nullable
    private byte[] injectedMainHtml(String url) {
        try {
            // 旧内核只能用 HTTP 手工抓主文档；cookie 未就绪时不接管，避免把登录页注入 WebView。
            String cookies = null;
            try {
                cookies = CookieManager.getInstance().getCookie(url);
            } catch (Exception ignored) {
            }
            if (session != null && !session.isEmpty()
                    && (cookies == null || !cookies.contains("X-Cloudide-Session=" + session))) {
                diagLog("跳过主文档注入：会话 cookie 未就绪");
                return null;
            }
            byte[] raw = PageCompat.fetchRaw(this, url);
            if (raw == null || raw.length == 0) {
                return null;
            }
            String html = new String(raw, StandardCharsets.UTF_8);
            // 服务端判定未登录时会返回登录页；注入它等于把用户丢到登录页，交给 WebView 原生请求。
            if (html.contains("/api/login") && html.contains("login_platform")) {
                diagLog("跳过主文档注入：响应为登录页");
                return null;
            }
            String js = (polyfill == null ? "" : polyfill) + "\n" + (hook == null ? "" : hook);
            js = js.replace("</script", "<\\/script");
            String tag = "<script>" + js + "</script>";
            int head = html.indexOf("<head>");
            if (head < 0) {
                head = html.indexOf("<head ");
            }
            if (head >= 0) {
                int close = html.indexOf('>', head);
                if (close > 0) {
                    html = html.substring(0, close + 1) + tag + html.substring(close + 1);
                } else {
                    html = tag + html;
                }
            } else {
                html = tag + html;
            }
            return html.getBytes(StandardCharsets.UTF_8);
        } catch (Throwable t) {
            diagLog("HTML 注入失败: " + t.getMessage());
            return null;
        }
    }

    /** 对比原始 UA / 桌面 UA 下服务端返回的 HTML，判断错误页是否由服务端渲染。 */
    private void probeUas() {
        final String raw = originalUa == null ? "" : originalUa;
        new Thread(() -> {
            diagLog("SSR 原始UA: " + PageCompat.probeHome(this, raw));
            diagLog("SSR 桌面UA: " + PageCompat.probeHome(this, DESKTOP_UA));
        }, "ssr-probe").start();
    }

    private void checkWebViewVersion(String ua) {
        String pkgVersion = "";
        try {
            android.content.pm.PackageInfo pi = WebViewCompat.getCurrentWebViewPackage(this);
            if (pi != null) {
                pkgVersion = pi.versionName == null ? "" : pi.versionName;
                diagLog("WebView 包: " + pi.packageName + " " + pkgVersion);
            }
        } catch (Throwable ignored) {
        }
        try {
            String source = ua == null ? "" : ua;
            java.util.regex.Matcher m = java.util.regex.Pattern
                    .compile("Chrome/(\\d+)").matcher(source);
            if (m.find()) {
                chromeMajor = Integer.parseInt(m.group(1));
            }
            if (chromeMajor <= 0 && !pkgVersion.isEmpty()) {
                java.util.regex.Matcher p = java.util.regex.Pattern
                        .compile("^(\\d+)").matcher(pkgVersion);
                if (p.find()) {
                    chromeMajor = Integer.parseInt(p.group(1));
                }
            }
            diagLog("内核 Chrome/" + chromeMajor
                    + " needTranspile=" + (chromeMajor > 0 && chromeMajor < 94));
            if (chromeMajor > 0 && chromeMajor < 94) {
                if (chromeMajor < 80) {
                    warningView.setText("提示：系统 WebView 为 Chrome/" + chromeMajor
                            + "，版本过旧，将尝试转译兼容；如仍白屏请更新「Android System WebView」。");
                } else {
                    warningView.setText("系统 WebView 为 Chrome/" + chromeMajor
                            + "，将自动转译站点新语法以兼容旧内核。");
                }
                warningView.setVisibility(View.VISIBLE);
            }
        } catch (Exception ignored) {
        }
    }

    /** 页面加载完 8 秒后检查是否几乎为空，脚本没跑起来时能直观看到。 */
    private void checkPageRendered(String url) {
        if (webView == null || url == null || !url.startsWith("https://www.trae.cn/")) {
            return;
        }
        webView.postDelayed(() -> {
            if (isFinishing() || webView == null) {
                return;
            }
            webView.evaluateJavascript("(function(){try{var b=document.body;"
                    + "return (b?b.innerText.trim().length:0)+'/'"
                    + "+(document.documentElement?document.documentElement.outerHTML.length:0);}"
                    + "catch(e){return '0/0'}})()", value -> {
                String v = decodeJs(value);
                diagLog("页面渲染检查 text/html=" + v);
                int text = 0;
                try {
                    text = Integer.parseInt(v.split("/")[0].trim());
                } catch (Exception ignored) {
                }
                if (text == 0 && !sessionExpiredNotified) {
                    warningView.setText("页面已加载但内容为空（脚本可能未执行）。"
                            + "返回首页 → 设置 → 查看诊断，可查看运行日志。");
                    warningView.setVisibility(View.VISIBLE);
                }
            });
        }, 8000);
    }

    private static boolean isAssetUrl(String url) {
        if (url == null) {
            return false;
        }
        int q = url.indexOf('?');
        String p = (q >= 0 ? url.substring(0, q) : url).toLowerCase(Locale.ROOT);
        return p.endsWith(".js") || p.endsWith(".mjs") || p.endsWith(".css")
                || p.endsWith(".png") || p.endsWith(".jpg") || p.endsWith(".jpeg")
                || p.endsWith(".gif") || p.endsWith(".svg") || p.endsWith(".webp")
                || p.endsWith(".ico") || p.endsWith(".woff") || p.endsWith(".woff2")
                || p.endsWith(".ttf") || p.endsWith(".otf") || p.endsWith(".map")
                || p.endsWith(".mp4") || p.endsWith(".webm");
    }

    private void logInjectionState() {
        if (webView == null) {
            return;
        }
        webView.evaluateJavascript("(function(){try{return 'poly='+(window.__TraeToolsPolyfill||0)"
                + "+',globalThis='+(typeof globalThis)"
                + "+',blobHook='+(typeof window.__ttDownloadBlob)"
                + "+',bridge='+(typeof window.TraeToolsBridge)"
                + "+',ctrl='+(navigator.serviceWorker&&navigator.serviceWorker.controller?navigator.serviceWorker.controller.scriptURL:'none')"
                + "+',ready='+document.readyState"
                + "+',scripts='+document.scripts.length"
                + "+',html='+(document.documentElement?document.documentElement.outerHTML.length:-1);}"
                + "catch(e){return 'err:'+e.message;}})()",
                value -> diagLog("注入状态 " + value));
    }

    private void installDocumentStartPolyfill() {
        if (polyfill == null || polyfill.isEmpty()) {
            return;
        }
        try {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
                WebViewCompat.addDocumentStartJavaScript(webView, polyfill,
                        Collections.singleton("*"));
                // hook 也放到 document-start，脚本尚未执行时的报错才能被捕获
                if (hook != null && !hook.isEmpty()) {
                    WebViewCompat.addDocumentStartJavaScript(webView, hook,
                            Collections.singleton("*"));
                }
                Log.i(TAG, "document-start polyfill installed, len=" + polyfill.length());
            } else {
                Log.i(TAG, "document-start script unsupported, use onPageStarted fallback");
            }
        } catch (Throwable t) {
            Log.w(TAG, "addDocumentStartJavaScript failed: " + t.getMessage());
        }
    }

    private void injectScripts(boolean withHook) {
        if (webView == null) {
            return;
        }
        try {
            // 站点会使用比 Chrome/91 更新的 API，所有 WebView 都注入通用 polyfill；
            // polyfill 自带 window.__TraeToolsPolyfill 幂等保护。
            if (polyfill != null && !polyfill.isEmpty()) {
                webView.evaluateJavascript(polyfill, null);
            }
            if (withHook && hook != null) {
                webView.evaluateJavascript(hook, null);
            }
        } catch (Exception ignored) {
        }
    }

    void onSessionExpired(String msg) {
        runOnUiThread(() -> {
            if (isFinishing() || sessionExpiredNotified) {
                return;
            }
            sessionExpiredNotified = true;
            diagLog("会话过期(710012001): " + msg);
            try {
                new AlertDialog.Builder(this)
                        .setTitle("登录已过期")
                        .setMessage("当前账号的登录状态已失效（710012001）。\n"
                                + "请返回账号列表重新登录，再打开这个账号。\n\n"
                                + (msg == null ? "" : msg))
                        .setPositiveButton("返回账号列表", (d, w) -> finish())
                        .setNegativeButton("取消", null)
                        .show();
            } catch (Throwable t) {
                Log.w(TAG, "session dialog: " + t.getMessage());
            }
        });
    }

    /** 供 WebBridge 上报页面日志（无法用 adb 时在「诊断」里查看）。 */
    void onPageLog(String msg) {
        if (msg == null) {
            return;
        }
        if (msg.length() > 600) {
            msg = msg.substring(0, 600) + "…";
        }
        // 页面的 console/net 日志量极大（几秒上百条），全写入会把诊断环形缓冲刷满，
        // 关键事件（导航、文件选择、状态恢复）反而被挤掉。这里只保留错误与非 200 响应。
        boolean important = msg.contains("[error]") || msg.contains("ERROR")
                || msg.contains("401") || msg.contains("403")
                || msg.contains("710012001") || msg.contains("FAIL");
        if (important) {
            diagLog("page: " + msg);
        } else {
            Log.d(TAG, "page: " + msg);
        }
    }

    private void diagLog(String msg) {
        Diag.log(TAG, msg);
    }

    /** 供主页「设置 → 查看诊断」读取最近的运行日志。 */
    public static java.util.List<String> recentLogs() {
        return Diag.lines();
    }

    private static String trimUrl(String url) {
        if (url == null) {
            return "null";
        }
        return url.length() > 120 ? url.substring(0, 120) + "…" : url;
    }

    private static String decodeJs(String v) {        if (v == null) {
            return "";
        }
        try {
            return String.valueOf(new org.json.JSONTokener(v).nextValue());
        } catch (Exception e) {
            return v;
        }
    }

    private void injectEruda() {
        if (webView == null) {
            return;
        }
        try {
            String js = "(function(){"
                    + "if(window.eruda){try{eruda.show()}catch(e){}return;}"
                    + "var s=document.createElement('script');"
                    + "s.src='https://www.trae.cn/__traetools_eruda__.js?'+Date.now();"
                    + "s.onload=function(){try{"
                    + "eruda.init({defaultOpened:false,tool:['console','network','elements','resources','sources','info']});"
                    + "}catch(e){try{console.error('eruda init failed',e)}catch(x){}}};"
                    + "s.onerror=function(){try{console.error('eruda script load failed')}catch(e){}};"
                    + "document.documentElement.appendChild(s);})()";
            webView.evaluateJavascript(js, null);
            diagLog("Eruda 已注入");
        } catch (Throwable t) {
            Log.w(TAG, "eruda: " + t.getMessage());
        }
    }

    private void applyErrorBarPref() {
        if (webView == null) {
            return;
        }
        webView.evaluateJavascript("window.__ttSetErrBar&&window.__ttSetErrBar("
                + prefs.getBoolean("error_bar", false) + ")", null);
    }

    private String buildHook() {
        return "(function(){"
                + "if(!window.__ttLogHooked){window.__ttLogHooked=true;try{var L=window.__ttLogs=window.__ttLogs||[];"
                + "var push=function(k,a){try{var s='';for(var i=0;i<a.length;i++){var v=a[i];"
                + "try{s+=(i?' ':'')+(typeof v==='string'?v:(v&&v.message)||JSON.stringify(v))}catch(e){s+=' '+String(v)}}"
                + "L.push([k,s]);if(L.length>400)L.shift()}catch(e){}};"
                + "window.__ttErrBar=false;window.__ttSetErrBar=function(v){window.__ttErrBar=!!v};"
                + "var errBox=function(m){try{m=String(m);"
                + "if(/ResizeObserver loop|Minified React error|slardarWeb not found/.test(m))return;"
                + "L.push(['error',m]);"
                + "try{TraeToolsBridge.log('[error] '+m)}catch(e){}"
                + "if(!window.__ttErrBar)return;"
                + "var d=document.getElementById('__tt_err');"
                + "if(!d){d=document.createElement('div');d.id='__tt_err';"
                + "d.style.cssText='position:fixed;left:0;right:0;top:0;z-index:2147483647;background:rgba(150,0,0,.92);color:#fff;font:11px/1.4 monospace;padding:4px 22px 4px 6px;max-height:35%;overflow:auto;white-space:pre-wrap';"
                + "var b=document.createElement('span');b.textContent='×';"
                + "b.style.cssText='position:absolute;right:8px;top:2px;font:16px monospace;cursor:pointer';"
                + "b.onclick=function(){d.remove()};d.appendChild(b);"
                + "(document.body||document.documentElement).appendChild(d);}"
                + "var line=document.createElement('div');line.textContent=m;d.appendChild(line);}catch(e){}};"
                + "window.__ttErr=errBox;"
                + "var netLog=function(kind,status,u,body){try{var s=String(u||'').split('?')[0];"
                + "if(status<400&&/\\.(js|css|mjs|map|png|jpe?g|gif|svg|webp|ico|woff2?|ttf|otf)($|\\?)/i.test(s))return;"
                + "var code='';if(body){try{var j=JSON.parse(body);"
                + "if(j&&j.code!==undefined&&j.code!==0&&j.code!=='0'){code=' code='+j.code+' '+(j.msg||j.message||'')}}catch(e){}}"
                + "var tag=kind+' '+status+' '+(s.length>150?s.slice(0,150)+'…':s)+code;"
                + "L.push(['net',tag]);if(L.length>400)L.shift();"
                + "try{TraeToolsBridge.log('[net] '+tag)}catch(e){}"
                + "if(s.indexOf('/common/GetUserToken')>=0){"
                + "if(status===401){try{TraeToolsBridge.tokenUnauthorized(s)}catch(e){}}"
                + "else if(status===200){try{TraeToolsBridge.tokenOk(s)}catch(e){}}}"
                + "if(status>=400)errBox('HTTP '+status+' '+s);"
                + "if(body&&s.indexOf('api.trae.cn')>=0&&String(body).indexOf('710012001')>=0){"
                + "errBox('API 710012001 '+s+' '+String(body).slice(0,300));"
                + "try{TraeToolsBridge.sessionExpired(String(body).slice(0,300))}catch(e){}}"
                + "}catch(e){}};"
                + "try{var of=window.fetch;if(of){window.fetch=function(i,init){"
                + "var u=typeof i==='string'?i:((i&&i.url)||'');var p=of.apply(this,arguments);"
                + "try{p.then(function(r){try{var ct=(r.headers&&r.headers.get&&r.headers.get('content-type'))||'';"
                + "if(ct.indexOf('json')>=0){r.clone().text().then(function(b){netLog('fetch',r.status,u,b)},"
                + "function(){netLog('fetch',r.status,u,'')})}else{netLog('fetch',r.status,u,'')}}catch(e){}},"
                + "function(e){errBox('FETCH FAIL '+String(u).split('?')[0]+' '+(e&&e.message||e))})}catch(e){}return p;}}}catch(e){}"
                + "try{var oo=XMLHttpRequest.prototype.open,os=XMLHttpRequest.prototype.send;"
                + "XMLHttpRequest.prototype.open=function(m,u){this.__ttU=u;return oo.apply(this,arguments)};"
                + "XMLHttpRequest.prototype.send=function(){var x=this;"
                + "try{x.addEventListener('loadend',function(){var b='';try{"
                + "if(/json/i.test(x.getResponseHeader('content-type')||''))b=String(x.responseText||'')}catch(e){}"
                + "netLog('xhr',x.status||'ERR',String(x.__ttU||''),b)})}catch(e){}"
                + "return os.apply(this,arguments)};}catch(e){}"
                + "['log','info','warn','error'].forEach(function(k){var o=console[k];"
                + "console[k]=function(){push(k,arguments);"
                + "if(k==='error'){var s='';try{s=Array.prototype.join.call(arguments,' ')}catch(e){}"
                + "if(s.indexOf('[TraeTools]')!==0){try{TraeToolsBridge.log('[console] '+s.slice(0,300))}catch(e){}}}"
                + "return o.apply(console,arguments)}});"
                + "window.addEventListener('error',function(e){errBox((e.message||'')+' @ '+(e.filename||'')+':'+(e.lineno||0))});"
                + "window.addEventListener('error',function(e){try{var t=e.target;"
                + "if(t&&t!==window&&(t.src||t.href)){errBox('RESOURCE FAIL '+(t.tagName||'')+' '+(t.src||t.href))}}catch(x){}},true);"
                + "window.addEventListener('unhandledrejection',function(e){errBox('unhandledrejection '+((e.reason&&e.reason.stack)||e.reason))});"
                + "try{var oRE=window.reportError;window.reportError=function(e){"
                + "try{errBox('reportError '+((e&&e.stack)||e))}catch(x){}"
                + "if(oRE)return oRE.apply(window,arguments)}}catch(e){}"
                + "try{var OWS=window.WebSocket;if(OWS){var NWS=function(u,p){"
                + "try{TraeToolsBridge.log('[net] ws new '+String(u))}catch(e){}"
                + "var ws=p?new OWS(u,p):new OWS(u);try{"
                + "ws.addEventListener('open',function(){try{TraeToolsBridge.log('[net] ws open '+String(u))}catch(e){}});"
                + "ws.addEventListener('error',function(){errBox('WS ERROR '+String(u))});"
                + "ws.addEventListener('close',function(ev){try{TraeToolsBridge.log('[net] ws close '+(ev&&ev.code)+' '+String(u))}catch(e){}})"
                + "}catch(e){}return ws};NWS.prototype=OWS.prototype;"
                + "['CONNECTING','OPEN','CLOSING','CLOSED'].forEach(function(k){NWS[k]=OWS[k]});"
                + "window.WebSocket=NWS}}catch(e){}"
                + "try{var OW=window.Worker;if(OW){var NW=function(u,o){var w=o?new OW(u,o):new OW(u);try{"
                + "w.addEventListener('error',function(e){errBox('WORKER ERROR '+((e&&e.message)||'')+' '+u)})}catch(x){}return w};"
                + "NW.prototype=OW.prototype;window.Worker=NW}}catch(e){}"

                + "}catch(e){}}"
                + "if(window.__ttHooked)return;window.__ttHooked=true;"
                + "function saveBlob(name,blob){try{var r=new FileReader();"
                + "r.onloadend=function(){try{TraeToolsBridge.saveBlob(name||('download-'+Date.now()),String(r.result));}"
                + "catch(e){}};r.readAsDataURL(blob);}catch(e){}}"
                + "window.__ttDownloadBlob=function(url,name){try{fetch(url).then(function(res){return res.blob();})"
                + ".then(function(b){saveBlob(name,b);}).catch(function(){try{TraeToolsBridge.toast('blob 下载失败');}catch(e){}});}catch(e){}};"
                + "document.addEventListener('click',function(e){var t=e.target;var a=t&&t.closest?t.closest('a[href]'):null;"
                + "if(!a)return;var href=a.getAttribute('href')||'';var dl=a.getAttribute('download');"
                + "if(href.indexOf('blob:')===0){e.preventDefault();e.stopPropagation();"
                + "window.__ttDownloadBlob(href,dl||('download-'+Date.now()));}"
                + "else if(dl&&href.indexOf('data:')===0){e.preventDefault();e.stopPropagation();"
                + "try{TraeToolsBridge.saveBlob(dl,href);}catch(err){}}},true);"
                + "})();";
    }

    private void evaluateBlobDownload(String url, String name) {
        if (webView == null) {
            return;
        }
        try {
            String js = "try{window.__ttDownloadBlob(" + JSONObject.quote(url) + ","
                    + JSONObject.quote(name) + ")}catch(e){TraeToolsBridge.log('blob:'+e)}";
            webView.evaluateJavascript(js, null);
        } catch (Exception ignored) {
        }
    }

    /* ---------------------------------------------------------- 下载 */

    private boolean storageReady() {
        return Build.VERSION.SDK_INT > 28
                || checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                == PackageManager.PERMISSION_GRANTED;
    }

    private void enqueueDownload(String url, String userAgent, String contentDisposition,
                                 String mimetype) {
        if (url == null || url.isEmpty()) {
            return;
        }
        if (!storageReady()) {
            pendingUrl = url;
            pendingUserAgent = userAgent;
            pendingContentDisposition = contentDisposition;
            pendingMime = mimetype;
            Utils.toast(this, "请先授予存储权限，随后会自动开始下载");
            requestPermissions(new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE}, REQ_STORAGE);
            return;
        }
        doEnqueue(url, userAgent, contentDisposition, mimetype);
    }

    private void doEnqueue(String url, String userAgent, String contentDisposition, String mimetype) {
        try {
            String fileName = URLUtil.guessFileName(url, contentDisposition, mimetype);
            if (fileName == null || fileName.trim().isEmpty()) {
                fileName = "download-" + System.currentTimeMillis();
            }
            DownloadManager.Request req = new DownloadManager.Request(Uri.parse(url));
            req.setMimeType(mimetype);
            String cookie = CookieManager.getInstance().getCookie(url);
            if (cookie != null && !cookie.isEmpty()) {
                req.addRequestHeader("Cookie", cookie);
            }
            if (userAgent != null && !userAgent.isEmpty()) {
                req.addRequestHeader("User-Agent", userAgent);
            }
            req.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
            req.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, fileName);
            req.allowScanningByMediaScanner();
            DownloadManager dm = (DownloadManager) getSystemService(DOWNLOAD_SERVICE);
            if (dm != null) {
                dm.enqueue(req);
                Utils.toast(this, "开始下载：" + fileName);
            }
        } catch (Exception e) {
            Utils.toast(this, "下载失败：" + e.getMessage());
        }
    }

    /** 由 WebBridge 调用：保存 blob/dataURL 文件。 */
    public void handleBlobDownload(final String name, final String dataUrl) {
        if (dataUrl == null || !dataUrl.startsWith("data:")) {
            return;
        }
        App.get().io().execute(() -> {
            try {
                int comma = dataUrl.indexOf(',');
                if (comma < 0) {
                    return;
                }
                String meta = dataUrl.substring(5, comma);
                String mime = meta;
                int semi = meta.indexOf(';');
                if (semi >= 0) {
                    mime = meta.substring(0, semi);
                }
                boolean base64 = meta.contains("base64");
                String payload = dataUrl.substring(comma + 1);
                byte[] bytes;
                if (base64) {
                    bytes = Base64.decode(payload, Base64.DEFAULT);
                } else {
                    try {
                        bytes = URLDecoder.decode(payload, "UTF-8").getBytes("UTF-8");
                    } catch (UnsupportedEncodingException e) {
                        bytes = payload.getBytes();
                    }
                }
                String fileName = Utils.sanitizeFileName(name);
                if (!fileName.contains(".")) {
                    fileName = fileName + extensionFor(mime);
                }
                final byte[] data = bytes;
                final String suggested = fileName;
                final String outMime = mime.isEmpty() ? "application/octet-stream" : mime;
                runOnUiThread(() -> promptSaveBytes(suggested, data));
            } catch (Exception e) {
                final String msg = e.getMessage();
                runOnUiThread(() -> Utils.toast(this, "保存失败：" + msg));
            }
        });
    }

    /** 弹系统文件保存器，由用户决定文件名与保存路径。 */
    private void promptSaveBytes(String fileName, byte[] data) {
        pendingSaveHttpUrl = null;
        pendingSaveBytes = data;
        saveDocLauncher.launch(fileName == null || fileName.trim().isEmpty()
                ? "download-" + System.currentTimeMillis() : fileName);
    }

    /** 远程链接下载：同样交给系统文件保存器选择名称与路径。 */
    private void promptSaveHttp(String url, String ua, String contentDisposition, String mime) {
        if (url == null || url.isEmpty()) {
            return;
        }
        String name = URLUtil.guessFileName(url, contentDisposition, mime);
        if (name == null || name.trim().isEmpty()) {
            name = "download-" + System.currentTimeMillis();
        }
        pendingSaveBytes = null;
        pendingSaveHttpUrl = url;
        pendingSaveUa = ua;
        saveDocLauncher.launch(name);
    }

    private void downloadUrlTo(Uri target, String url, String ua) {
        App.get().io().execute(() -> {
            HttpURLConnection conn = null;
            try {
                conn = (HttpURLConnection) new URL(url).openConnection();
                conn.setConnectTimeout(20000);
                conn.setReadTimeout(60000);
                String agent = (ua == null || ua.isEmpty()) ? originalUa : ua;
                if (agent != null && !agent.isEmpty()) {
                    conn.setRequestProperty("User-Agent", agent);
                }
                String cookie = CookieManager.getInstance().getCookie(url);
                if (cookie != null && !cookie.isEmpty()) {
                    conn.setRequestProperty("Cookie", cookie);
                }
                conn.connect();
                try (InputStream in = conn.getInputStream();
                     OutputStream out = getContentResolver().openOutputStream(target)) {
                    if (out == null) {
                        throw new Exception("无法写入文件");
                    }
                    byte[] buf = new byte[64 * 1024];
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        out.write(buf, 0, n);
                    }
                }
                runOnUiThread(() -> Utils.toast(this, "已保存"));
            } catch (Exception e) {
                final String msg = e.getMessage();
                runOnUiThread(() -> Utils.toast(this, "下载失败：" + msg));
            } finally {
                if (conn != null) {
                    conn.disconnect();
                }
            }
        });
    }

    private void writeBytesTo(Uri target, byte[] data) {
        App.get().io().execute(() -> {
            try (OutputStream out = getContentResolver().openOutputStream(target)) {
                if (out == null) {
                    throw new Exception("无法写入文件");
                }
                out.write(data);
                runOnUiThread(() -> Utils.toast(this, "已保存"));
            } catch (Exception e) {
                final String msg = e.getMessage();
                runOnUiThread(() -> Utils.toast(this, "保存失败：" + msg));
            }
        });
    }

    private void saveBytes(String fileName, String mime, byte[] data) throws Exception {
        if (Build.VERSION.SDK_INT >= 29) {
            ContentValues cv = new ContentValues();
            cv.put(MediaStore.Downloads.DISPLAY_NAME, fileName);
            cv.put(MediaStore.Downloads.MIME_TYPE, mime);
            cv.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
            cv.put(MediaStore.Downloads.IS_PENDING, 1);
            Uri uri = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
            if (uri == null) {
                throw new Exception("无法创建下载文件");
            }
            try (OutputStream os = getContentResolver().openOutputStream(uri)) {
                if (os == null) {
                    throw new Exception("无法写入下载文件");
                }
                os.write(data);
            }
            cv.clear();
            cv.put(MediaStore.Downloads.IS_PENDING, 0);
            getContentResolver().update(uri, cv, null, null);
        } else {
            if (!storageReady()) {
                throw new Exception("缺少存储权限");
            }
            File dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
            if (!dir.exists() && !dir.mkdirs()) {
                throw new Exception("无法创建下载目录");
            }
            File file = new File(dir, fileName);
            int i = 1;
            int dot = fileName.lastIndexOf('.');
            String base = dot > 0 ? fileName.substring(0, dot) : fileName;
            String ext = dot > 0 ? fileName.substring(dot) : "";
            while (file.exists()) {
                file = new File(dir, base + "(" + i + ")" + ext);
                i++;
            }
            try (FileOutputStream fos = new FileOutputStream(file)) {
                fos.write(data);
            }
            android.media.MediaScannerConnection.scanFile(this,
                    new String[]{file.getAbsolutePath()}, new String[]{mime}, null);
        }
    }

    private static String extensionFor(String mime) {
        if (mime == null) {
            return ".bin";
        }
        switch (mime.toLowerCase(Locale.US)) {
            case "image/png":
                return ".png";
            case "image/jpeg":
                return ".jpg";
            case "image/gif":
                return ".gif";
            case "image/webp":
                return ".webp";
            case "application/pdf":
                return ".pdf";
            case "text/plain":
                return ".txt";
            case "text/csv":
                return ".csv";
            case "application/zip":
                return ".zip";
            case "application/json":
                return ".json";
            default:
                return ".bin";
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_STORAGE) {
            boolean granted = grantResults.length > 0
                    && grantResults[0] == PackageManager.PERMISSION_GRANTED;
            if (granted && pendingUrl != null) {
                doEnqueue(pendingUrl, pendingUserAgent, pendingContentDisposition, pendingMime);
                pendingUrl = null;
            } else if (!granted) {
                Utils.toast(this, "未授予存储权限，无法保存下载文件");
            }
        }
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        // 页面可能正被系统回收，把当前 URL/历史/表单状态存下来，重建后恢复。
        if (webView != null) {
            try {
                Bundle state = new Bundle();
                webView.saveState(state);
                if (!state.isEmpty()) {
                    outState.putBundle(STATE_WEBVIEW, state);
                    diagLog("onSaveInstanceState 已保存 WebView 状态");
                }
            } catch (Exception ignored) {
            }
        }
    }

    @Override
    protected void onPause() {
        if (webView != null) {
            webView.onPause();
        }
        super.onPause();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (webView != null) {
            webView.onResume();
        }
    }

    @Override
    protected void onDestroy() {
        if (webView != null) {
            try {
                webView.removeJavascriptInterface("TraeToolsBridge");
                webView.loadUrl("about:blank");
                webView.destroy();
            } catch (Exception ignored) {
            }
            webView = null;
        }
        if (isFinishing()) {
            KeepAliveService.stop(this);
        }
        super.onDestroy();
    }
}
