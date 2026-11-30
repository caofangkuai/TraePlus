package com.cfks.traeplus;

import android.content.Context;
import android.net.Uri;
import android.util.Log;
import android.webkit.CookieManager;
import android.webkit.WebSettings;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;
import java.util.zip.InflaterInputStream;

/**
 * 页面兼容预处理：
 * - 拉取 agent 页 HTML，提取 <script src>；
 * - 只对体积较大的脚本检查 class static block；
 * - 命中后用内置 Babel 转译并落盘缓存；
 * - WebViewClient 拦截到该 URL 时直接返回缓存好的转译结果。
 *
 * 这样不会在 WebView 资源线程里做 4.5MB 的 Babel 转译，避免 defer 脚本
 * 串行阻塞导致长时间白屏。
 */
final class PageCompat {

    private static final String TAG = "TraeToolsCompat";
    static final String PREFS = "web_prefs";
    static final String KEY_CACHE_TTL_HOURS = "babel_cache_hours";
    static final int DEFAULT_TTL_HOURS = 48;
    private static final long SMALL_SCRIPT = 128L * 1024;
    private static final Pattern SCRIPT_SRC = Pattern.compile(
            "<script[^>]+src\\s*=\\s*[\"']([^\"']+)[\"']", Pattern.CASE_INSENSITIVE);
    private static final Pattern LINK_JS = Pattern.compile(
            "<link[^>]+href\\s*=\\s*[\"']([^\"']+\\.js[^\"']*)[\"']", Pattern.CASE_INSENSITIVE);

    enum Status { UNKNOWN, CLEAN, READY }

    interface Progress {
        void onProgress(String text);
    }

