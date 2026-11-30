package com.cfks.traeplus;

import org.json.JSONObject;

public class Account {

    public String id;
    public String name;
    public String session;
    public String refreshToken;
    /** SOLO 登录换取的 Cloud-IDE-JWT：桌面端 SOLO 的业务请求用的就是它。 */
    public String soloToken;
    public String deviceId;
    public long accountUid;
    public String screenName;
    public String mobileMasked;
    public String avatarUrl;
    public double creditsLimit;
    public double creditsUsed;
    public double creditsRemaining = -1;
    public int packs;
    public boolean isStudent;
    public String lastCheckinDate;
    public long lastCheckinAt;
    public String lastError;
    public String boundCliId;
    public String boundName;
    public String boundDeviceId;
    public long boundAt;
    public boolean boundOnline;
    public boolean boundTestOk;
    public String pending;
    public String createdAt;
    public long updatedAt;

    public boolean hasBound() {
        return boundCliId != null && !boundCliId.isEmpty();
    }

    public String displayName() {
        if (name != null && !name.trim().isEmpty()) {
            return name.trim();
        }
        if (screenName != null && !screenName.trim().isEmpty()) {
            return screenName.trim();
        }
        if (mobileMasked != null && !mobileMasked.isEmpty()) {
            return mobileMasked;
        }
        if (accountUid > 0) {
            return "账号 " + accountUid;
        }
        return "未命名账号";
    }

    public boolean hasCredits() {
        return creditsLimit > 0 || creditsRemaining >= 0;
    }

    public String creditsText() {
        if (!hasCredits()) {
            return "积分未获取";
        }
        if (creditsLimit > 0) {
            return "已用 " + Utils.fmt(creditsUsed) + " / " + Utils.fmt(creditsLimit)
                    + " · 剩余 " + Utils.fmt(Math.max(0, creditsRemaining));
        }
        return "剩余积分 " + Utils.fmt(creditsRemaining);
    }

    public String statusText() {
        if (pending != null && !pending.isEmpty()) {
            return pending;
        }
        StringBuilder sb = new StringBuilder();
        if (hasBound()) {
            sb.append("PC 已绑定");
            sb.append(boundTestOk ? " · 自测通过" : " · 自测未通过");
        } else if (lastError != null && !lastError.isEmpty()) {
            sb.append(lastError);
        }
        if (lastCheckinDate != null && lastCheckinDate.equals(Utils.dateToday())) {
            if (sb.length() > 0) {
                sb.append(" · ");
            }
            sb.append("今日已签到");
        }
        if (isStudent) {
            if (sb.length() > 0) {
                sb.append(" · ");
            }
            sb.append("学生认证");
        }
        return sb.toString();
    }

    public JSONObject toJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("id", id);
            o.put("name", name);
            o.put("session", session);
            o.put("refreshToken", refreshToken);
            o.put("soloToken", soloToken);
            o.put("deviceId", deviceId);
            o.put("accountUid", accountUid);
            o.put("screenName", screenName);
            o.put("mobileMasked", mobileMasked);
            o.put("avatarUrl", avatarUrl);
            o.put("creditsLimit", creditsLimit);
            o.put("creditsUsed", creditsUsed);
            o.put("creditsRemaining", creditsRemaining);
            o.put("packs", packs);
            o.put("isStudent", isStudent);
            o.put("lastCheckinDate", lastCheckinDate);
            o.put("lastCheckinAt", lastCheckinAt);
            o.put("boundCliId", boundCliId);
            o.put("boundName", boundName);
            o.put("boundDeviceId", boundDeviceId);
            o.put("boundAt", boundAt);
            o.put("boundOnline", boundOnline);
            o.put("boundTestOk", boundTestOk);
            o.put("createdAt", createdAt);
            o.put("updatedAt", updatedAt);
        } catch (Exception ignored) {
        }
        return o;
    }

    public static Account fromJson(JSONObject o) {
        if (o == null) {
            return null;
        }
        Account a = new Account();
        a.id = o.optString("id", null);
        a.name = o.optString("name", null);
        a.session = o.optString("session", null);
        a.refreshToken = o.optString("refreshToken", null);
        a.soloToken = o.optString("soloToken", null);
        a.deviceId = o.optString("deviceId", null);
        a.accountUid = o.optLong("accountUid", 0);
        a.screenName = o.optString("screenName", null);
        a.mobileMasked = o.optString("mobileMasked", null);
        a.avatarUrl = o.optString("avatarUrl", null);
        a.creditsLimit = o.optDouble("creditsLimit", 0);
        a.creditsUsed = o.optDouble("creditsUsed", 0);
        a.creditsRemaining = o.optDouble("creditsRemaining", -1);
        a.packs = o.optInt("packs", 0);
        a.isStudent = o.optBoolean("isStudent", false);
        a.lastCheckinDate = o.optString("lastCheckinDate", null);
        a.lastCheckinAt = o.optLong("lastCheckinAt", 0);
        a.boundCliId = o.optString("boundCliId", null);
        a.boundName = o.optString("boundName", null);
        a.boundDeviceId = o.optString("boundDeviceId", null);
        a.boundAt = o.optLong("boundAt", 0);
        a.boundOnline = o.optBoolean("boundOnline", false);
        a.boundTestOk = o.optBoolean("boundTestOk", false);
        a.createdAt = o.optString("createdAt", null);
        a.updatedAt = o.optLong("updatedAt", 0);
        if (a.session == null || a.session.isEmpty()) {
            return null;
        }
        return a;
    }
}
