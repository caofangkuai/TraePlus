package com.cfks.traeplus;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * 完整复刻 traework.py 的“绑定 PC”流程：
 * 登录 -> 注册虚拟 Windows 设备 -> 建立 Frontier 长连接 -> 下发“测试”
 * -> 伪造执行并回写会话/消息 -> 回执 Hub -> 查询积分 -> 注销设备。
 *
 * 每次绑定使用随机 16 位设备号（不落库复用）。
 */
public final class PcBinder {

    public interface Progress {
        void onProgress(String text);
    }

    public static class Outcome {
        public boolean registered;
        public boolean testOk;
        public int handled;
        public String deviceId;
        public String cliId;
        public String name;
        public String message = "";
    }

    private static final String DEVICE_NAME = "TraePlus-Virtual-Windows";
    private static final String WORKSPACE = "/documents";

    private PcBinder() {
    }

    public static Outcome bind(Account account, Progress progress) throws Exception {
        Progress p = progress == null ? text -> { } : progress;
        if (account.session == null || account.session.isEmpty()) {
            throw new Exception("账号缺少 X-Cloudide-Session");
        }

        p.onProgress("获取 Token…");
        String token = ApiClient.getToken(account.session);
        long uid = ApiClient.uidOf(token);
        if (uid <= 0) {
            uid = account.accountUid;
        }

        // 用户要求：每次绑定都使用随机设备号
        String deviceId = Utils.randomDeviceId();

        p.onProgress("注册虚拟 PC 设备…");
        ApiClient.HubRegisterResult reg = ApiClient.registerVirtualDevice(
                token, deviceId, DEVICE_NAME, uid);
        Outcome out = new Outcome();
        out.registered = true;
        out.deviceId = deviceId;
        out.cliId = reg.cli.id;
        out.name = reg.name;
        if (reg.cli.name != null && !reg.cli.name.isEmpty()) {
            out.name = reg.cli.name;
        }

        p.onProgress("连接 Frontier 长连接…");
        FrontierSocket ws = null;
        try {
            ws = new FrontierSocket(ApiClient.frontierWsUrl(
                    reg.frontierId, deviceId, DEVICE_NAME, android.os.Process.myPid()), token);
            ws.connect(12000);
        } catch (Exception e) {
            out.message = "长连接失败：" + e.getMessage();
        }

        int handled = 0;
        String lastError = out.message;
        long seq = 0;
        long upSeq = 0;
        boolean sentOk = false;
        int createAttempts = 0;
        long start = System.currentTimeMillis();
        long deadline = start + 30000;
        long nextCreateAt = start + 2000;

        try {
            while (System.currentTimeMillis() < deadline && handled == 0) {
                long now = System.currentTimeMillis();
                if (!sentOk && createAttempts < 3 && now >= nextCreateAt) {
                    p.onProgress("下发测试任务…");
                    try {
                        ApiClient.createTask(token, reg.cli, "测试", WORKSPACE);
                        sentOk = true;
                        p.onProgress("等待任务下发…");
                    } catch (ApiClient.ApiException e) {
                        createAttempts++;
                        lastError = "下发测试失败：" + e.getMessage();
                        nextCreateAt = now + 6000;
                    }
                }

                JSONObject resp;
                try {
                    resp = ApiClient.pollMessages(token, reg.frontierId, deviceId, seq);
                } catch (ApiClient.ApiException e) {
                    lastError = "拉取任务失败：" + e.getMessage();
                    break;
                }

                JSONObject data = resp.optJSONObject("data");
                JSONArray msgs = data == null ? null : data.optJSONArray("msgs");
                if (msgs != null) {
                    for (int i = 0; i < msgs.length(); i++) {
                        JSONObject mm = msgs.optJSONObject(i);
                        if (mm == null) {
                            continue;
                        }
                        seq = Math.max(seq, parseLong(mm, "down_seq_id"));
                        JSONObject req;
                        try {
                            req = new JSONObject(mm.optString("data", "{}"));
                        } catch (Exception e) {
                            continue;
                        }
                        if (!req.optString("path", "").endsWith("tasks/create")) {
                            continue;
                        }
                        JSONObject inner = null;
                        try {
                            inner = new JSONObject(req.optString("body", "{}"));
                        } catch (Exception ignored) {
                        }
                        String query = inner == null ? "" : inner.optString("query", "");
                        String taskId = inner == null ? "" : inner.optString("task_id", "");

                        p.onProgress("收到任务，回写中…");
                        ApiClient.Writeback wb = ApiClient.fakeWriteback(
                                token, reg.frontierId, deviceId, reg.cli, taskId, query, WORKSPACE);
                        upSeq++;
                        ApiClient.sendTaskAck(token, reg.frontierId, deviceId, reg.cli,
                                req, parseLong(mm, "down_seq_id"), upSeq, wb);
                        handled++;
                        p.onProgress("回写完成，已回执");
                        break;
                    }
                }
                if (handled == 0) {
                    Thread.sleep(1500);
                }
            }
        } finally {
            p.onProgress("查询账号积分…");
            try {
                ApiClient.Credits credits = ApiClient.getCredits(token, deviceId);
                applyCredits(account, credits);
            } catch (Exception ignored) {
            }

            p.onProgress("解绑虚拟设备…");
            for (int i = 0; i < 3; i++) {
                try {
                    ApiClient.unregisterVirtualDevice(token, reg.cli.id);
                } catch (Exception e) {
                    lastError = "解绑失败：" + e.getMessage();
                }
                if (i < 2) {
                    try {
                        Thread.sleep(2000);
                    } catch (InterruptedException ignored) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
            }
            if (ws != null) {
                ws.close();
            }
        }

        out.handled = handled;
        out.testOk = handled > 0;
        if (out.testOk) {
            out.message = "";
        } else if (out.message == null || out.message.isEmpty()) {
            out.message = lastError == null || lastError.isEmpty()
                    ? "自测未收到任务（设备可能未及时上线）" : lastError;
        }
        return out;
    }

    public static void applyCredits(Account a, ApiClient.Credits c) {
        a.creditsLimit = c.limit;
        a.creditsUsed = c.used;
        a.creditsRemaining = c.remaining;
        a.packs = c.packs;
    }

    private static long parseLong(JSONObject o, String key) {
        if (o == null) {
            return 0;
        }
        Object v = o.opt(key);
        if (v instanceof Number) {
            return ((Number) v).longValue();
        }
        if (v instanceof String) {
            try {
                return Long.parseLong((String) v);
            } catch (Exception ignored) {
            }
        }
        return 0;
    }
}
