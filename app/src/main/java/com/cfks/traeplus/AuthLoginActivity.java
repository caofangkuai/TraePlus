package com.cfks.traeplus;

import android.annotation.SuppressLint;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.webkit.CookieManager;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import androidx.activity.OnBackPressedCallback;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.webkit.WebViewCompat;
import androidx.webkit.WebViewFeature;

import org.json.JSONObject;

import java.util.Collections;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * App 内授权登录：加载 trae.cn 授权 URL，登录后直接读取 WebView Cookie 中的
 * X-Cloudide-Session（同 App WebView 的 cookie 可读明文）。
 */
public class AuthLoginActivity extends AppCompatActivity {

    public static final String EXTRA_AUTH_URL = "auth_url";
    public static final String EXTRA_SESSION = "session";
    public static final String EXTRA_REFRESH_TOKEN = "refresh_token";
    public static final String EXTRA_TOKEN = "token";
    public static final String EXTRA_DEVICE_ID = "device_id";
    public static final String EXTRA_MODE_SOLO = "mode_solo";

    private static final String CALLBACK = ApiClient.CALLBACK_URL;

    private WebView webView;
    private TextView statusView;
    private ProgressBar progressBar;
    private String polyfill;
    private String refreshToken = "";
    private final Handler handler = new Handler(Looper.getMainLooper());
    private Runnable poller;
    private boolean sessionFound;

