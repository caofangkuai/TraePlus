package com.cfks.traeplus;

import android.annotation.SuppressLint;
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
import android.widget.ProgressBar;
import android.widget.TextView;

import androidx.activity.OnBackPressedCallback;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.webkit.WebViewCompat;
import androidx.webkit.WebViewFeature;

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

    /** SOLO 授权回调：取 code → 换 Cloud-IDE-JWT。 */
    private void captureSoloCallback(String url) {
        if (exchanging) {
            return;
        }
        String code = "";
        try {
            code = Uri.parse(url).getQueryParameter("code");
        } catch (Exception ignored) {
        }
        if (code == null || code.isEmpty()) {
            Matcher m = Pattern.compile("[?&]code=([^&#]+)").matcher(url);
            if (m.find()) {
                try {
                    code = Uri.decode(m.group(1));
                } catch (Exception ignored) {
                }
            }
        }
        if (code == null || code.isEmpty()) {
            statusView.setTextColor(ContextCompat.getColor(this, R.color.danger));
            statusView.setText("授权回调中未找到 code，请返回重试");
            return;
        }
        exchanging = true;
        statusView.setTextColor(ContextCompat.getColor(this, R.color.muted));
        statusView.setText("已收到授权码，正在换取 Token…");

        final String authCode = code;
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
            final String fError = error;
            runOnUiThread(() -> {
                exchanging = false;
                if (fToken != null && !fToken.isEmpty()) {
                    soloToken = fToken;
                    statusView.setTextColor(ContextCompat.getColor(this, R.color.success));
                    statusView.setText("✓ 已获取 SOLO Token，正在读取登录会话…");
                    handler.postDelayed(this::finishWithResult, 600);
                } else {
                    statusView.setTextColor(ContextCompat.getColor(this, R.color.danger));
                    statusView.setText("换取 Token 失败：" + fError);
                }
            });
        }, "solo-exchange").start();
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
