package com.cfks.traeplus;

import android.os.Build;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.spec.ECGenParameterSpec;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Trae 网页端接口（与 TraeWeb-Android / traework.py 口径一致）。
 *
 * X-Cloudide-Session ──GetUserToken──> Cloud-IDE-JWT ──> 业务接口
 */
public final class ApiClient {

    private static final String TAG = "TraePlusApi";

    public static final String API_BASE = "https://api.trae.cn";
    public static final String WEB_BASE = "https://www.trae.cn";
    public static final String HUB_BASE = "https://trae-api-cn.mchost.guru";
    public static final String CALLBACK_URL = "http://127.0.0.1:18081/authorize";

    private static final String UA = "TraeTools/1.0";
    private static final String APP_ID = "6eefa01c-1036-4c7e-9ca5-d891f63bfcd8";
    private static final String APP_VERSION_CODE = "20260310";

    private static final int DESKTOP_APP_ID = 787976;
    private static final int DESKTOP_PRODUCT_ID = 420;
    private static final String DESKTOP_RUNTIME = "Trae";
    private static final String DESKTOP_VERSION_CODE = "2.3.106768";
    private static final long DESKTOP_VERSION_NUM = 23106768L;
    private static final String FRONTIER_APP_KEY = "2eb730eefff567bc66454d914f83b9dc";
    private static final String FRONTIER_SALT = "f8a69f1719916z";

    private ApiClient() {
    }

    public static class ApiException extends Exception {
        public final int status;

        public ApiException(int status, String message) {
            super(message);
            this.status = status;
        }
    }

    public static class HttpResp {
        public int code;
        public String body = "";
    }

    public static class Credits {
        public double limit;
        public double used;
        public double remaining = -1;
        public int packs;
        public boolean unlimited;
    }

    /** SOLO 登录赠送权益（桌面端 activity 101，登录后自动发放）。 */
    public static class WorkBenefit {
        public boolean grantable;
        public boolean granted;
        public boolean eligible;
        public boolean justGranted;
        public double credits;
        public String prizeText = "";
        public String error = "";
        /** 实际发放成功的链路，便于诊断。 */
        public String source = "";
    }

    public static class CheckinResult {
        public boolean ok;
        public double credits;
        public double extra;
        public int code;
        public int http;
        public String message = "";
        public String deviceId;
    }

    public static class HubCli {
        public JSONObject raw;
        public String id;
        public String name;
        public String status;
        public String type = "local";
    }

    public static class HubRegisterResult {
        public HubCli cli;
        public String deviceId;
        public String name;
        public long frontierId;
    }

    public static class Writeback {
        public String cliConversationId;
        public String taskId;
        public String serverConversationId;
        public String title;
        public JSONObject conversation;
        public int messages;
    }

    /* ------------------------------------------------------------ HTTP */