    private boolean soloMode;
    private String soloVerifier = "";
    private String soloDeviceId = "";
    private String soloMachineId = "";
    private String soloToken = "";
    private boolean exchanging;

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_auth_login);
        Ui.applyEdgeToEdge(this, findViewById(R.id.root));
        setResult(RESULT_CANCELED);

        webView = findViewById(R.id.authWeb);
        statusView = findViewById(R.id.authStatus);
        progressBar = findViewById(R.id.authProgress);
        polyfill = Utils.readAsset(this, "polyfill.js");

        findViewById(R.id.btnAuthCancel).setOnClickListener(v -> {
            setResult(RESULT_CANCELED);
            finish();
        });
        findViewById(R.id.btnAuthDone).setOnClickListener(v -> finishWithResult());

        setupWebView();

        soloMode = getIntent().getBooleanExtra(EXTRA_MODE_SOLO, false);
        String url;
        if (soloMode) {
            soloVerifier = ApiClient.randomVerifier();
            soloDeviceId = Utils.randomDeviceId();
            soloMachineId = ApiClient.randomMachineId();
            url = ApiClient.buildSoloAuthUrl(CALLBACK, soloDeviceId, soloMachineId, soloVerifier);
            statusView.setText("请在页面完成 SOLO 登录，完成后会自动换取授权码。");
        } else {
            url = getIntent().getStringExtra(EXTRA_AUTH_URL);
            if (url == null || url.trim().isEmpty()) {
                url = ApiClient.buildAuthUrl(CALLBACK);
            }
        }
        final String loadUrl = url;

        // 清空旧 Cookie，确保登录的是新账号
        CookieManager cm = CookieManager.getInstance();
        cm.removeAllCookies(value -> runOnUiThread(() -> webView.loadUrl(loadUrl)));

        if (!soloMode) {
            startPolling();
        }

        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                if (webView.canGoBack()) {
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
        s.setSupportMultipleWindows(false);
        // 桌面 UA 更容易拿到完整登录页
        s.setUserAgentString(s.getUserAgentString().replace("Mobile", ""));

        CookieManager cm = CookieManager.getInstance();
        cm.setAcceptCookie(true);
        cm.setAcceptThirdPartyCookies(webView, true);
        WebView.setWebContentsDebuggingEnabled(true);

        try {
            if (polyfill != null && !polyfill.isEmpty()
                    && WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
                WebViewCompat.addDocumentStartJavaScript(webView, polyfill,
                        Collections.singleton("*"));
            }
        } catch (Throwable ignored) {
        }

        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onProgressChanged(WebView view, int newProgress) {
                progressBar.setProgress(newProgress);
            }
        });

        webView.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageStarted(WebView view, String url, android.graphics.Bitmap favicon) {
                injectPolyfill();
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                injectPolyfill();
                if (!soloMode) {
                    checkSession();
                }
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                String u = request.getUrl() == null ? "" : request.getUrl().toString();
                if (u.startsWith(CALLBACK)) {
                    if (soloMode) {
                        captureSoloCallback(u);
                    } else {
                        captureCallback(u);
                    }
                    return true;
                }
                return handleScheme(u);
            }

            @SuppressWarnings("deprecation")
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                if (url != null && url.startsWith(CALLBACK)) {
                    if (soloMode) {
                        captureSoloCallback(url);
                    } else {
                        captureCallback(url);
                    }
                    return true;
                }
                return handleScheme(url == null ? "" : url);
            }

            @Override
            public void onReceivedError(WebView view, int errorCode, String description, String failingUrl) {
                statusView.setTextColor(ContextCompat.getColor(AuthLoginActivity.this, R.color.danger));
                statusView.setText("页面加载失败：" + description + "（可检查网络后重试）");
            }
        });
    }

    private void injectPolyfill() {
        if (polyfill != null && !polyfill.isEmpty()) {
            webView.evaluateJavascript(polyfill, null);
        }
    }

    private boolean handleScheme(String url) {
        if (url == null || url.isEmpty()) {
            return false;
        }
        if (url.startsWith("http://") || url.startsWith("https://")
                || url.startsWith("about:") || url.startsWith("data:")
                || url.startsWith("blob:") || url.startsWith("javascript:")) {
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
        } catch (Exception ignored) {
        }
        return true;
    }

    private void captureCallback(String url) {
        String token = "";
        try {
            token = Uri.parse(url).getQueryParameter("refreshToken");
        } catch (Exception ignored) {
        }
        if (token == null || token.isEmpty()) {
            Matcher m = Pattern.compile("refreshToken=([^&#]+)").matcher(url);
            if (m.find()) {
                try {
                    token = Uri.decode(m.group(1));
                } catch (Exception ignored) {
                }
            }
        }
        if (token != null && !token.isEmpty()) {
            refreshToken = token;
            statusView.setTextColor(ContextCompat.getColor(this, R.color.success));
            statusView.setText("已收到授权回调（refreshToken），正在读取登录会话…");
        }
        handler.postDelayed(this::checkSession, 400);
    }

    /**
     * SOLO 授权回调：取授权码 → 换 Cloud-IDE-JWT。
     *
     * 新版 trae.cn 的 /authorization 在带 PKCE 参数时，不再回调 ?code=，
     * 而是回调 ?authCodeInfo=<JSON>，授权码在该 JSON 的 AuthCode 字段里
     * （桌面端 convertCredentialToUserInfo 的解析口径）。
     * 这里同时兼容旧版 ?code= / ?authCode= 与新版 authCodeInfo。
     */
    private void captureSoloCallback(String url) {
        if (exchanging) {
            return;
        }
        String code = extractSoloAuthCode(url);
        if (code.isEmpty()) {
            String session = readSession();
            if (session != null && !session.isEmpty()) {
                // 网页登录已经建立了会话，只是授权码回调格式不认识：
                // 直接按会话登录成功处理，避免误报「找不到 code」。
                sessionFound = true;
                statusView.setTextColor(ContextCompat.getColor(this, R.color.success));
                statusView.setText("✓ 已完成 SOLO 登录，正在添加账号…");
                handler.postDelayed(this::finishWithResult, 500);
            } else {
                statusView.setTextColor(ContextCompat.getColor(this, R.color.danger));
                statusView.setText(soloCallbackError(url));
            }
            return;
        }
        startSoloExchange(code);
    }

    private void startSoloExchange(final String authCode) {
        if (exchanging) {
            return;
        }
        exchanging = true;
        statusView.setTextColor(ContextCompat.getColor(this, R.color.muted));
        statusView.setText("正在换取 Token…");

        final String verifier = soloVerifier;
        final String deviceId = soloDeviceId;
        final String machineId = soloMachineId;
        new Thread(() -> {
            String token = null;
            String error = null;
            try {
                token = ApiClient.exchangeSoloToken(authCode, verifier, deviceId, machineId);
            } catch (Throwable t) {
                error = t.getMessage() == null ? t.toString() : t.getMessage();
            }
            final String fToken = token;
            final String fError = error == null || error.isEmpty() ? "未知错误" : error;
            runOnUiThread(() -> {
                exchanging = false;
                if (fToken != null && !fToken.isEmpty()) {
                    soloToken = fToken;
                    statusView.setTextColor(ContextCompat.getColor(this, R.color.success));
                    statusView.setText("✓ 已获取 SOLO Token，正在读取登录会话…");
                    handler.postDelayed(this::finishWithResult, 600);
                    return;
                }
                String session = readSession();
                if (session != null && !session.isEmpty()) {
                    // 会话已可用，但 Token 换取失败：展示可复制的错误，由用户决定重试或直接继续。
                    showSoloTokenError(authCode, fError);
                } else {
                    statusView.setTextColor(ContextCompat.getColor(this, R.color.danger));
                    statusView.setText("换取 Token 失败：" + fError);
                }
            });
        }, "solo-exchange").start();
    }

    /** Token 换取失败但会话可用时的选择弹窗：错误可复制，支持重试或直接添加账号。 */
    private void showSoloTokenError(final String authCode, final String error) {
        if (isFinishing() || isDestroyed()) {
            return;
        }
        float density = getResources().getDisplayMetrics().density;
        int pad = (int) (20 * density);

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(pad, (int) (8 * density), pad, 0);

        TextView tip = new TextView(this);
        tip.setText("登录会话已获取，但 Token 换取失败。错误信息如下，可长按选择：");
        tip.setTextSize(13);
        tip.setTextColor(ContextCompat.getColor(this, R.color.muted));

        TextView detail = new TextView(this);
        detail.setText(error);
        detail.setTextSize(13);
        detail.setTextIsSelectable(true);
        detail.setTextColor(ContextCompat.getColor(this, R.color.danger));
        detail.setPadding(0, (int) (10 * density), 0, 0);

        Button copy = new Button(this);
        copy.setText("复制错误信息");
        copy.setAllCaps(false);

        box.addView(tip, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        box.addView(detail, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        box.addView(copy, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("Token 换取失败")
                .setView(box)
                .setPositiveButton("重试", (d, w) -> startSoloExchange(authCode))
                .setNegativeButton("直接添加账号", (d, w) -> continueWithSession())
                .setCancelable(false)
                .create();
        copy.setOnClickListener(v -> {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("SOLO Token error", error));
                Utils.toast(this, "已复制错误信息");
            }
        });
        dialog.show();
    }

    private void continueWithSession() {
        sessionFound = true;
        statusView.setTextColor(ContextCompat.getColor(this, R.color.success));
        statusView.setText("✓ 已获取登录会话，正在添加账号…");
        handler.postDelayed(this::finishWithResult, 600);
    }

    /** 从 SOLO 回调里提取授权码，兼容 authCodeInfo / code / authCode。 */
    private static String extractSoloAuthCode(String url) {
        if (url == null || url.isEmpty()) {
            return "";
        }
        String code = queryParam(url, "code");
        if (code.isEmpty()) {
            code = queryParam(url, "authCode");
        }
        if (!code.isEmpty()) {
            return code.trim();
        }
        String info = queryParam(url, "authCodeInfo");
        if (info.isEmpty()) {
            return "";
        }
        String json = info;
        // 少数情况下 JSON 会被二次 URL 编码，最多再解一层。
        for (int i = 0; i < 2 && !json.trim().startsWith("{"); i++) {
            try {
                json = Uri.decode(json);
            } catch (Exception e) {
                break;
            }
        }
        try {
            JSONObject o = new JSONObject(json);
            code = o.optString("AuthCode", "");
            if (code.isEmpty()) {
                code = o.optString("authCode", "");
            }
            if (code.isEmpty()) {
                code = o.optString("code", "");
            }
        } catch (Exception ignored) {
            Matcher m = Pattern.compile("\"AuthCode\"\\s*:\\s*\"([^\"]*)\"").matcher(json);
            if (m.find()) {
                code = m.group(1);
            }
        }
        return code == null ? "" : code.trim();
    }

    /** 读取回调中的 query 参数（优先用 Uri，失败时手写解析）。 */
    private static String queryParam(String url, String name) {
        try {
            String v = Uri.parse(url).getQueryParameter(name);
            if (v != null && !v.isEmpty()) {
                return v;
            }
        } catch (Exception ignored) {
        }
        Matcher m = Pattern.compile("[?&]" + Pattern.quote(name) + "=([^&#]*)").matcher(url);
        if (m.find()) {
            try {
                return Uri.decode(m.group(1));
            } catch (Exception ignored) {
            }
        }
        return "";
    }

    private static String soloCallbackError(String url) {
        String errorCode = queryParam(url, "error_code");
        String errorMsg = queryParam(url, "error_msg");
        if ((!errorCode.isEmpty() && !"0".equals(errorCode))
                || !errorMsg.isEmpty()) {
            return "SOLO 授权失败：" + (errorMsg.isEmpty() ? "错误码 " + errorCode : errorMsg);
        }
        return "授权回调中未找到授权码，请返回重试";
    }

    private String readSession() {
        try {
            String cookies = CookieManager.getInstance().getCookie(ApiClient.WEB_BASE);
            return extractCookie(cookies, "X-Cloudide-Session");
        } catch (Exception e) {
            return null;
        }
    }

    private void startPolling() {
        poller = new Runnable() {
            @Override
            public void run() {
                checkSession();
                handler.postDelayed(this, 1000);
            }
        };
        handler.postDelayed(poller, 800);
    }

    private void checkSession() {
        String cookies;
        try {
            cookies = CookieManager.getInstance().getCookie(ApiClient.WEB_BASE);
        } catch (Exception e) {
            return;
        }
        String session = extractCookie(cookies, "X-Cloudide-Session");
        if (session != null && !session.isEmpty()) {
            sessionFound = true;
            statusView.setTextColor(ContextCompat.getColor(this, R.color.success));
            statusView.setText("✓ 已检测到登录凭证，点右上角「完成」返回");
        } else if (!sessionFound) {
            statusView.setTextColor(ContextCompat.getColor(this, R.color.muted));
            statusView.setText("请在本页完成 trae.cn 登录，登录成功后会自动识别。");
        }
    }

    private void finishWithResult() {
        String session = null;
        try {
            String cookies = CookieManager.getInstance().getCookie(ApiClient.WEB_BASE);
            session = extractCookie(cookies, "X-Cloudide-Session");
        } catch (Exception ignored) {
        }
        if (soloMode) {
            if ((session == null || session.isEmpty())
                    && (soloToken == null || soloToken.isEmpty())) {
                Utils.toast(this, "尚未完成 SOLO 登录");
                return;
            }
            Intent data = new Intent();
            if (session != null && !session.isEmpty()) {
                data.putExtra(EXTRA_SESSION, session);
            }
            if (soloToken != null && !soloToken.isEmpty()) {
                data.putExtra(EXTRA_TOKEN, soloToken);
            }
            if (soloDeviceId != null && !soloDeviceId.isEmpty()) {
                // 登录时绑定的设备号，后续领取赠送权益/签到要沿用同一个。
                data.putExtra(EXTRA_DEVICE_ID, soloDeviceId);
            }
            setResult(RESULT_OK, data);
            finish();
            return;
        }
        if (session == null || session.isEmpty()) {
            Utils.toast(this, "未检测到登录会话，请确认已在页面内完成登录");
            return;
        }
        Intent data = new Intent();
        data.putExtra(EXTRA_SESSION, session);
        data.putExtra(EXTRA_REFRESH_TOKEN, refreshToken);
        setResult(RESULT_OK, data);
        finish();
    }

    private static String extractCookie(String cookieStr, String name) {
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

    @Override
    protected void onDestroy() {
        if (poller != null) {
            handler.removeCallbacks(poller);
        }
        handler.removeCallbacksAndMessages(null);
        if (webView != null) {
            webView.loadUrl("about:blank");
            webView.destroy();
            webView = null;
        }
        super.onDestroy();
    }
}