    private static final Set<String> INFLIGHT = ConcurrentHashMap.newKeySet();
    private static final ExecutorService POOL = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "compat-prepare");
        t.setDaemon(true);
        return t;
    });
    private static volatile String sUa;
    private static volatile long sLastPrune;

    private PageCompat() {
    }

    static boolean isJsUrl(String url) {
        if (url == null) {
            return false;
        }
        Uri u = Uri.parse(url);
        String path = u.getPath();
        if (path == null) {
            return false;
        }
        if (!path.endsWith(".js") && !path.endsWith(".mjs")) {
            return false;
        }
        String host = u.getHost();
        return host != null && (host.endsWith("trae.cn") || host.endsWith("marscode.cn"));
    }

    /** WebView 拦截时调用：返回已缓存的转译结果，未命中返回 null（走正常网络）。 */
    static byte[] cached(Context c, String url) {
        if (status(c, url) != Status.READY) {
            return null;
        }
        try {
            File f = dataFile(c, url);
            if (!f.exists()) {
                return null;
            }
            byte[] b = new byte[(int) f.length()];
            FileInputStream in = new FileInputStream(f);
            try {
                int off = 0;
                while (off < b.length) {
                    int n = in.read(b, off, b.length - off);
                    if (n < 0) {
                        break;
                    }
                    off += n;
                }
            } finally {
                in.close();
            }
            Log.i(TAG, "serve cached " + shortName(url) + " (" + b.length + "B)");
            return b;
        } catch (Throwable t) {
            Log.w(TAG, "read cache: " + t.getMessage());
            return null;
        }
    }

    static Status status(Context c, String url) {
        try {
            File time = timeFile(c, url);
            if (!time.exists() || System.currentTimeMillis() - time.lastModified() > cacheTtlMs(c)) {
                return Status.UNKNOWN;
            }
            if (dataFile(c, url).exists()) {
                return Status.READY;
            }
            if (okFile(c, url).exists()) {
                return Status.CLEAN;
            }
        } catch (Throwable ignored) {
        }
        return Status.UNKNOWN;
    }

    static void prepare(Context c, String pageUrl, Progress p) {
        prune(c);
        p.onProgress("检查页面兼容性…");
        byte[] html = httpGet(c, pageUrl);
        if (html == null) {
            Log.w(TAG, "fetch page failed");
            return;
        }
        List<String> urls = extractScripts(new String(html, StandardCharsets.UTF_8), pageUrl);
        int total = urls.size();
        Log.i(TAG, "scripts=" + total);
        for (int i = 0; i < total; i++) {
            String u = urls.get(i);
            if (status(c, u) != Status.UNKNOWN) {
                continue;
            }
            p.onProgress("兼容检查 " + (i + 1) + "/" + total + "…");
            prepareOne(c, u, p, true);
        }
    }

    static void prepareOneAsync(Context c, String url) {
        if (!isJsUrl(url) || !INFLIGHT.add(url)) {
            return;
        }
        POOL.execute(() -> {
            try {
                if (status(c, url) == Status.UNKNOWN) {
                    prepareOne(c, url, text -> { }, false);
                }
            } finally {
                INFLIGHT.remove(url);
            }
        });
    }

    private static void prepareOne(Context c, String url, Progress p, boolean verbose) {
        try {
            long len = headLength(c, url);
            if (len >= 0 && len < SMALL_SCRIPT) {
                markClean(c, url);
                return;
            }
            if (verbose) {
                p.onProgress("下载 " + shortName(url) + "…");
            }
            byte[] js = httpGet(c, url);
            if (js == null) {
                return;
            }
            if (!hasStaticBlock(js)) {
                markClean(c, url);
                return;
            }
            if (verbose) {
                p.onProgress("首次转译 " + shortName(url) + "（约 1-3 分钟）…");
            }
            byte[] out = BabelEngine.get(c).transform(js, 300000);
            if (out != null) {
                put(c, url, out);
            } else if (verbose) {
                p.onProgress("转译失败，先按原脚本加载…");
            }
        } catch (Throwable t) {
            Log.w(TAG, "prepareOne " + shortName(url) + ": " + t.getMessage());
        }
    }

    private static List<String> extractScripts(String html, String pageUrl) {
        LinkedHashSet<String> set = new LinkedHashSet<>();
        Matcher m = SCRIPT_SRC.matcher(html);
        while (m.find()) {
            addUrl(set, pageUrl, m.group(1));
        }
        Matcher l = LINK_JS.matcher(html);
        while (l.find()) {
            addUrl(set, pageUrl, l.group(1));
        }
        return new ArrayList<>(set);
    }

    private static void addUrl(Set<String> out, String pageUrl, String ref) {
        try {
            if (ref.startsWith("data:") || ref.startsWith("blob:")) {
                return;
            }
            String abs;
            if (ref.startsWith("//")) {
                abs = "https:" + ref;
            } else if (ref.startsWith("http")) {
                abs = ref;
            } else {
                abs = new URL(new URL(pageUrl), ref).toString();
            }
            if (isJsUrl(abs)) {
                out.add(abs);
            }
        } catch (Throwable ignored) {
        }
    }

    private static boolean hasStaticBlock(byte[] data) {
        String s = new String(data, StandardCharsets.UTF_8);
        return s.contains("static{") || s.contains("static {")
                || s.contains("static\n{") || s.contains("static\r\n{")
                || s.contains("static\t{");
    }

    /* ------------------------------------------------------- HTTP */

    /** 用指定 UA 抓取 agent 首页，返回长度/脚本数/是否服务端直接渲染错误页。 */
    public static String probeHome(Context c, String ua) {
        String url = "https://www.trae.cn/agent/";
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(30000);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("User-Agent", ua == null || ua.isEmpty() ? ua(c) : ua);
            conn.setRequestProperty("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8");
            conn.setRequestProperty("Accept-Encoding", "identity");
            conn.setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9");
            String ck = CookieManager.getInstance().getCookie("https://www.trae.cn/");
            if (ck != null && !ck.isEmpty()) {
                conn.setRequestProperty("Cookie", ck);
            }
            int code = conn.getResponseCode();
            InputStream in = conn.getInputStream();
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int n;
            long total = 0;
            while ((n = in.read(buf)) > 0) {
                total += n;
                if (total > 5L * 1024 * 1024) {
                    break;
                }
                bos.write(buf, 0, n);
            }
            in.close();
            String html = new String(bos.toByteArray(), StandardCharsets.UTF_8);
            int scripts = extractScripts(html, url).size();
            boolean ssrError = html.contains("暂时无法访问此页面")
                    || html.contains("可能由于网络异常");
            boolean login = html.contains("passport") || html.contains("login");
            return "code=" + code + " len=" + html.length() + " scripts=" + scripts
                    + " ssrError=" + ssrError + " login=" + login;
        } catch (Throwable t) {
            return "probe fail: " + t.getMessage();
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    private static byte[] httpGet(Context c, String url) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setConnectTimeout(20000);
            conn.setReadTimeout(90000);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("User-Agent", ua(c));
            conn.setRequestProperty("Accept", "*/*");
            conn.setRequestProperty("Accept-Encoding", "identity");
            conn.setRequestProperty("Referer", "https://www.trae.cn/");
            String ck = CookieManager.getInstance().getCookie(url);
            if (ck != null && !ck.isEmpty()) {
                conn.setRequestProperty("Cookie", ck);
            }
            int code = conn.getResponseCode();
            if (code >= 400) {
                Log.w(TAG, "GET " + code + " " + shortName(url));
                return null;
            }
            InputStream in = conn.getInputStream();
            String enc = conn.getContentEncoding();
            if (enc != null) {
                if (enc.toLowerCase().contains("gzip")) {
                    in = new GZIPInputStream(in);
                } else if (enc.toLowerCase().contains("deflate")) {
                    in = new InflaterInputStream(in);
                }
            }
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int n;
            long total = 0;
            while ((n = in.read(buf)) > 0) {
                total += n;
                if (total > 30L * 1024 * 1024) {
                    break;
                }
                bos.write(buf, 0, n);
            }
            in.close();
            return bos.toByteArray();
        } catch (Throwable t) {
            Log.w(TAG, "GET " + shortName(url) + ": " + t.getMessage());
            return null;
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    private static long headLength(Context c, String url) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setRequestMethod("HEAD");
            conn.setConnectTimeout(12000);
            conn.setReadTimeout(12000);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("User-Agent", ua(c));
            String ck = CookieManager.getInstance().getCookie(url);
            if (ck != null && !ck.isEmpty()) {
                conn.setRequestProperty("Cookie", ck);
            }
            int code = conn.getResponseCode();
            if (code >= 400) {
                return -1;
            }
            return conn.getContentLengthLong();
        } catch (Throwable t) {
            return -1;
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    /** 供 WebActivity 拦截主文档时复用：带 Cookie/UA 抓取原始 HTML。 */
    public static byte[] fetchRaw(Context c, String url) {
        return httpGet(c, url);
    }

    /** 让预处理/抓取与 WebView 实际发送的 UA 保持一致。 */
    public static void setUaOverride(String ua) {
        if (ua != null && !ua.isEmpty()) {
            sUa = ua;
        }
    }

    private static String ua(Context c) {
        String ua = sUa;
        if (ua == null) {
            try {
                ua = WebSettings.getDefaultUserAgent(c);
            } catch (Throwable t) {
                ua = "";
            }
            sUa = ua;
        }
        return ua;
    }

    /* ------------------------------------------------------- cache */

    /** Babel 缓存有效期（小时），设置里可调，默认 48 小时。 */
    static int cacheTtlHours(Context c) {
        int hours = DEFAULT_TTL_HOURS;
        try {
            hours = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .getInt(KEY_CACHE_TTL_HOURS, DEFAULT_TTL_HOURS);
        } catch (Throwable ignored) {
        }
        if (hours <= 0) {
            hours = DEFAULT_TTL_HOURS;
        }
        return hours;
    }

    static long cacheTtlMs(Context c) {
        return cacheTtlHours(c) * 3600_000L;
    }

    /** 展示用：24 小时以上按天显示。 */
    static String formatTtl(int hours) {
        if (hours >= 24 && hours % 24 == 0) {
            return (hours / 24) + " 天";
        }
        return hours + " 小时";
    }

    private static File dir(Context c) {
        File d = new File(c.getCacheDir(), "compat");
        if (!d.exists()) {
            //noinspection ResultOfMethodCallIgnored
            d.mkdirs();
        }
        return d;
    }

    private static String key(String url) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-1");
            byte[] h = md.digest(url.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : h) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (Throwable t) {
            return Integer.toHexString(url.hashCode());
        }
    }

    private static File dataFile(Context c, String url) {
        return new File(dir(c), key(url) + ".js");
    }

    private static File okFile(Context c, String url) {
        return new File(dir(c), key(url) + ".ok");
    }

    private static File timeFile(Context c, String url) {
        return new File(dir(c), key(url) + ".time");
    }

    private static void put(Context c, String url, byte[] data) {
        try {
            File tmp = new File(dir(c), key(url) + ".tmp");
            FileOutputStream out = new FileOutputStream(tmp);
            try {
                out.write(data);
            } finally {
                out.close();
            }
            File dst = dataFile(c, url);
            if (dst.exists() && !dst.delete()) {
                Log.w(TAG, "old cache delete failed");
            }
            if (!tmp.renameTo(dst)) {
                Log.w(TAG, "cache rename failed");
            }
            File ok = okFile(c, url);
            if (ok.exists()) {
                //noinspection ResultOfMethodCallIgnored
                ok.delete();
            }
            touch(timeFile(c, url));
            Log.i(TAG, "cached transformed " + shortName(url) + " " + data.length + "B");
        } catch (Throwable t) {
            Log.w(TAG, "cache write: " + t.getMessage());
        }
    }

    private static void markClean(Context c, String url) {
        try {
            File ok = okFile(c, url);
            if (!ok.exists()) {
                //noinspection ResultOfMethodCallIgnored
                ok.createNewFile();
            }
            File data = dataFile(c, url);
            if (data.exists()) {
                //noinspection ResultOfMethodCallIgnored
                data.delete();
            }
            touch(timeFile(c, url));
        } catch (Throwable ignored) {
        }
    }

    private static void touch(File f) {
        try {
            if (!f.exists()) {
                //noinspection ResultOfMethodCallIgnored
                f.createNewFile();
            }
            //noinspection ResultOfMethodCallIgnored
            f.setLastModified(System.currentTimeMillis());
        } catch (Throwable ignored) {
        }
    }

    private static void prune(Context c) {
        long now = System.currentTimeMillis();
        if (now - sLastPrune < 3600_000) {
            return;
        }
        sLastPrune = now;
        try {
            File[] files = dir(c).listFiles();
            if (files == null) {
                return;
            }
            // 过期后多留 6 小时缓冲，再统一清理
            long expire = cacheTtlMs(c) + 6L * 3600 * 1000;
            for (File f : files) {
                if (now - f.lastModified() > expire) {
                    //noinspection ResultOfMethodCallIgnored
                    f.delete();
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static String shortName(String url) {
        try {
            String p = Uri.parse(url).getLastPathSegment();
            return p == null ? url : p;
        } catch (Throwable t) {
            return url;
        }
    }
}