    private static HttpResp request(String method, String urlStr, Map<String, String> headers,
                                    String body, int timeoutMs) throws ApiException {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setRequestMethod(method);
            conn.setConnectTimeout(timeoutMs);
            conn.setReadTimeout(timeoutMs);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("User-Agent", UA);
            conn.setRequestProperty("Accept", "application/json, text/plain, */*");
            if (headers != null) {
                for (Map.Entry<String, String> e : headers.entrySet()) {
                    conn.setRequestProperty(e.getKey(), e.getValue());
                }
            }
            if (body != null && !body.isEmpty()) {
                conn.setDoOutput(true);
                if (conn.getRequestProperty("Content-Type") == null) {
                    conn.setRequestProperty("Content-Type", "application/json");
                }
                byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                conn.setFixedLengthStreamingMode(bytes.length);
                try (OutputStream os = conn.getOutputStream()) {
                    os.write(bytes);
                    os.flush();
                }
            }
            int code = conn.getResponseCode();
            InputStream is = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
            HttpResp resp = new HttpResp();
            resp.code = code;
            resp.body = readAll(is);
            return resp;
        } catch (Exception e) {
            throw new ApiException(0, "网络错误：" + e.getMessage());
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    private static String readAll(InputStream is) {
        if (is == null) {
            return "";
        }
        try (InputStream in = is) {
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

    private static JSONObject json(HttpResp r, String what) throws ApiException {
        try {
            return new JSONObject(r.body);
        } catch (Exception e) {
            throw new ApiException(r.code, what + " 返回非 JSON：HTTP " + r.code + " " + snippet(r.body));
        }
    }

    private static String snippet(String s) {
        return snippet(s, 200);
    }

    private static String snippet(String s, int max) {
        if (s == null) {
            return "";
        }
        String t = s.replace('\n', ' ').trim();
        return t.length() > max ? t.substring(0, max) : t;
    }

    /** 日志里只保留 token 尾段，避免泄露完整凭证。 */
    private static String mask(String token) {
        if (token == null || token.isEmpty()) {
            return "(空)";
        }
        String t = token.length() <= 8 ? token : token.substring(token.length() - 8);
        return "…" + t;
    }

    /** 描述 token 的关键字段，便于判断账号范围（marscode / ide）。 */
    private static String describeToken(String token) {
        JSONObject p = jwtPayload(token);
        if (p == null) {
            return "无法解析";
        }
        StringBuilder sb = new StringBuilder();
        Object sub = p.opt("sub");
        if (sub != null) {
            sb.append("sub=").append(sub).append(' ');
        }
        JSONObject data = p.optJSONObject("data");
        if (data != null) {
            Object id = data.opt("id");
            if (id != null) {
                sb.append("id=").append(id).append(' ');
            }
            Object scope = data.opt("scope");
            if (scope != null) {
                sb.append("scope=").append(scope).append(' ');
            }
            Object type = data.opt("account_type");
            if (type != null) {
                sb.append("account_type=").append(type).append(' ');
            }
            Object ua = data.opt("user_agent");
            if (ua != null) {
                sb.append("ua=").append(snippet(String.valueOf(ua), 60)).append(' ');
            }
        }
        return sb.length() == 0 ? "字段为空" : sb.toString().trim();
    }

    /* ------------------------------------------------------- 凭证 / JWT */

    public static String getToken(String session) throws ApiException {
        Map<String, String> h = new LinkedHashMap<>();
        h.put("Cookie", "X-Cloudide-Session=" + session);
        h.put("Referer", WEB_BASE + "/");
        h.put("Origin", WEB_BASE);
        h.put("Content-Type", "application/json");
        h.put("X-App-Id", APP_ID);
        h.put("X-App-Version-Code", APP_VERSION_CODE);
        h.put("X-User-Region", "cn");
        HttpResp r = request("POST", API_BASE + "/cloudide/api/v3/common/GetUserToken", h, "{}", 30000);
        JSONObject o;
        try {
            o = new JSONObject(r.body);
        } catch (Exception e) {
            throw new ApiException(r.code, "GetUserToken 非 JSON：HTTP " + r.code + " " + snippet(r.body));
        }
        JSONObject result = o.optJSONObject("Result");
        String token = result == null ? "" : result.optString("Token", "");
        if (r.code == 401 || token.isEmpty()) {
            String msg = "";
            JSONObject meta = o.optJSONObject("ResponseMetadata");
            if (meta != null) {
                JSONObject err = meta.optJSONObject("Error");
                if (err != null) {
                    msg = err.optString("Message", "");
                }
            }
            if (r.code == 401) {
                throw new ApiException(401, "会话已失效（HTTP 401），请重新登录获取新的 X-Cloudide-Session");
            }
            throw new ApiException(r.code, "获取 Token 失败：" + (msg.isEmpty() ? snippet(r.body) : msg));
        }
        return token;
    }

    public static JSONObject jwtPayload(String jwt) {
        try {
            String[] parts = jwt.split("\\.");
            if (parts.length < 2) {
                return null;
            }
            String p = parts[1];
            int pad = (4 - p.length() % 4) % 4;
            StringBuilder sb = new StringBuilder(p);
            for (int i = 0; i < pad; i++) {
                sb.append('=');
            }
            byte[] raw = Base64.decode(sb.toString(), Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING);
            return new JSONObject(new String(raw, StandardCharsets.UTF_8));
        } catch (Exception e) {
            return null;
        }
    }

    public static long uidOf(String jwt) {
        JSONObject p = jwtPayload(jwt);
        if (p == null) {
            return 0;
        }
        JSONObject data = p.optJSONObject("data");
        if (data == null) {
            return 0;
        }
        Object id = data.opt("id");
        if (id instanceof Number) {
            return ((Number) id).longValue();
        }
        if (id instanceof String) {
            try {
                return Long.parseLong((String) id);
            } catch (Exception ignored) {
            }
        }
        return 0;
    }

    /* --------------------------------------------------------- 账号资料 */

    private static Map<String, String> webHeaders(String token, String session) {
        Map<String, String> h = new LinkedHashMap<>();
        h.put("Referer", WEB_BASE + "/");
        h.put("Origin", WEB_BASE);
        h.put("Content-Type", "application/json");
        h.put("User-Agent", UA);
        if (token != null && !token.isEmpty()) {
            h.put("Authorization", "Cloud-IDE-JWT " + token);
        }
        if (session != null && !session.isEmpty()) {
            h.put("Cookie", "X-Cloudide-Session=" + session);
        }
        return h;
    }

    private static Map<String, String> bizHeaders(String token, String deviceId) {
        Map<String, String> h = new LinkedHashMap<>();
        h.put("Authorization", "Cloud-IDE-JWT " + token);
        h.put("X-User-Region", "cn");
        h.put("x-device-id", deviceId);
        h.put("Content-Type", "application/json");
        h.put("User-Agent", UA);
        return h;
    }

    /** 返回 Result 对象（UserID / ScreenName / NonPlainTextMobile / AvatarUrl）。 */
    public static JSONObject getUserProfile(String token, String session) throws ApiException {
        HttpResp r = request("POST", API_BASE + "/cloudide/api/v3/trae/GetUserInfo",
                webHeaders(token, session), "{}", 30000);
        if (r.code == 401) {
            throw new ApiException(401, "会话已失效");
        }
        JSONObject o = json(r, "获取用户资料");
        JSONObject result = o.optJSONObject("Result");
        if (result == null) {
            throw new ApiException(r.code, "获取用户资料失败：HTTP " + r.code);
        }
        return result;
    }

    public static Credits getCredits(String token, String deviceId) throws ApiException {
        // 桌面端 SOLO 用 /trae/api/v2/pay/ide_user_ent_usage（含 total_balance），失败再回落旧接口。
        try {
            HttpResp r = request("POST", API_BASE + "/trae/api/v2/pay/ide_user_ent_usage",
                    liteHeaders(token, deviceId),
                    "{\"require_usage\":true,\"req_source\":" + SOLO_REQ_SOURCE + "}", 30000);
            if (r.code < 400) {
                JSONObject o = json(r, "获取积分");
                Diag.log(TAG, "[额度] ide_user_ent_usage HTTP " + r.code + " " + snippet(r.body, 1200));
                JSONObject data = o.optJSONObject("Result");
                if (data == null) {
                    data = o;
                }
                Credits c = parseCredits(data);
                if (c != null && (c.packs > 0 || c.remaining >= 0)) {
                    return c;
                }
            } else {
                Diag.log(TAG, "[额度] ide_user_ent_usage HTTP " + r.code + " " + snippet(r.body, 600));
            }
        } catch (Exception ignored) {
        }
        HttpResp r = request("POST", API_BASE + "/trae/api/v2/pay/user_current_entitlement_list",
                liteHeaders(token, deviceId), "{}", 30000);
        if (r.code >= 400) {
            throw new ApiException(r.code, "获取积分失败：HTTP " + r.code + " " + snippet(r.body));
        }
        JSONObject o = json(r, "获取积分");
        JSONObject data = o.optJSONObject("Result");
        if (data == null) {
            data = o;
        }
        Credits c = parseCredits(data);
        if (c == null || c.packs == 0) {
            throw new ApiException(r.code, "积分响应缺少 user_entitlement_pack_list");
        }
        return c;
    }

    /** 解析额度包列表（兼容 user_entitlement_pack_list 与 entitlement_pack_list）。 */
    private static Credits parseCredits(JSONObject data) {
        if (data == null) {
            return null;
        }
        JSONArray packs = data.optJSONArray("user_entitlement_pack_list");
        if (packs == null) {
            packs = data.optJSONArray("entitlement_pack_list");
        }
        Credits c = new Credits();
        if (packs == null) {
            double total = data.optDouble("total_balance", -1);
            c.remaining = total;
            return c;
        }
        c.packs = packs.length();
        for (int i = 0; i < packs.length(); i++) {
            JSONObject p = packs.optJSONObject(i);
            if (p == null) {
                continue;
            }
            JSONObject base = p.optJSONObject("entitlement_base_info");
            JSONObject quota = base == null ? null : base.optJSONObject("quota");
            JSONObject usage = p.optJSONObject("usage");
            double limit = toDouble(quota, "credits_limit");
            if (limit == -1) {
                c.unlimited = true;
            }
            c.limit += limit;
            c.used += toDouble(usage, "credits_amount");
        }
        double total = data.optDouble("total_balance", -1);
        if (total >= 0) {
            c.remaining = total;
        } else if (c.packs == 0) {
            c.remaining = -1;
        } else {
            c.remaining = Math.max(0, c.limit - c.used);
        }
        return c;
    }

    public static CheckinResult checkin(String token, String deviceId) throws ApiException {
        String dev = deviceId;
        for (int attempt = 1; attempt <= 5; attempt++) {
            HttpResp r = request("POST", API_BASE + "/trae/api/v2/ug/checkin_credits/claim",
                    liteHeaders(token, dev),
                    "{\"req_source\":" + SOLO_REQ_SOURCE + "}", 30000);
            JSONObject o;
            try {
                o = new JSONObject(r.body);
            } catch (Exception e) {
                throw new ApiException(r.code, "签到返回非 JSON：HTTP " + r.code + " " + snippet(r.body));
            }
            int code = o.has("code") ? o.optInt("code", -1) : -1;
            boolean checked = o.optBoolean("checked_in", false);
            if (code == 9074 && attempt < 5) {
                dev = Utils.randomDeviceId();
                try {
                    Thread.sleep(700 + (long) (Math.random() * 700));
                } catch (InterruptedException ignored) {
                }
                continue;
            }
            CheckinResult cr = new CheckinResult();
            cr.http = r.code;
            cr.code = code;
            cr.ok = r.code == 200 && (code == 0 || checked);
            cr.credits = toDouble(o, "credits");
            cr.extra = toDouble(o, "extra_credits");
            cr.message = o.optString("message", "");
            if (!cr.ok && cr.message.isEmpty()) {
                cr.message = "HTTP " + r.code;
            }
            cr.deviceId = dev;
            return cr;
        }
        throw new ApiException(0, "签到失败：命中风控且重试次数已用尽");
    }

    /* --------------------------------------- SOLO 赠送权益（登录自动发放） */

    /** 对齐桌面端 _buildRequestConfig + _applyUgDeviceHeaders（SOLO/Lite）。 */
    private static Map<String, String> liteHeaders(String token, String deviceId) {
        Map<String, String> h = bizHeaders(token, deviceId);
        h.put("x-device-type", "Windows");
        h.put("x-os-version", "10.0.22631");
        h.put("x-app-version", SOLO_IDE_VERSION);
        return h;
    }

    /**
     * 桌面端 pay_status 只带 Content-Type + Authorization（_buildRawHeaders + mixAuthorization），
     * 不带 x-device-* 头，与业务请求区分开。
     */
    private static Map<String, String> desktopPayHeaders(String token) {
        Map<String, String> h = new LinkedHashMap<>();
        h.put("Content-Type", "application/json");
        if (token != null && !token.isEmpty()) {
            h.put("Authorization", "Cloud-IDE-JWT " + token);
        }
        return h;
    }

    /** POST /trae/api/v2/pay/ide_user_pay_status：桌面端据此判断赠送活动是否可领。 */
    private static JSONObject payStatus(String token, String deviceId) throws Exception {
        JSONObject body = new JSONObject();
        body.put("trae_client", SOLO_TRAE_CLIENT);
        body.put("device_id", deviceId == null ? "" : deviceId);
        // 桌面端 pay_status 只带 Content-Type + Authorization，不带 x-device-* 头。
        HttpResp r = request("POST", API_BASE + "/trae/api/v2/pay/ide_user_pay_status",
                desktopPayHeaders(token), body.toString(), 30000);
        Diag.log(TAG, "[赠送] pay_status 请求 " + body + " → HTTP " + r.code);
        Diag.log(TAG, "[赠送] pay_status 响应 " + snippet(r.body, 2000));
        JSONObject o = json(r, "查询赠送权益状态");
        if (r.code >= 400) {
            throw new ApiException(r.code, "查询赠送权益状态失败：" + snippet(r.body));
        }
        int code = o.optInt("code", -1);
        if (code != -1 && code != 0) {
            Diag.log(TAG, "[赠送] pay_status 业务失败 code=" + code + " " + o.optString("message", ""));
        }
        // 桌面端直接读顶层 commercial_activities（transformRawResponseData），优先用顶层，
        // 只有顶层没有时才下钻 Result。
        if (o.has("commercial_activities")) {
            return o;
        }
        JSONObject result = o.optJSONObject("Result");
        if (result != null && result.has("commercial_activities")) {
            return result;
        }
        return o;
    }

    /** POST /trae/api/v2/pay/grant_work_benefit：领取 SOLO 登录赠送额度（桌面端自动调用）。 */
    private static JSONObject grantWorkBenefit(String token, String deviceId) throws Exception {
        JSONObject body = new JSONObject();
        body.put("trae_client", SOLO_TRAE_CLIENT);
        body.put("device_id", deviceId == null ? "" : deviceId);
        HttpResp r = request("POST", API_BASE + "/trae/api/v2/pay/grant_work_benefit",
                liteHeaders(token, deviceId), body.toString(), 30000);
        Diag.log(TAG, "[赠送] grant_work_benefit 请求 " + body + " → HTTP " + r.code);
        Diag.log(TAG, "[赠送] grant_work_benefit 响应 " + snippet(r.body, 2000));
        JSONObject o = json(r, "领取赠送权益");
        if (r.code >= 400) {
            throw new ApiException(r.code, "领取赠送权益失败：" + snippet(r.body));
        }
        // 桌面端判定的是顶层 code === 0
        if (o.has("code")) {
            return o;
        }
        JSONObject result = o.optJSONObject("Result");
        return result != null ? result : o;
    }

    /**
     * POST /trae/api/v2/ug/activity/info：桌面端 _requestCommercialActivity("activity_info")，
     * 返回服务端当前下发的商业活动清单（含 work_extra.grantable/granted）。
     */
    private static JSONArray activityInfo(String token, String deviceId) throws Exception {
        JSONObject body = new JSONObject();
        body.put("version_code", SOLO_IDE_VERSION);
        body.put("req_source", SOLO_REQ_SOURCE);
        HttpResp r = request("POST", API_BASE + "/trae/api/v2/ug/activity/info",
                liteHeaders(token, deviceId), body.toString(), 30000);
        Diag.log(TAG, "[赠送] activity/info 请求 " + body + " → HTTP " + r.code);
        Diag.log(TAG, "[赠送] activity/info 响应 " + snippet(r.body, 2000));
        JSONObject o = json(r, "查询商业活动");
        if (r.code >= 400) {
            throw new ApiException(r.code, "查询商业活动失败：" + snippet(r.body));
        }
        JSONObject data = o.optJSONObject("data");
        if (data != null && data.has("commercial_activities")) {
            return data.optJSONArray("commercial_activities");
        }
        if (data != null && data.has("activities")) {
            return data.optJSONArray("activities");
        }
        JSONArray arr = o.optJSONArray("commercial_activities");
        if (arr != null) {
            return arr;
        }
        arr = o.optJSONArray("activities");
        if (arr != null) {
            return arr;
        }
        Object d = o.opt("data");
        if (d instanceof JSONArray) {
            return (JSONArray) d;
        }
        return null;
    }

    /**
     * POST /trae/api/v2/ug/activity/action：桌面端 handleCommercialActivity → _requestCommercialActivity
     * ("activity_handle")，SOLO 走 req_source=2。用于领取服务端标记 grantable 的活动。
     */
    private static JSONObject activityAction(String token, String deviceId, String activityId)
            throws Exception {
        JSONObject body = new JSONObject();
        body.put("activity_id", activityId);
        body.put("req_source", SOLO_REQ_SOURCE);
        HttpResp r = request("POST", API_BASE + "/trae/api/v2/ug/activity/action",
                liteHeaders(token, deviceId), body.toString(), 30000);
        Diag.log(TAG, "[赠送] activity/action 请求 " + body + " → HTTP " + r.code);
        Diag.log(TAG, "[赠送] activity/action 响应 " + snippet(r.body, 2000));
        JSONObject o = json(r, "领取活动奖励");
        if (r.code >= 400) {
            throw new ApiException(r.code, "领取活动奖励失败：" + snippet(r.body));
        }
        return o;
    }

    /** POST /trae/api/v2/ug/work_fission/grant：桌面端 _tryGrantWorkFissionCredits（103 号活动）。 */
    private static JSONObject workFissionGrant(String token, String deviceId, String activityId)
            throws Exception {
        JSONObject body = new JSONObject();
        body.put("activity_id", activityId);
        HttpResp r = request("POST", API_BASE + "/trae/api/v2/ug/work_fission/grant",
                liteHeaders(token, deviceId), body.toString(), 30000);
        Diag.log(TAG, "[赠送] work_fission/grant 请求 " + body + " → HTTP " + r.code);
        Diag.log(TAG, "[赠送] work_fission/grant 响应 " + snippet(r.body, 2000));
        JSONObject o = json(r, "领取裂变奖励");
        if (r.code >= 400) {
            throw new ApiException(r.code, "领取裂变奖励失败：" + snippet(r.body));
        }
        return o;
    }

    /** 业务接口成功判定：桌面端口径为顶层 code === 0。 */
    private static boolean isSuccess(JSONObject res) {
        if (res == null) {
            return false;
        }
        if (res.has("code")) {
            return res.optInt("code", -1) == 0;
        }
        return res.optBoolean("success", false);
    }

    /**
     * 活动是否在有效期内（桌面端 _transformCommercialActivityInfo 口径）：
     * 读 start_time_ms / end_time_ms 与 Enabled，缺失时间视为有效。
     * now 取服务端时间（server_time_ms），避免本机时钟偏差。
     */
    private static boolean isActivityActive(JSONObject a, long now) {
        if (a == null) {
            return false;
        }
        if (!a.optBoolean("Enabled", a.optBoolean("enabled", true))) {
            return false;
        }
        long start = a.optLong("start_time_ms", 0);
        long end = a.optLong("end_time_ms", 0);
        if (start > 0 && now < start) {
            return false;
        }
        if (end > 0 && now > end) {
            return false;
        }
        return true;
    }

    /**
     * POST /trae/api/v2/pay/switch_cn_billing_version：桌面端在 is_credits_billing !== true
     * （旧计费版本）时调用，body {trae_client, device_id, req_source, client_version}。
     */
    private static void switchCnBillingVersion(String token, String deviceId) throws Exception {
        JSONObject body = new JSONObject();
        body.put("trae_client", SOLO_TRAE_CLIENT);
        body.put("device_id", deviceId == null ? "" : deviceId);
        body.put("req_source", SOLO_REQ_SOURCE);
        body.put("client_version", SOLO_IDE_VERSION);
        HttpResp r = request("POST", API_BASE + "/trae/api/v2/pay/switch_cn_billing_version",
                liteHeaders(token, deviceId), body.toString(), 30000);
        Diag.log(TAG, "[赠送] switch_cn_billing_version 请求 " + body + " → HTTP " + r.code);
        Diag.log(TAG, "[赠送] switch_cn_billing_version 响应 " + snippet(r.body, 800));
    }

    /**
     * 与桌面端 SOLO 领取链路对齐：
     * 1) pay_status → 101 号活动 grant_work_benefit（_tryGrantWorkBenefit）；
     * 2) activity/info → 服务端标记 grantable 且未 granted 的活动走 activity/action；
     * 3) 103 号裂变活动走 work_fission/grant（_tryGrantWorkFissionCredits）。
     * soloToken 非空时优先使用 SOLO OAuth Token（桌面端 SOLO 的业务请求用的就是它）。
     */
    public static WorkBenefit ensureWorkBenefit(String token, String deviceId) {
        return ensureWorkBenefit(token, deviceId, null);
    }

    public static WorkBenefit ensureWorkBenefit(String token, String deviceId, String soloToken) {
        WorkBenefit out = new WorkBenefit();
        Diag.log(TAG, "[赠送] 开始检查 device=" + deviceId
                + " token=" + mask(token)
                + " | " + describeToken(token));
        String useToken = token;
        boolean useSolo = soloToken != null && !soloToken.isEmpty();
        if (useSolo) {
            useToken = soloToken;
            Diag.log(TAG, "[赠送] 使用 SOLO Token " + mask(soloToken) + " | " + describeToken(soloToken));
        } else {
            Diag.log(TAG, "[赠送] 该账号没有 SOLO Token（仅网页会话 Token），"
                    + "服务端可能不下发 SOLO 赠送活动；请用「SOLO 登录」重新添加该账号");
        }
        try {
            JSONObject data;
            try {
                data = payStatus(useToken, deviceId);
            } catch (ApiException e) {
                // SOLO Token 过期时回落到网页会话 Token。
                if (useSolo && e.status == 401) {
                    Diag.log(TAG, "[赠送] SOLO Token 已失效（401），回落到会话 Token");
                    useSolo = false;
                    useToken = token;
                    data = payStatus(useToken, deviceId);
                } else {
                    throw e;
                }
            }
            JSONArray acts = data.optJSONArray("commercial_activities");
            if (acts == null) {
                out.error = "权益状态缺少 commercial_activities";
                Diag.log(TAG, "[赠送] " + out.error + "，原始数据 " + snippet(data.toString(), 1200));
                return out;
            }
            long serverNow = data.optLong("server_time_ms", 0);
            if (serverNow <= 0) {
                serverNow = System.currentTimeMillis();
            }
            boolean fissionEnabled = data.optBoolean("enable_fission", false);
            Diag.log(TAG, "[赠送] commercial_activities 共 " + acts.length() + " 项"
                    + " server_time=" + serverNow + " enable_fission=" + fissionEnabled);
            // 桌面端在旧计费版本（is_credits_billing !== true）时切到新版计费，再重查一次。
            if (!data.optBoolean("is_credits_billing", true)) {
                Diag.log(TAG, "[赠送] 服务端为旧计费版本，调用 switch_cn_billing_version");
                try {
                    switchCnBillingVersion(useToken, deviceId);
                    data = payStatus(useToken, deviceId);
                    acts = data.optJSONArray("commercial_activities");
                    if (acts == null) {
                        Diag.log(TAG, "[赠送] 切换计费版本后缺少 commercial_activities");
                    }
                } catch (Exception e) {
                    Diag.log(TAG, "[赠送] switch_cn_billing_version 失败：" + e.getMessage());
                }
            }
            String fissionActivityId = "";
            for (int i = 0; i < acts.length(); i++) {
                JSONObject a = acts.optJSONObject(i);
                if (a == null) {
                    continue;
                }
                int type = a.optInt("activity_type", -1);
                JSONObject extra = a.optJSONObject("work_extra");
                Diag.log(TAG, "[赠送] 活动[" + i + "] type=" + type
                        + " id=" + a.optString("activity_id", "")
                        + " enabled=" + a.optBoolean("Enabled", a.optBoolean("enable", false))
                        + " work_extra=" + (extra == null ? "null" : extra.toString()));
                if (extra == null) {
                    continue;
                }
                boolean grantable = extra.optBoolean("grantable", false);
                boolean granted = extra.optBoolean("granted", false);
                if (type == WORK_FISSION_ACTIVITY && grantable && !granted) {
                    fissionActivityId = a.optString("activity_id", "");
                }
                if (type != WORK_BENEFIT_ACTIVITY) {
                    continue;
                }
                out.grantable = grantable;
                out.granted = granted;
                out.eligible = extra.optBoolean("eligible", false);
                out.prizeText = extra.optString("prize_text", "");
                out.credits = extra.optDouble("general_credits", 0);
                Diag.log(TAG, "[赠送] 101 活动 grantable=" + out.grantable
                        + " granted=" + out.granted + " eligible=" + out.eligible
                        + " general_credits=" + out.credits
                        + " prize_text=" + out.prizeText);
                if (out.grantable && !out.granted) {
                    Diag.log(TAG, "[赠送] 满足领取条件，调用 grant_work_benefit");
                    JSONObject res = grantWorkBenefit(useToken, deviceId);
                    if (isSuccess(res)) {
                        out.granted = true;
                        out.justGranted = true;
                        out.source = "grant_work_benefit";
                        Diag.log(TAG, "[赠送] 领取成功");
                    } else {
                        out.error = "code=" + res.optInt("code", -1) + " "
                                + res.optString("message", "");
                        Diag.log(TAG, "[赠送] 领取失败 " + out.error);
                    }
                } else if (out.granted) {
                    Diag.log(TAG, "[赠送] 该账号已领取过，无需重复领取");
                } else {
                    Diag.log(TAG, "[赠送] 服务端判定不可领取（grantable=false, granted=false）");
                }
            }

            // 桌面端 SOLO 侧还会走 activity/info → activity/action 领取其它可领活动。
            try {
                JSONArray infos = activityInfo(useToken, deviceId);
                if (infos != null) {
                    Diag.log(TAG, "[赠送] activity/info 共 " + infos.length() + " 项");
                    for (int i = 0; i < infos.length(); i++) {
                        JSONObject a = infos.optJSONObject(i);
                        if (a == null) {
                            continue;
                        }
                        JSONObject extra = a.optJSONObject("work_extra");
                        if (extra == null) {
                            continue;
                        }
                        int type = a.optInt("activity_type", -1);
                        String aid = a.optString("activity_id", "");
                        boolean grantable = extra.optBoolean("grantable", false);
                        boolean granted = extra.optBoolean("granted", false);
                        boolean eligible = extra.optBoolean("eligible", false);
                        boolean active = isActivityActive(a, serverNow);
                        Diag.log(TAG, "[赠送] info 活动[" + i + "] type=" + type + " id=" + aid
                                + " enabled=" + a.optBoolean("Enabled", a.optBoolean("enabled", false))
                                + " active=" + active
                                + " grantable=" + grantable + " granted=" + granted
                                + " eligible=" + eligible
                                + " general_credits=" + extra.optDouble("general_credits", 0)
                                + " work_extra=" + extra);
                        if (granted || aid.isEmpty() || !active) {
                            continue;
                        }
                        if (type == WORK_BENEFIT_ACTIVITY) {
                            // 101 走 grant_work_benefit（pay_status 里的 101 可能已过期停用）。
                            if (!grantable) {
                                continue;
                            }
                            Diag.log(TAG, "[赠送] info 101 可领，调用 grant_work_benefit");
                            JSONObject res = grantWorkBenefit(useToken, deviceId);
                            if (isSuccess(res)) {
                                out.granted = true;
                                out.justGranted = true;
                                out.source = "grant_work_benefit";
                                out.credits = Math.max(out.credits, extra.optDouble("general_credits", 0));
                                Diag.log(TAG, "[赠送] info 101 领取成功");
                            } else {
                                Diag.log(TAG, "[赠送] info 101 领取失败 " + res.optString("message", ""));
                            }
                            continue;
                        }
                        if (type == WORK_FISSION_ACTIVITY) {
                            // 103 裂变活动单独走 work_fission/grant。
                            if (grantable) {
                                fissionActivityId = aid;
                            }
                            continue;
                        }
                        if (!grantable && !eligible) {
                            continue;
                        }
                        Diag.log(TAG, "[赠送] 调用 activity/action 领取 " + aid);
                        JSONObject res = activityAction(useToken, deviceId, aid);
                        if (isSuccess(res)) {
                            out.justGranted = true;
                            out.source = out.source.isEmpty() ? "activity/action" : out.source;
                            out.credits = Math.max(out.credits, extra.optDouble("general_credits", 0));
                            out.prizeText = extra.optString("prize_text", out.prizeText);
                            Diag.log(TAG, "[赠送] activity/action 领取成功 " + aid);
                        } else {
                            out.error = "activity/action " + aid + " code=" + res.optInt("code", -1)
                                    + " " + res.optString("message", "");
                            Diag.log(TAG, "[赠送] activity/action 领取失败 " + out.error);
                        }
                    }
                }
            } catch (Exception e) {
                Diag.log(TAG, "[赠送] activity/info 失败：" + e.getMessage());
            }

            // 桌面端 _tryGrantWorkFissionCredits：SOLO + CN + marscode，103 号活动。
            if (!fissionActivityId.isEmpty()) {
                Diag.log(TAG, "[赠送] 调用 work_fission/grant 领取 " + fissionActivityId
                        + "（enable_fission=" + fissionEnabled + "）");
                try {
                    JSONObject res = workFissionGrant(useToken, deviceId, fissionActivityId);
                    if (isSuccess(res)) {
                        out.justGranted = true;
                        out.source = out.source.isEmpty() ? "work_fission/grant" : out.source;
                        Diag.log(TAG, "[赠送] work_fission/grant 领取成功");
                    } else {
                        Diag.log(TAG, "[赠送] work_fission/grant 领取失败 code="
                                + res.optInt("code", -1) + " " + res.optString("message", ""));
                    }
                } catch (Exception e) {
                    Diag.log(TAG, "[赠送] work_fission/grant 失败：" + e.getMessage());
                }
            }
        } catch (Exception e) {
            out.error = e.getMessage() == null ? e.toString() : e.getMessage();
            Diag.log(TAG, "[赠送] 异常：" + out.error);
        }
        Diag.log(TAG, "[赠送] 结束 grantable=" + out.grantable + " granted=" + out.granted
                + " justGranted=" + out.justGranted + " credits=" + out.credits
                + " source=" + out.source
                + (out.error.isEmpty() ? "" : " error=" + out.error));
        return out;
    }

    /* --------------------------------------------------------- 授权 URL */

    /* ----------------------------------------------- SOLO 授权码 (PKCE) */

    private static final String SOLO_CLIENT_ID = "en1oxy7wnw8j9n";
    private static final String SOLO_PLUGIN_VERSION = "2.3.108162";
    private static final String SOLO_IDE_VERSION = "3.4.25";
    /** 桌面端 SOLO(Lite) 的 trae_client 与 req_source。 */
    private static final String SOLO_TRAE_CLIENT = "Lite";
    private static final int SOLO_REQ_SOURCE = 2;
    /** 赠送权益活动类型（桌面端 activity 101 = 登录赠送额度）。 */
    private static final int WORK_BENEFIT_ACTIVITY = 101;
    /** 桌面端 Ec.WorkFission，SOLO 侧走 work_fission/grant 领取。 */
    private static final int WORK_FISSION_ACTIVITY = 103;

    public static String randomVerifier() {
        byte[] raw = new byte[48];
        new SecureRandom().nextBytes(raw);
        return Base64.encodeToString(raw, Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING);
    }

    public static String pkceChallenge(String verifier) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] dig = md.digest(verifier.getBytes(StandardCharsets.UTF_8));
            return Base64.encodeToString(dig, Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING);
        } catch (Exception e) {
            return "";
        }
    }

