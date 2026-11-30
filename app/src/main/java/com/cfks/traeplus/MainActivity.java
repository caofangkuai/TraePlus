package com.cfks.traeplus;

import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.EditText;
import android.widget.TextView;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.SwitchCompat;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

public class MainActivity extends AppCompatActivity implements AccountAdapter.Listener {

    private AccountStore store;
    private AccountAdapter adapter;

    private TextView tvSubtitle;
    private TextView tvSelected;
    private TextView btnSelectAll;
    private TextView emptyView;
    private View batchBar;

    private ActivityResultLauncher<String> createDocLauncher;
    private ActivityResultLauncher<String[]> openDocLauncher;
    private ActivityResultLauncher<Intent> authLauncher;

    private AlertDialog addDialog;
    private EditText addSessionInput;
    private TextView addStatus;

    private boolean busy;
    private String busyText;

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        Ui.applyEdgeToEdge(this, findViewById(R.id.root));

        store = AccountStore.get(this);

        tvSubtitle = findViewById(R.id.tvSubtitle);
        tvSelected = findViewById(R.id.tvSelected);
        btnSelectAll = findViewById(R.id.btnSelectAll);
        emptyView = findViewById(R.id.emptyView);
        batchBar = findViewById(R.id.batchBar);

        RecyclerView recycler = findViewById(R.id.recycler);
        adapter = new AccountAdapter(this, this);
        recycler.setLayoutManager(new LinearLayoutManager(this));
        recycler.setAdapter(adapter);

        createDocLauncher = registerForActivityResult(
                new ActivityResultContracts.CreateDocument("application/json"),
                uri -> {
                    if (uri != null) {
                        exportTo(uri);
                    }
                });

        openDocLauncher = registerForActivityResult(
                new ActivityResultContracts.OpenDocument(),
                uri -> {
                    if (uri != null) {
                        importFrom(uri);
                    }
                });

        authLauncher = registerForActivityResult(
                new ActivityResultContracts.StartActivityForResult(),
                result -> {
                    if (result.getResultCode() == RESULT_OK && result.getData() != null) {
                        String session = result.getData().getStringExtra(AuthLoginActivity.EXTRA_SESSION);
                        // SOLO 登录拿到的 Cloud-IDE-JWT：桌面端 SOLO 的赠送/签到请求用的就是它，必须保留。
                        String soloToken = result.getData().getStringExtra(AuthLoginActivity.EXTRA_TOKEN);
                        if (session != null && !session.isEmpty()) {
                            String loginDeviceId = result.getData()
                                    .getStringExtra(AuthLoginActivity.EXTRA_DEVICE_ID);
                            if (addSessionInput != null) {
                                addSessionInput.setText(session);
                            }
                            if (addStatus != null) {
                                addStatus.setTextColor(ContextCompat.getColor(this, R.color.success));
                                addStatus.setText("已获取会话，正在添加…");
                            }
                            if (addDialog != null && addDialog.isShowing()) {
                                addDialog.dismiss();
                            }
                            addAccount(session, loginDeviceId, soloToken);
                        } else {
                            if (soloToken != null && !soloToken.isEmpty()) {
                                showSoloToken(soloToken);
                            } else {
                                Utils.toast(this, "未获取到 X-Cloudide-Session");
                            }
                        }
                    }
                });

        findViewById(R.id.btnAdd).setOnClickListener(v -> showAddDialog());
        findViewById(R.id.btnImport).setOnClickListener(v -> {
            if (busy) {
                Utils.toast(this, "正在处理，请稍候");
                return;
            }
            openDocLauncher.launch(new String[]{"application/json", "text/plain", "*/*"});
        });
        findViewById(R.id.btnExport).setOnClickListener(v -> {
            if (busy) {
                Utils.toast(this, "正在处理，请稍候");
                return;
            }
            if (store.size() == 0) {
                Utils.toast(this, "没有可导出的账号");
                return;
            }
            createDocLauncher.launch("traeplus-accounts-" + Utils.fileStamp() + ".json");
        });
        findViewById(R.id.btnRefresh).setOnClickListener(v -> {
            List<Account> targets = adapter.selectedAccounts();
            if (targets.isEmpty()) {
                targets = store.all();
            }
            if (targets.isEmpty()) {
                Utils.toast(this, "没有账号");
                return;
            }
            refreshAccounts(targets);
        });
        btnSelectAll.setOnClickListener(v -> adapter.selectAll(!adapter.allSelected()));
        findViewById(R.id.btnSettings).setOnClickListener(v -> showSettings());

