package com.cfks.traeplus;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

public final class AccountStore {

    private static final String PREF = "traetools_store";
    private static final String KEY_ACCOUNTS = "accounts";

    private static AccountStore instance;

    private final SharedPreferences sp;
    private final List<Account> accounts = new ArrayList<>();

    public static synchronized AccountStore get(Context ctx) {
        if (instance == null) {
            instance = new AccountStore(ctx.getApplicationContext());
        }
        return instance;
    }

    private AccountStore(Context ctx) {
        sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
        load();
        ensureUniqueDeviceIds();
    }

    private void load() {
        accounts.clear();
        String raw = sp.getString(KEY_ACCOUNTS, "[]");
        try {
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                Account a = Account.fromJson(arr.optJSONObject(i));
                if (a != null) {
                    if (a.id == null || a.id.isEmpty()) {
                        a.id = java.util.UUID.randomUUID().toString();
                    }
                    if (a.deviceId == null || !a.deviceId.matches("\\d{16}")) {
                        a.deviceId = Utils.randomDeviceId();
                    }
                    // 进程重启后长连接已断开，避免展示「在线」
                    a.boundOnline = false;
                    accounts.add(a);
                }
            }
        } catch (Exception ignored) {
        }
    }

    public synchronized void save() {
        JSONArray arr = new JSONArray();
        for (Account a : accounts) {
            arr.put(a.toJson());
        }
        sp.edit().putString(KEY_ACCOUNTS, arr.toString()).apply();
    }

    /** 保证每个账号的设备号互不相同（修复历史数据里重复的设备号）。 */
    public synchronized void ensureUniqueDeviceIds() {
        java.util.Set<String> used = new java.util.HashSet<>();
        boolean changed = false;
        for (Account a : accounts) {
            String id = a.deviceId;
            if (id == null || !id.matches("\\d{16}") || used.contains(id)) {
                do {
                    id = Utils.randomDeviceId();
                } while (used.contains(id));
                a.deviceId = id;
                changed = true;
            }
            used.add(id);
        }
        if (changed) {
            save();
        }
    }

    /** 生成一个当前账号列表里未使用过的设备号。 */
    public synchronized String newDeviceId() {
        java.util.Set<String> used = new java.util.HashSet<>();
        for (Account a : accounts) {
            if (a.deviceId != null) {
                used.add(a.deviceId);
            }
        }
        String id;
        do {
            id = Utils.randomDeviceId();
        } while (used.contains(id));
        return id;
    }

    public synchronized List<Account> all() {
        return new ArrayList<>(accounts);
    }

    public synchronized int size() {
        return accounts.size();
    }

    public synchronized Account byId(String id) {
        for (Account a : accounts) {
            if (a.id != null && a.id.equals(id)) {
                return a;
            }
        }
        return null;
    }

    public synchronized Account findByUid(long uid) {
        if (uid <= 0) {
            return null;
        }
        for (Account a : accounts) {
            if (a.accountUid == uid) {
                return a;
            }
        }
        return null;
    }

    public synchronized Account findBySession(String session) {
        if (session == null) {
            return null;
        }
        for (Account a : accounts) {
            if (session.equals(a.session)) {
                return a;
            }
        }
        return null;
    }

    public synchronized void add(Account a) {
        accounts.add(a);
        save();
    }

    public synchronized void remove(Collection<String> ids) {
        accounts.removeIf(a -> ids.contains(a.id));
        save();
    }

    public synchronized void putOrMerge(Account a) {
        Account old = byId(a.id);
        if (old == null) {
            accounts.add(a);
        }
        save();
    }
}