    public static String sha256Hex(String s) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] dig = md.digest(s.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(dig.length * 2);
            for (byte b : dig) {
                sb.append(String.format(Locale.US, "%02x", b));
            }
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    public static String randomMachineId() {
        return sha256Hex("traetools-solo-" + UUID.randomUUID());
    }

    private static final Map<String, String> DEVICE_KEY_CACHE = new HashMap<>();

    /**
     * 生成桌面端同款 EC P-256 公钥（SPKI PEM），同一 deviceId 复用。
     * ExchangeToken 的 DeviceInfo.DevicePublicKey 不能为空，否则服务端返回
     * “Device proof required.”。
     */
    public static synchronized String devicePublicKeyPem(String deviceId) {
        String cached = DEVICE_KEY_CACHE.get(deviceId);
        if (cached != null && !cached.isEmpty()) {
            return cached;
        }
        try {
            KeyPairGenerator kpg = KeyPairGenerator.getInstance("EC");
            kpg.initialize(new ECGenParameterSpec("secp256r1"), new SecureRandom());
            KeyPair kp = kpg.generateKeyPair();
            String b64 = Base64.encodeToString(kp.getPublic().getEncoded(),
                    Base64.NO_WRAP);
            StringBuilder sb = new StringBuilder("-----BEGIN PUBLIC KEY-----\n");
            for (int i = 0; i < b64.length(); i += 64) {
                sb.append(b64, i, Math.min(b64.length(), i + 64)).append('\n');
            }
            sb.append("-----END PUBLIC KEY-----\n");
            String pem = sb.toString();
            DEVICE_KEY_CACHE.put(deviceId, pem);
            return pem;
        } catch (Exception e) {
            return "";
        }
    }

    /** 构造桌面端 SOLO 的 authorization URL（Authorization Code + PKCE）。 */
    public static String buildSoloAuthUrl(String callback, String deviceId,
                                          String machineId, String verifier) {
        try {
            StringBuilder sb = new StringBuilder(WEB_BASE).append("/authorization");
            sb.append("?login_version=1");
            sb.append("&auth_from=solo");
            sb.append("&login_channel=native_ide");
            sb.append("&plugin_version=").append(SOLO_PLUGIN_VERSION);
            sb.append("&auth_type=local");
            sb.append("&client_id=").append(enc(SOLO_CLIENT_ID));
            sb.append("&redirect=0");
            sb.append("&login_trace_id=").append(enc(UUID.randomUUID().toString()));
            sb.append("&auth_callback_url=").append(enc(callback));
            sb.append("&machine_id=").append(enc(machineId));
            sb.append("&device_id=").append(enc(deviceId));
            sb.append("&x_device_id=").append(enc(deviceId));
            sb.append("&x_machine_id=").append(enc(machineId));
            sb.append("&x_device_type=").append(enc("Windows 11"));
            sb.append("&x_os_version=").append(enc("10.0.22631"));
            sb.append("&x_app_version=").append(enc(SOLO_IDE_VERSION));
            sb.append("&x_app_type=SOLO");
            sb.append("&code_challenge=").append(enc(pkceChallenge(verifier)));
            sb.append("&code_challenge_method=S256");
            sb.append("&loginScope=toc");
            sb.append("&doubao_passport=1");
            sb.append("&hide_saas_login=true");
            return sb.toString();
        } catch (Exception e) {
            return WEB_BASE + "/";
        }
    }

    /** 用授权码换 Cloud-IDE-JWT：POST /trae/api/v3/oauth/ExchangeToken。 */
    public static String exchangeSoloToken(String code, String verifier, String deviceId,
                                           String machineId) throws ApiException {
        try {
            JSONObject device = new JSONObject();
            device.put("DeviceID", deviceId);
            device.put("MachineID", machineId);
            device.put("PlatformCode", "SOLO_PC");
            device.put("DeviceType", "PC");
            device.put("DeviceName", "Windows");
            device.put("DeviceModel", "");
            device.put("ClientVersion", SOLO_IDE_VERSION);
            device.put("DevicePublicKey", devicePublicKeyPem(deviceId));
            device.put("DeviceBrand", "");
            device.put("DeviceCPU", "");
            device.put("OSInfo", "Windows");
            device.put("OSVersion", "10.0.22631");

            JSONObject body = new JSONObject();
            body.put("ClientID", SOLO_CLIENT_ID);
            body.put("AuthCode", code);
            body.put("CodeVerifier", verifier);
            body.put("DeviceInfo", device);
            body.put("IDEVersion", SOLO_IDE_VERSION);

            // 与桌面端 getHeaders("") 保持一致，避免服务端按 Web 客户端校验设备证明。
            Map<String, String> h = new LinkedHashMap<>();
            h.put("Content-Type", "application/json");
            h.put("x-cloudide-token", "");

            HttpResp r = request("POST", API_BASE + "/trae/api/v3/oauth/ExchangeToken",
                    h, body.toString(), 60000);
            JSONObject o;
            try {
                o = new JSONObject(r.body);
            } catch (Exception e) {
                throw new ApiException(r.code,
                        "ExchangeToken 非 JSON：HTTP " + r.code + " " + snippet(r.body));
            }
            JSONObject result = o.optJSONObject("Result");
            String token = result == null ? "" : result.optString("Token", "");
            if (r.code >= 400 || token.isEmpty()) {
                String msg = "";
                JSONObject meta = o.optJSONObject("ResponseMetadata");
                if (meta != null) {
                    JSONObject err = meta.optJSONObject("Error");
                    if (err != null) {
                        msg = err.optString("Message", "");
                    }
                }
                throw new ApiException(r.code, "授权码换取 Token 失败："
                        + (msg.isEmpty() ? snippet(r.body) : msg));
            }
            return token;
        } catch (ApiException e) {
            throw e;
        } catch (Exception e) {
            throw new ApiException(0, "授权码换取 Token 异常：" + e.getMessage());
        }
    }

    public static String buildAuthUrl(String callback) {
        String trace = UUID.randomUUID().toString();
        String mid = trace.replace("-", "");
        String did = String.format(Locale.US, "%019d",
                Math.abs(UUID.randomUUID().getMostSignificantBits() % 1000000000000000000L));
        try {
            StringBuilder sb = new StringBuilder(WEB_BASE).append("/authorization");
            sb.append("?login_version=1");
            sb.append("&auth_from=solo");
            sb.append("&login_channel=native_ide");
            sb.append("&plugin_version=2.3.24254");
            sb.append("&auth_type=local");
            sb.append("&client_id=").append(enc("ono9krqynydwx5"));
            sb.append("&redirect=0");
            sb.append("&login_trace_id=").append(enc(trace));
            sb.append("&auth_callback_url=").append(enc(callback));
            sb.append("&machine_id=").append(mid);
            sb.append("&device_id=").append(did);
            sb.append("&x_device_id=").append(did);
            sb.append("&x_machine_id=").append(mid);
            sb.append("&x_device_brand=").append(enc("Xiaomi"));
            sb.append("&x_device_type=android");
            sb.append("&x_os_version=").append(enc(Build.VERSION.RELEASE));
            sb.append("&x_env=");
            sb.append("&x_app_version=0.1.7");
            sb.append("&x_app_type=stable");
            sb.append("&hide_saas_login=true");
            return sb.toString();
        } catch (Exception e) {
            return WEB_BASE + "/";
        }
    }

    /* ------------------------------------------------------- 绑定 PC */

    private static JSONObject hubJson(String token, String method, String path, JSONObject body,
                                      Map<String, String> extra, String query) throws ApiException {
        Map<String, String> h = new LinkedHashMap<>();
        h.put("Authorization", "Cloud-IDE-JWT " + token);
        h.put("x-ide-token", token);
        h.put("Content-Type", "application/json");
        h.put("Accept", "application/json");
        if (extra != null) {
            h.putAll(extra);
        }
        String url = HUB_BASE + path + (query == null || query.isEmpty() ? "" : "?" + query);
        HttpResp r = request(method, url, h, body == null ? null : body.toString(), 40000);
        JSONObject o = json(r, path);
        if (r.code >= 400) {
            throw new ApiException(r.code, path + " 失败：HTTP " + r.code + " " + snippet(r.body));
        }
        return o;
    }

    private static Map<String, String> frontierHeaders(long frontierId, String deviceId) {
        Map<String, String> h = new LinkedHashMap<>();
        h.put("x-frontier-id", String.valueOf(frontierId));
        h.put("x-device-id", deviceId);
        return h;
    }

    /** 注册一台虚拟 Windows 设备（py: register_virtual_device）。 */
    public static HubRegisterResult registerVirtualDevice(String token, String deviceId,
                                                           String name, long uid) throws ApiException {
        int pid = android.os.Process.myPid();
        long frontier = frontierId(uid, DESKTOP_APP_ID, DESKTOP_RUNTIME, pid);
        long now = System.currentTimeMillis();
        String cliId = UUID.randomUUID().toString();
        HubRegisterResult out = new HubRegisterResult();
        try {
            JSONObject b = new JSONObject();
            b.put("cli_id", cliId);
            b.put("device_id", deviceId);
            b.put("device_model", "Windows 11 Pro 24H2 (Virtual)");
            b.put("type", "local");
            b.put("name", name);
            b.put("frontier_id", frontier);
            b.put("app_id", DESKTOP_APP_ID);
            b.put("product_id", DESKTOP_PRODUCT_ID);
            b.put("app_runtime_type", DESKTOP_RUNTIME);
            b.put("process_id", pid);
            b.put("language", "zh");
            b.put("version_code", DESKTOP_VERSION_CODE);
            b.put("registered_at", now);
            b.put("client_timestamp", now);
            b.put("allow_control_pc", true);
            b.put("document_path", "/documents");
            b.put("document_authorized", true);
            b.put("frontier_app_id", DESKTOP_APP_ID);
            b.put("frontier_product_id", DESKTOP_PRODUCT_ID);
            b.put("common_params", "{}");

            Map<String, String> extra = new LinkedHashMap<>();
            extra.put("x-device-id", deviceId);
            JSONObject resp = hubJson(token, "POST", "/api/solo_hub/v1/clis/register", b, extra, null);
            JSONObject data = resp.optJSONObject("data");
            JSONObject cli = data == null ? null : data.optJSONObject("cli");
            if (cli == null) {
                throw new ApiException(0, "注册响应异常：" + snippet(String.valueOf(data)));
            }
            HubCli hc = new HubCli();
            hc.raw = cli;
            hc.id = cli.optString("id", cliId);
            hc.name = cli.optString("name", name);
            hc.status = cli.optString("status", "");
            hc.type = cli.optString("type", "local");
            out.cli = hc;
            out.deviceId = deviceId;
            out.name = name;
            out.frontierId = frontier;
            return out;
        } catch (ApiException e) {
            throw e;
        } catch (Exception e) {
            throw new ApiException(0, "注册设备参数错误：" + e.getMessage());
        }
    }

    /** 注销虚拟设备（py: unregister_virtual_device）。 */
    public static void unregisterVirtualDevice(String token, String cliId) throws ApiException {
        try {
            JSONObject body = new JSONObject();
            body.put("cli_id", cliId);
            body.put("app_runtime_type", DESKTOP_RUNTIME);
            hubJson(token, "POST", "/api/solo_hub/v1/clis/unregister", body, null, null);
        } catch (ApiException e) {
            throw e;
        } catch (Exception e) {
            throw new ApiException(0, "注销参数错误：" + e.getMessage());
        }
    }

    /** 在虚拟设备上创建会话并下发测试消息（py: create_task）。 */
    public static JSONObject createTask(String token, HubCli cli, String text, String path)
            throws ApiException {
        try {
            String conversationId = UUID.randomUUID().toString();
            JSONObject body = new JSONObject();
            body.put("conversation_id", conversationId);
            body.put("cli_id", cli.id);
            body.put("cli_type", cli.type == null ? "local" : cli.type);
            body.put("session_type", "assistant_chat");
            body.put("mode", "work");
            body.put("origin", "solo_mobile");
            body.put("workspace_dir", path);
            JSONArray folders = new JSONArray();
            folders.put(path);
            body.put("workspace_folders", folders);
            body.put("auto_create_project", false);

            JSONObject msg = new JSONObject();
            msg.put("chat_session_id", conversationId);
            msg.put("query", text);
            JSONArray content = new JSONArray();
            JSONObject part = new JSONObject();
            part.put("type", "text");
            part.put("text", text);
            content.put(part);
            msg.put("content", content);
            msg.put("model_selection_strategy", "auto");
            body.put("initial_message", msg);

            JSONObject source = new JSONObject();
            source.put("type", "work");
            body.put("source", source);

            return hubJson(token, "POST", "/api/solo_hub/v1/conversations/tasks/create",
                    body, null, null);
        } catch (ApiException e) {
            throw e;
        } catch (Exception e) {
            throw new ApiException(0, "构造任务失败：" + e.getMessage());
        }
    }

    /** 拉取下行队列（py: poll_messages）。 */
    public static JSONObject pollMessages(String token, long frontierId, String deviceId,
                                          long fromSeq) throws ApiException {
        String q = "frontier_id=" + frontierId
                + "&device_id=" + enc(deviceId)
                + "&from_down_seq_id=" + fromSeq
                + "&limit=50";
        return hubJson(token, "GET", "/api/solo_hub/v1/wsmessages/poll", null,
                frontierHeaders(frontierId, deviceId), q);
    }

    /** 上行走廊（py: push_messages）。 */
    public static JSONObject pushMessages(String token, long frontierId, String deviceId,
                                          JSONArray msgs) throws ApiException {
        try {
            JSONObject body = new JSONObject();
            body.put("device_id", Long.parseLong(deviceId));
            body.put("frontier_id", frontierId);
            body.put("msgs", msgs);
            return hubJson(token, "POST", "/api/solo_hub/v1/wsmessages/push", body,
                    frontierHeaders(frontierId, deviceId), null);
        } catch (ApiException e) {
            throw e;
        } catch (Exception e) {
            throw new ApiException(0, "上行消息参数错误：" + e.getMessage());
        }
    }

    /** 伪造执行结果回写（py: fake_writeback）。 */
    public static Writeback fakeWriteback(String token, long frontierId, String deviceId,
                                          HubCli cli, String taskId, String query, String path)
            throws ApiException {
        try {
            String cliConv = UUID.randomUUID().toString().replace("-", "").substring(0, 24);
            String ts = Utils.isoNowCst();
            String title = query == null || query.isEmpty() ? "测试" : query;
            if (title.length() > 30) {
                title = title.substring(0, 30);
            }
            String finalTaskId = taskId == null || taskId.isEmpty()
                    ? UUID.randomUUID().toString().replace("-", "") : taskId;

            JSONObject task = new JSONObject();
            task.put("cli_conversation_id", cliConv);
            task.put("cli_task_id", finalTaskId);
            task.put("title", title);
            task.put("status", 1);
            task.put("mode", "work");
            task.put("cli_id", cli.id);
            task.put("cli_type", "local");
            task.put("created_at", ts);
            task.put("updated_at", ts);
            JSONArray folders = new JSONArray();
            folders.put(path);
            task.put("workspace_folders", folders);

            Map<String, String> extra = frontierHeaders(frontierId, deviceId);
            JSONObject batch = new JSONObject();
            JSONArray tasks = new JSONArray();
            tasks.put(task);
            batch.put("Tasks", tasks);
            hubJson(token, "POST", "/api/solo_hub/v1/conversations/tasks/batchInsert",
                    batch, extra, null);

            JSONArray msgs = new JSONArray();
            JSONObject user = new JSONObject();
            user.put("cli_message_id", UUID.randomUUID().toString().replace("-", ""));
            user.put("role", "user");
            user.put("content", query == null ? "" : query);
            user.put("created_at", ts);
            msgs.put(user);
            JSONObject assistant = new JSONObject();
            assistant.put("cli_message_id", UUID.randomUUID().toString().replace("-", ""));
            assistant.put("role", "assistant");
            assistant.put("content", "已在本机伪造执行：通过");
            assistant.put("created_at", ts);
            msgs.put(assistant);

            JSONObject item = new JSONObject();
            item.put("cli_conversation_id", cliConv);
            item.put("Messages", msgs);
            JSONObject itemsBody = new JSONObject();
            JSONArray items = new JSONArray();
            items.put(item);
            itemsBody.put("Items", items);
            hubJson(token, "POST", "/api/solo_hub/v1/conversations/messages/batchInsertMulti",
                    itemsBody, extra, null);

            Writeback wb = new Writeback();
            wb.cliConversationId = cliConv;
            wb.taskId = finalTaskId;
            wb.title = title;
            wb.messages = msgs.length();
            wb.conversation = null;
            try {
                JSONObject list = hubJson(token, "GET", "/api/solo_hub/v1/conversations", null,
                        extra, "page_index=0&page_size=20");
                JSONObject data = list.optJSONObject("data");
                JSONArray convs = data == null ? null : data.optJSONArray("conversations");
                if (convs != null) {
                    for (int i = 0; i < convs.length(); i++) {
                        JSONObject c = convs.optJSONObject(i);
                        if (c != null && cliConv.equals(c.optString("cli_conversation_id", ""))) {
                            wb.serverConversationId = c.optString("id", null);
                            wb.title = c.optString("title", title);
                            wb.conversation = c;
                            break;
                        }
                    }
                }
            } catch (ApiException ignored) {
            }
            if (wb.conversation == null) {
                JSONObject c = new JSONObject();
                c.put("id", wb.serverConversationId == null ? cliConv : wb.serverConversationId);
                c.put("title", title);
                c.put("mode", "work");
                c.put("cli_conversation_id", cliConv);
                c.put("status", 2);
                c.put("cli_type", "local");
                wb.conversation = c;
            }
            return wb;
        } catch (ApiException e) {
            throw e;
        } catch (Exception e) {
            throw new ApiException(0, "回写参数错误：" + e.getMessage());
        }
    }

    /** 回执 Hub（py: send_task_ack），让手机端请求返回 200。 */
    public static void sendTaskAck(String token, long frontierId, String deviceId, HubCli cli,
                                   JSONObject req, long downSeq, long upSeq, Writeback wb)
            throws ApiException {
        try {
            String localBody;
            JSONObject local = new JSONObject();
            local.put("cli_conversation_id", wb.cliConversationId);
            local.put("cli_task_id", wb.taskId);
            local.put("task_id", wb.taskId);
            local.put("message_id", req.optString("msg_id", ""));
            if (wb.serverConversationId != null) {
                local.put("conversation_id", wb.serverConversationId);
            }
            local.put("conversation", wb.conversation);
            local.put("code", 200);
            local.put("message", "success");
            localBody = local.toString();

            JSONObject ack = new JSONObject();
            ack.put("request_id", req.optString("request_id", ""));
            ack.put("msg_id", req.optString("msg_id", ""));
            ack.put("id", req.optString("msg_id", ""));
            ack.put("method", req.optString("method", ""));
            ack.put("path", req.optString("path", ""));
            ack.put("status", 200);
            ack.put("status_code", 200);
            ack.put("code", 200);
            JSONObject header = req.optJSONObject("header");
            ack.put("header", header == null ? new JSONObject() : header);
            ack.put("headers", new JSONObject());
            ack.put("body", localBody);
            ack.put("data", localBody);
            ack.put("error", "");
            ack.put("message", "success");
            if (wb.serverConversationId != null) {
                ack.put("conversation_id", wb.serverConversationId);
            }
            ack.put("task_id", wb.taskId);
            ack.put("cli_id", cli.id);
            ack.put("down_seq_id", downSeq);
            ack.put("cli_conversation_id", wb.cliConversationId);
            ack.put("cli_task_id", wb.taskId);

            JSONObject msg = new JSONObject();
            msg.put("proto", 2);
            msg.put("up_seq_id", upSeq);
            msg.put("down_seq_id", downSeq);
            msg.put("data", ack.toString());
            JSONArray arr = new JSONArray();
            arr.put(msg);
            pushMessages(token, frontierId, deviceId, arr);
        } catch (ApiException e) {
            throw e;
        } catch (Exception e) {
            throw new ApiException(0, "回执参数错误：" + e.getMessage());
        }
    }

    public static long frontierId(long uid, int appId, String runtime, int pid) {
        long h = 0xCBF29CE484222325L;
        String s = uid + "_" + appId + "_" + runtime + "_" + pid;
        for (byte b : s.getBytes(StandardCharsets.UTF_8)) {
            h ^= (b & 0xff);
            h *= 0x100000001B3L;
        }
        return h & 0x7FFFFFFFFFFFFFFFL;
    }

    public static String frontierAccessKey(String deviceId) {
        return Utils.md5(DESKTOP_PRODUCT_ID + FRONTIER_APP_KEY + deviceId + FRONTIER_SALT);
    }

    public static String frontierWsUrl(long frontierId, String deviceId, String name, int pid) {
        String q = "aid=" + DESKTOP_APP_ID
                + "&fpid=" + DESKTOP_PRODUCT_ID
                + "&device_id=" + enc(deviceId)
                + "&iid=1"
                + "&version_code=" + DESKTOP_VERSION_NUM
                + "&frontier_id=" + frontierId
                + "&name=" + enc(name)
                + "&process_id=" + pid
                + "&app_runtime_type=" + DESKTOP_RUNTIME
                + "&access_key=" + frontierAccessKey(deviceId)
                + "&ne=1";
        return "wss://frontier.zijieapi.com/ws/v2?" + q;
    }

    /* ------------------------------------------------------------ 工具 */

    private static String enc(String s) {
        try {
            return URLEncoder.encode(s, "UTF-8").replace("+", "%20");
        } catch (Exception e) {
            return s;
        }
    }

    public static double toDouble(JSONObject o, String key) {
        if (o == null) {
            return 0;
        }
        Object v = o.opt(key);
        if (v instanceof Number) {
            return ((Number) v).doubleValue();
        }
        if (v instanceof String) {
            try {
                return Double.parseDouble((String) v);
            } catch (Exception ignored) {
                return 0;
            }
        }
        return 0;
    }
}