        findViewById(R.id.btnCheckin).setOnClickListener(v -> {
            List<Account> targets = adapter.selectedAccounts();
            if (targets.isEmpty()) {
                targets = store.all();
            }
            if (targets.isEmpty()) {
                Utils.toast(this, "没有账号");
                return;
            }
            checkinAccounts(targets);
        });

        findViewById(R.id.btnBatchCheckin).setOnClickListener(v ->
                checkinAccounts(requireSelection()));
        findViewById(R.id.btnBatchBind).setOnClickListener(v ->
                bindAccounts(requireSelection()));
        findViewById(R.id.btnBatchDelete).setOnClickListener(v ->
                confirmDelete(requireSelection()));
        findViewById(R.id.btnBatchCancel).setOnClickListener(v -> adapter.clearSelection());

        reload();
    }

    private List<Account> requireSelection() {
        List<Account> sel = adapter.selectedAccounts();
        if (sel.isEmpty()) {
            Utils.toast(this, "请先勾选账号");
        }
        return sel;
    }

    private void reload() {
        adapter.setItems(store.all());
        updateHeader();
    }

    private void updateHeader() {
        int total = adapter.getItemCount();
        int sel = adapter.selectedCount();
        if (busy) {
            tvSubtitle.setText(busyText == null ? "处理中…" : busyText);
        } else {
            tvSubtitle.setText("共 " + total + " 个账号");
        }
        batchBar.setVisibility(sel > 0 && !busy ? View.VISIBLE : View.GONE);
        tvSelected.setText("已选 " + sel + " 个");
        btnSelectAll.setText(adapter.allSelected() && total > 0 ? "取消全选" : "全选");
        emptyView.setVisibility(total == 0 ? View.VISIBLE : View.GONE);
    }

    private void setBusy(boolean value, String text) {
        busy = value;
        busyText = text;
        updateHeader();
    }

    /* ------------------------------------------------------ 列表回调 */

    @Override
    public void onSelectionChanged() {
        updateHeader();
    }

    @Override
    public void onUse(Account account) {
        if (account.session == null || account.session.isEmpty()) {
            Utils.toast(this, "该账号缺少 Session，请重新添加");
            return;
        }
        Intent i = new Intent(this, WebActivity.class);
        i.putExtra(WebActivity.EXTRA_SESSION, account.session);
        i.putExtra(WebActivity.EXTRA_NAME, account.displayName());
        startActivity(i);
    }

    @Override
    public void onBind(Account account) {
        List<Account> one = new ArrayList<>();
        one.add(account);
        bindAccounts(one);
    }

    @Override
    public void onRename(Account account) {
        EditText input = new EditText(this);
        input.setText(account.displayName());
        input.setSelection(input.getText().length());
        int p = (int) (20 * getResources().getDisplayMetrics().density);
        input.setPadding(p, p / 2, p, p / 2);
        new AlertDialog.Builder(this)
                .setTitle("账号改名")
                .setView(input)
                .setPositiveButton("保存", (d, w) -> {
                    String name = input.getText().toString().trim();
                    if (name.isEmpty()) {
                        Utils.toast(this, "名称不能为空");
                        return;
                    }
                    account.name = name;
                    store.save();
                    adapter.notifyAccount(account);
                    updateHeader();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    @Override
    public void onDelete(Account account) {
        List<Account> one = new ArrayList<>();
        one.add(account);
        confirmDelete(one);
    }

    /* -------------------------------------------------------- 添加账号 */

    private void showAddDialog() {
        if (busy) {
            Utils.toast(this, "正在处理，请稍候");
            return;
        }
        View view = LayoutInflater.from(this).inflate(R.layout.dialog_add, null);
        final EditText sessionInput = view.findViewById(R.id.inputSession);
        final TextView status = view.findViewById(R.id.addStatus);

        AlertDialog dialog = new AlertDialog.Builder(this).setView(view).create();
        dialog.setOnDismissListener(d -> {
            if (addDialog == d) {
                addDialog = null;
                addSessionInput = null;
                addStatus = null;
            }
        });
        dialog.show();
        addDialog = dialog;
        addSessionInput = sessionInput;
        addStatus = status;

        view.findViewById(R.id.btnCancel).setOnClickListener(v -> dialog.dismiss());

        view.findViewById(R.id.btnPaste).setOnClickListener(v -> {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null && cm.hasPrimaryClip() && cm.getPrimaryClip() != null
                    && cm.getPrimaryClip().getItemCount() > 0) {
                CharSequence text = cm.getPrimaryClip().getItemAt(0).coerceToText(this);
                if (text != null) {
                    sessionInput.setText(text.toString());
                }
            }
        });

        view.findViewById(R.id.btnAddConfirm).setOnClickListener(v -> {
            String raw = sessionInput.getText().toString();
            if (Utils.extractSession(raw) == null) {
                status.setTextColor(ContextCompat.getColor(this, R.color.danger));
                status.setText("无法识别 X-Cloudide-Session，请检查粘贴内容");
                return;
            }
            dialog.dismiss();
            addAccount(raw);
        });

        view.findViewById(R.id.btnAuthLogin).setOnClickListener(v -> {
            Intent intent = new Intent(this, AuthLoginActivity.class);
            intent.putExtra(AuthLoginActivity.EXTRA_MODE_SOLO, true);
            authLauncher.launch(intent);
        });
    }

    /* ------------------------------------------------------------ 设置 */

    private void showSettings() {
        View view = LayoutInflater.from(this).inflate(R.layout.dialog_settings, null);
        final SharedPreferences prefs = getSharedPreferences("web_prefs", MODE_PRIVATE);

        SwitchCompat swDebug = view.findViewById(R.id.swDebug);
        SwitchCompat swErrorBar = view.findViewById(R.id.swErrorBar);
        View rowDebug = view.findViewById(R.id.rowDebug);
        View rowErrorBar = view.findViewById(R.id.rowErrorBar);

        swDebug.setChecked(prefs.getBoolean("debug_mode", false));
        swErrorBar.setChecked(prefs.getBoolean("error_bar", false));

        View rowBabelCache = view.findViewById(R.id.rowBabelCache);
        final TextView tvBabelCache = view.findViewById(R.id.tvBabelCache);
        tvBabelCache.setText(PageCompat.formatTtl(PageCompat.cacheTtlHours(this)));

        final AlertDialog dialog = new AlertDialog.Builder(this).setView(view).create();

        rowBabelCache.setOnClickListener(v -> {
            final int[] hours = {6, 12, 24, 48, 72, 168};
            String[] labels = {"6 小时", "12 小时", "24 小时", "48 小时", "72 小时", "7 天"};
            int current = PageCompat.cacheTtlHours(this);
            int checked = 3;
            for (int i = 0; i < hours.length; i++) {
                if (hours[i] == current) {
                    checked = i;
                    break;
                }
            }
            new AlertDialog.Builder(this)
                    .setTitle("Babel 缓存有效期")
                    .setSingleChoiceItems(labels, checked, (d, which) -> {
                        prefs.edit().putInt(PageCompat.KEY_CACHE_TTL_HOURS, hours[which]).apply();
                        tvBabelCache.setText(PageCompat.formatTtl(hours[which]));
                        Utils.toast(this, "缓存有效期已设为 " + PageCompat.formatTtl(hours[which]));
                        d.dismiss();
                    })
                    .setNegativeButton("取消", null)
                    .show();
        });

        rowDebug.setOnClickListener(v -> swDebug.setChecked(!swDebug.isChecked()));
        rowErrorBar.setOnClickListener(v -> swErrorBar.setChecked(!swErrorBar.isChecked()));

        swDebug.setOnCheckedChangeListener((v, checked) -> {
            prefs.edit().putBoolean("debug_mode", checked).apply();
            Utils.toast(this, checked ? "已开启调试模式，重新打开账号后生效" : "已关闭调试模式");
        });
        swErrorBar.setOnCheckedChangeListener((v, checked) -> {
            prefs.edit().putBoolean("error_bar", checked).apply();
            Utils.toast(this, checked ? "已开启报错红条，重新打开账号后生效" : "已关闭报错红条");
        });

        view.findViewById(R.id.rowDiagnostics).setOnClickListener(v -> {
            dialog.dismiss();
            showDiagnostics();
        });
        view.findViewById(R.id.btnCloseSettings).setOnClickListener(v -> dialog.dismiss());

        TextView tvVersion = view.findViewById(R.id.tvVersion);
        try {
            String version = getPackageManager()
                    .getPackageInfo(getPackageName(), 0).versionName;
            tvVersion.setText("TraePlus v" + version);
        } catch (Exception e) {
            tvVersion.setText("TraePlus");
        }

        dialog.show();
    }

    private void showDiagnostics() {
        List<String> logs = WebActivity.recentLogs();
        StringBuilder sb = new StringBuilder();
        sb.append("共 ").append(logs.size()).append(" 条运行日志\n");
        if (logs.isEmpty()) {
            sb.append("\n暂无日志。打开任意账号使用后，这里会记录加载与网络日志。");
        } else {
            sb.append("---- 最近日志 ----\n");
            int from = Math.max(0, logs.size() - 120);
            for (int i = from; i < logs.size(); i++) {
                sb.append(logs.get(i)).append('\n');
            }
        }
        final String text = sb.toString();
        new AlertDialog.Builder(this)
                .setTitle("诊断信息")
                .setMessage(text)
                .setPositiveButton("复制全部", (d, w) -> {
                    ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                    if (cm != null) {
                        cm.setPrimaryClip(android.content.ClipData.newPlainText("TraePlus 诊断", text));
                        Utils.toast(this, "诊断信息已复制");
                    }
                })
                .setNegativeButton("关闭", null)
                .show();
    }

    private void showSoloToken(String token) {
        new AlertDialog.Builder(this)
                .setTitle("SOLO 授权成功")
                .setMessage("已获取 SOLO Token，但未取到网页会话（X-Cloudide-Session），"
                        + "无法直接添加账号。\n\n可复制 Token 备用：\n\n" + token)
                .setPositiveButton("复制 Token", (d, w) -> {
                    ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                    if (cm != null) {
                        cm.setPrimaryClip(android.content.ClipData.newPlainText("SOLO Token", token));
                        Utils.toast(this, "Token 已复制");
                    }
                })
                .setNegativeButton("关闭", null)
                .show();
    }

    private void addAccount(String raw) {
        addAccount(raw, null, null);
    }

    private void addAccount(String raw, String loginDeviceId) {
        addAccount(raw, loginDeviceId, null);
    }

    private void addAccount(String raw, String loginDeviceId, String soloToken) {
        final String session = Utils.extractSession(raw);
        if (session == null) {
            Utils.toast(this, "无法识别 X-Cloudide-Session");
            return;
        }
        if (busy) {
            Utils.toast(this, "正在处理，请稍候");
            return;
        }
        setBusy(true, "正在验证账号…");
        App.get().serial().execute(() -> {
            try {
                String token = ApiClient.getToken(session);
                long uid = ApiClient.uidOf(token);
                Account existing = uid > 0 ? store.findByUid(uid) : store.findBySession(session);
                final boolean isNew = existing == null;
                final Account account = isNew ? new Account() : existing;
                if (isNew) {
                    account.id = UUID.randomUUID().toString();
                    account.createdAt = Utils.nowIso();
                }
                // SOLO 登录时绑定过的设备号要沿用，否则赠送权益/签到会被判成另一台设备。
                if (loginDeviceId != null && loginDeviceId.matches("\\d{16}")
                        && (account.deviceId == null || !account.deviceId.matches("\\d{16}"))) {
                    account.deviceId = loginDeviceId;
                }
                if (account.deviceId == null || !account.deviceId.matches("\\d{16}")) {
                    account.deviceId = store.newDeviceId();
                }
                account.session = session;
                if (soloToken != null && !soloToken.isEmpty()) {
                    account.soloToken = soloToken;
                }
                if (uid > 0) {
                    account.accountUid = uid;
                }
                account.lastError = "";

                try {
                    JSONObject prof = ApiClient.getUserProfile(token, session);
                    String screenName = prof.optString("ScreenName", "");
                    if (!screenName.isEmpty()) {
                        account.screenName = screenName;
                        if (account.name == null || account.name.trim().isEmpty()) {
                            account.name = screenName;
                        }
                    }
                    String masked = prof.optString("NonPlainTextMobile", "");
                    if (!masked.isEmpty()) {
                        account.mobileMasked = masked;
                    }
                    String avatar = prof.optString("AvatarUrl", "");
                    if (!avatar.isEmpty()) {
                        account.avatarUrl = avatar;
                    }
                    if (account.accountUid == 0) {
                        String idStr = prof.optString("UserID", "");
                        if (!idStr.isEmpty()) {
                            try {
                                account.accountUid = Long.parseLong(idStr);
                            } catch (Exception ignored) {
                            }
                        }
                    }
                } catch (Exception e) {
                    if (e instanceof ApiClient.ApiException
                            && ((ApiClient.ApiException) e).status == 401) {
                        throw e;
                    }
                }

                String grantDetail = "";
                try {
                    // 桌面端 SOLO 登录后会自动领取赠送额度，这里补齐同样的流程。
                    ApiClient.WorkBenefit wb = ApiClient.ensureWorkBenefit(token, account.deviceId,
                            account.soloToken);
                    Diag.log("TraePlus", "[添加] " + account.displayName()
                            + " grantable=" + wb.grantable
                            + " granted=" + wb.granted
                            + " justGranted=" + wb.justGranted
                            + " credits=" + wb.credits
                            + " source=" + wb.source
                            + (wb.error.isEmpty() ? "" : " error=" + wb.error));
                    if (wb.justGranted) {
                        grantDetail = wb.credits > 0
                                ? "，已领取登录赠送积分 " + Utils.fmt(wb.credits)
                                : "，已领取登录赠送积分";
                    } else if (!wb.error.isEmpty()) {
                        grantDetail = "，赠送积分未领取：" + wb.error;
                    }
                } catch (Exception ignored) {
                }
                final String grantMsg = grantDetail;

                try {
                    ApiClient.Credits c = ApiClient.getCredits(token, account.deviceId);
                    account.creditsLimit = c.limit;
                    account.creditsUsed = c.used;
                    account.creditsRemaining = c.remaining;
                    account.packs = c.packs;
                } catch (Exception ignored) {
                }

                account.updatedAt = System.currentTimeMillis();
                if (isNew) {
                    store.add(account);
                } else {
                    store.save();
                }
                runOnUiThread(() -> {
                    setBusy(false, null);
                    reload();
                    Utils.toast(this, (isNew ? "已添加：" : "账号已存在，已更新：")
                            + account.displayName() + grantMsg);
                });
            } catch (Exception e) {
                final String msg = e.getMessage() == null ? "未知错误" : e.getMessage();
                runOnUiThread(() -> {
                    setBusy(false, null);
                    if (addDialog != null && addDialog.isShowing() && addStatus != null) {
                        addStatus.setTextColor(ContextCompat.getColor(this, R.color.danger));
                        addStatus.setText("添加失败：" + msg);
                    } else {
                        Utils.toast(this, "添加失败：" + msg);
                    }
                });
            }
        });
    }

    /* -------------------------------------------------------- 批量操作 */

    private void refreshAccounts(List<Account> targets) {
        if (busy) {
            Utils.toast(this, "正在处理，请稍候");
            return;
        }
        final List<Account> list = new ArrayList<>(targets);
        final int total = list.size();
        setBusy(true, "正在刷新 0/" + total + " …");
        App.get().serial().execute(() -> {
            int ok = 0;
            int fail = 0;
            int granted = 0;
            final List<String> grantErrors = new ArrayList<>();
            for (int i = 0; i < total; i++) {
                final Account a = list.get(i);
                final int idx = i + 1;
                runOnUiThread(() -> setBusy(true, "正在刷新 " + idx + "/" + total + " …"));
                try {
                    String token = ApiClient.getToken(a.session);
                    JSONObject prof = ApiClient.getUserProfile(token, a.session);
                    String screenName = prof.optString("ScreenName", "");
                    if (!screenName.isEmpty()) {
                        a.screenName = screenName;
                        if (a.name == null || a.name.trim().isEmpty()) {
                            a.name = screenName;
                        }
                    }
                    String masked = prof.optString("NonPlainTextMobile", "");
                    if (!masked.isEmpty()) {
                        a.mobileMasked = masked;
                    }
                    String avatar = prof.optString("AvatarUrl", "");
                    if (!avatar.isEmpty()) {
                        a.avatarUrl = avatar;
                    }
                    ApiClient.WorkBenefit wb = ApiClient.ensureWorkBenefit(token, a.deviceId,
                            a.soloToken);
                    Diag.log("TraePlus", "[刷新] " + a.displayName()
                            + " uid=" + a.accountUid
                            + " device=" + a.deviceId
                            + " grantable=" + wb.grantable
                            + " granted=" + wb.granted
                            + " eligible=" + wb.eligible
                            + " justGranted=" + wb.justGranted
                            + " credits=" + wb.credits
                            + " source=" + wb.source
                            + (wb.error.isEmpty() ? "" : " error=" + wb.error));
                    if (wb.justGranted) {
                        granted++;
                    } else if (!wb.error.isEmpty()) {
                        grantErrors.add(a.displayName() + ": " + wb.error);
                    } else if (wb.granted) {
                        grantErrors.add(a.displayName() + ": 已领取过");
                    } else {
                        grantErrors.add(a.displayName() + ": 服务端判定不可领取");
                    }
                    ApiClient.Credits c = ApiClient.getCredits(token, a.deviceId);
                    Diag.log("TraePlus", "[刷新] " + a.displayName()
                            + " 额度 limit=" + c.limit + " used=" + c.used
                            + " remaining=" + c.remaining + " packs=" + c.packs);
                    a.creditsLimit = c.limit;
                    a.creditsUsed = c.used;
                    a.creditsRemaining = c.remaining;
                    a.packs = c.packs;
                    a.lastError = "";
                    ok++;
                } catch (Exception e) {
                    a.lastError = e.getMessage() == null ? "刷新失败" : e.getMessage();
                    fail++;
                }
                a.updatedAt = System.currentTimeMillis();
                store.save();
                runOnUiThread(() -> adapter.notifyAccount(a));
            }
            final int fOk = ok;
            final int fFail = fail;
            final int fGranted = granted;
            final List<String> fGrantErrors = new ArrayList<>(grantErrors);
            runOnUiThread(() -> {
                setBusy(false, null);
                reload();
                Utils.toast(this, "刷新完成：成功 " + fOk + "，失败 " + fFail
                        + (fGranted > 0 ? "，领取赠送积分 " + fGranted + " 个账号" : ""));
                if (fGrantErrors.isEmpty()) {
                    return;
                }
                StringBuilder sb = new StringBuilder();
                for (String s : fGrantErrors) {
                    if (sb.length() > 0) {
                        sb.append('\n');
                    }
                    sb.append(s);
                }
                new AlertDialog.Builder(this)
                        .setTitle("赠送积分未领取")
                        .setMessage(sb.toString())
                        .setPositiveButton("复制", (d, w) -> {
                            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                            if (cm != null) {
                                cm.setPrimaryClip(android.content.ClipData.newPlainText("TraePlus 赠送", sb.toString()));
                                Utils.toast(this, "已复制");
                            }
                        })
                        .setNegativeButton("查看诊断", (d, w) -> showDiagnostics())
                        .setNeutralButton("关闭", null)
                        .show();
            });
        });
    }

    private void checkinAccounts(List<Account> targets) {
        if (targets.isEmpty()) {
            return;
        }
        if (busy) {
            Utils.toast(this, "正在处理，请稍候");
            return;
        }
        final List<Account> list = new ArrayList<>(targets);
        final int total = list.size();
        setBusy(true, "正在签到 0/" + total + " …");
        App.get().serial().execute(() -> {
            int ok = 0;
            int fail = 0;
            double gained = 0;
            final StringBuilder failures = new StringBuilder();
            for (int i = 0; i < total; i++) {
                final Account a = list.get(i);
                final int idx = i + 1;
                runOnUiThread(() -> setBusy(true, "正在签到 " + idx + "/" + total + " …"));
                try {
                    String token = ApiClient.getToken(a.session);
                    ApiClient.CheckinResult r = ApiClient.checkin(token, a.deviceId);
                    if (r.deviceId != null && r.deviceId.matches("\\d{16}")) {
                        a.deviceId = r.deviceId;
                    }
                    a.lastCheckinAt = System.currentTimeMillis();
                    if (r.ok) {
                        ok++;
                        gained += r.credits + r.extra;
                        a.lastCheckinDate = Utils.dateToday();
                        a.lastError = "";
                        try {
                            ApiClient.Credits c = ApiClient.getCredits(token, a.deviceId);
                            a.creditsLimit = c.limit;
                            a.creditsUsed = c.used;
                            a.creditsRemaining = c.remaining;
                            a.packs = c.packs;
                        } catch (Exception ignored) {
                        }
                    } else {
                        fail++;
                        if (failures.length() < 120) {
                            failures.append(a.displayName()).append("：").append(r.message).append("；");
                        }
                    }
                } catch (Exception e) {
                    fail++;
                    a.lastError = e.getMessage() == null ? "签到失败" : e.getMessage();
                    if (failures.length() < 120) {
                        failures.append(a.displayName()).append("：").append(a.lastError).append("；");
                    }
                }
                a.updatedAt = System.currentTimeMillis();
                store.save();
                runOnUiThread(() -> adapter.notifyAccount(a));
            }
            final int fOk = ok;
            final int fFail = fail;
            final double fGain = gained;
            final String fMsg = failures.toString();
            runOnUiThread(() -> {
                setBusy(false, null);
                reload();
                String msg = "签到完成：成功 " + fOk + "/" + total + "，获得 " + Utils.fmt(fGain) + " 积分";
                if (fFail > 0 && !fMsg.isEmpty()) {
                    msg += "\n失败：" + fMsg;
                }
                Utils.toast(this, msg);
            });
        });
    }

    private void bindAccounts(List<Account> targets) {
        if (targets.isEmpty()) {
            return;
        }
        if (busy) {
            Utils.toast(this, "正在处理，请稍候");
            return;
        }
        final List<Account> list = new ArrayList<>(targets);
        final int total = list.size();
        setBusy(true, "正在绑定 PC 0/" + total + " …");
        App.get().serial().execute(() -> {
            int ok = 0;
            int testOk = 0;
            int fail = 0;
            for (int i = 0; i < total; i++) {
                final Account a = list.get(i);
                final int idx = i + 1;
                a.pending = "准备绑定…";
                runOnUiThread(() -> {
                    adapter.notifyAccount(a);
                    setBusy(true, "绑定 PC " + idx + "/" + total + " · " + a.displayName());
                });
                try {
                    PcBinder.Outcome out = PcBinder.bind(a, text -> runOnUiThread(() -> {
                        a.pending = text;
                        adapter.notifyAccount(a);
                        setBusy(true, "绑定 " + a.displayName() + "：" + text);
                    }));
                    a.boundCliId = out.cliId;
                    a.boundName = out.name;
                    a.boundDeviceId = out.deviceId;
                    a.boundAt = System.currentTimeMillis();
                    a.boundOnline = false;
                    a.boundTestOk = out.testOk;
                    a.lastError = "";
                    ok++;
                    if (out.testOk) {
                        testOk++;
                    }
                } catch (Exception e) {
                    fail++;
                    a.lastError = "绑定失败：" + (e.getMessage() == null ? "未知错误" : e.getMessage());
                    a.boundOnline = false;
                }
                a.pending = "";
                a.updatedAt = System.currentTimeMillis();
                store.save();
                runOnUiThread(() -> adapter.notifyAccount(a));
            }
            final int fOk = ok;
            final int fTest = testOk;
            final int fFail = fail;
            runOnUiThread(() -> {
                setBusy(false, null);
                reload();
                Utils.toast(this, "绑定完成：成功 " + fOk + "/" + total
                        + "，自测通过 " + fTest + "，失败 " + fFail);
            });
        });
    }

    private void confirmDelete(List<Account> targets) {
        if (targets.isEmpty()) {
            return;
        }
        if (busy) {
            Utils.toast(this, "正在处理，请稍候");
            return;
        }
        String msg = targets.size() == 1
                ? "确定删除账号「" + targets.get(0).displayName() + "」？"
                : "确定删除选中的 " + targets.size() + " 个账号？";
        new AlertDialog.Builder(this)
                .setTitle("删除账号")
                .setMessage(msg)
                .setPositiveButton("删除", (d, w) -> {
                    List<String> ids = new ArrayList<>();
                    for (Account a : targets) {
                        ids.add(a.id);
                    }
                    store.remove(ids);
                    adapter.clearSelection();
                    reload();
                    Utils.toast(this, "已删除 " + ids.size() + " 个账号");
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /* -------------------------------------------------------- 导入导出 */

    private void exportTo(Uri uri) {
        try {
            List<Account> list = store.all();
            JSONObject root = new JSONObject();
            root.put("app", "TraePlus");
            root.put("version", 1);
            root.put("exportedAt", Utils.nowIso());
            JSONArray arr = new JSONArray();
            for (Account a : list) {
                arr.put(a.toJson());
            }
            root.put("accounts", arr);
            try (OutputStream os = getContentResolver().openOutputStream(uri)) {
                if (os == null) {
                    throw new Exception("无法写入文件");
                }
                os.write(root.toString(2).getBytes(StandardCharsets.UTF_8));
            }
            Utils.toast(this, "已导出 " + list.size() + " 个账号");
        } catch (Exception e) {
            Utils.toast(this, "导出失败：" + e.getMessage());
        }
    }

    private void importFrom(Uri uri) {
        if (busy) {
            Utils.toast(this, "正在处理，请稍候");
            return;
        }
        setBusy(true, "正在导入账号…");
        App.get().serial().execute(() -> {
            int added = 0;
            int updated = 0;
            List<Account> imported = new ArrayList<>();
            try {
                StringBuilder sb = new StringBuilder();
                try (InputStream in = getContentResolver().openInputStream(uri)) {
                    if (in == null) {
                        throw new Exception("无法读取文件");
                    }
                    BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
                    char[] buf = new char[8192];
                    int n;
                    int total = 0;
                    while ((n = reader.read(buf)) > 0) {
                        total += n;
                        if (total > 10 * 1024 * 1024) {
                            throw new Exception("文件过大");
                        }
                        sb.append(buf, 0, n);
                    }
                }
                String text = sb.toString().trim();
                JSONArray arr;
                if (text.startsWith("[")) {
                    arr = new JSONArray(text);
                } else {
                    JSONObject root = new JSONObject(text);
                    arr = root.optJSONArray("accounts");
                    if (arr == null) {
                        arr = root.optJSONArray("data");
                    }
                }
                if (arr == null) {
                    throw new Exception("JSON 中没有账号数据");
                }
                for (int i = 0; i < arr.length(); i++) {
                    Account a = Account.fromJson(arr.optJSONObject(i));
                    if (a == null) {
                        continue;
                    }
                    if (a.id == null || a.id.isEmpty()) {
                        a.id = UUID.randomUUID().toString();
                    }
                    if (a.deviceId == null || !a.deviceId.matches("\\d{16}")) {
                        a.deviceId = Utils.randomDeviceId();
                    }
                    Account existing = a.accountUid > 0 ? store.findByUid(a.accountUid) : null;
                    if (existing == null) {
                        existing = store.findBySession(a.session);
                    }
                    if (existing != null) {
                        existing.session = a.session;
                        if (a.refreshToken != null && !a.refreshToken.isEmpty()) {
                            existing.refreshToken = a.refreshToken;
                        }
                        if (a.name != null && !a.name.trim().isEmpty()) {
                            existing.name = a.name;
                        }
                        updated++;
                        imported.add(existing);
                    } else {
                        if (a.createdAt == null) {
                            a.createdAt = Utils.nowIso();
                        }
                        store.add(a);
                        added++;
                        imported.add(a);
                    }
                }
                store.save();
                store.ensureUniqueDeviceIds();
                final int fAdded = added;
                final int fUpdated = updated;
                final List<Account> fImported = imported;
                runOnUiThread(() -> {
                    setBusy(false, null);
                    reload();
                    Utils.toast(this, "导入完成：新增 " + fAdded + "，更新 " + fUpdated);
                    if (!fImported.isEmpty()) {
                        refreshAccounts(fImported);
                    }
                });
            } catch (Exception e) {
                final String msg = e.getMessage() == null ? "未知错误" : e.getMessage();
                runOnUiThread(() -> {
                    setBusy(false, null);
                    Utils.toast(this, "导入失败：" + msg);
                });
            }
        });
    }
}
