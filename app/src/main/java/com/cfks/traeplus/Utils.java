package com.cfks.traeplus;

import android.content.Context;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class Utils {

    private Utils() {
    }

    public static String readAsset(Context ctx, String name) {
        try (InputStream in = ctx.getAssets().open(name)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        } catch (Exception e) {
            return "";
        }
    }

    /**
     * 从任意粘贴内容中提取 X-Cloudide-Session。
     * 支持纯值、Cookie 串、JSON。
     */
    public static String extractSession(String raw) {
        if (raw == null) {
            return null;
        }
        String s = raw.trim().replaceAll("^[\"']+|[\"']+$", "");
        if (s.isEmpty()) {
            return null;
        }
        Matcher m = Pattern.compile("X-Cloudide-Session\\s*=\\s*([^;\\s\"']+)",
                Pattern.CASE_INSENSITIVE).matcher(s);
        if (m.find()) {
            return m.group(1).trim();
        }
        try {
            JSONObject o = new JSONObject(s);
            String[] keys = {"X-Cloudide-Session", "session", "x-cloudide-session", "cookie"};
            for (String k : keys) {
                String v = o.optString(k, "");
                if (!v.isEmpty()) {
                    String inner = extractSession(v);
                    return inner != null ? inner : v;
                }
            }
        } catch (Exception ignored) {
        }
        String compact = s.replaceAll("\\s+", "");
        if (compact.matches("[A-Za-z0-9._=\\-]{16,}")) {
            return compact;
        }
        return null;
    }

    public static String fmt(double v) {
        if (Math.abs(v - Math.rint(v)) < 0.0001) {
            return String.valueOf((long) Math.rint(v));
        }
        return String.format(Locale.US, "%.1f", v);
    }

    public static void toast(Context ctx, String msg) {
        if (msg == null) {
            msg = "";
        }
        Toast.makeText(ctx.getApplicationContext(), msg, Toast.LENGTH_LONG).show();
    }

    public static String md5(String s) {
        try {
            MessageDigest md = MessageDigest.getInstance("MD5");
            byte[] digest = md.digest(s.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : digest) {
                sb.append(String.format(Locale.US, "%02x", b & 0xff));
            }
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    /** 16 位纯数字设备号（与 Trae 客户端口径一致，避免使用 UUID 触发风控）。 */
    public static String randomDeviceId() {
        StringBuilder sb = new StringBuilder();
        java.util.Random r = new java.util.Random();
        for (int i = 0; i < 16; i++) {
            sb.append(r.nextInt(10));
        }
        if (sb.charAt(0) == '0') {
            sb.setCharAt(0, '1');
        }
        return sb.toString();
    }

    public static String sanitizeFileName(String name) {
        if (name == null || name.trim().isEmpty()) {
            return "download";
        }
        String s = name.replaceAll("[\\\\/:*?\"<>|\\r\\n]", "_").trim();
        if (s.isEmpty()) {
            return "download";
        }
        return s.length() > 120 ? s.substring(0, 120) : s;
    }

    public static String nowIso() {
        SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US);
        return f.format(new Date());
    }

    /** py 中 time.strftime("%Y-%m-%dT%H:%M:%S+08:00") 的等价实现。 */
    public static String isoNowCst() {
        SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'+08:00'", Locale.US);
        f.setTimeZone(TimeZone.getTimeZone("Asia/Shanghai"));
        return f.format(new Date());
    }

    public static String dateToday() {
        SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd", Locale.US);
        f.setTimeZone(TimeZone.getTimeZone("Asia/Shanghai"));
        return f.format(new Date());
    }

    public static String fileStamp() {
        SimpleDateFormat f = new SimpleDateFormat("yyyyMMdd-HHmm", Locale.US);
        return f.format(new Date());
    }
}
