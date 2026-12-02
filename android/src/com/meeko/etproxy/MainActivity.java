package com.meeko.etproxy;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.PowerManager;
import android.text.InputType;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.List;

/** 主界面：网络组列表 + 运行控制 + 全局设置 + 日志。 */
public class MainActivity extends Activity {

    private ScrollView scroll;
    private LinearLayout root;
    private LinearLayout groupBox, logBox;
    private TextView tvStatus, tvAddr, tvOnline, tvLog, tvEmpty;
    private Button btnForward;
    private android.widget.ScrollView logScroll;
    private Button btnToggle;
    private EditText etPort, etUpdateProxy;
    private TextView tvVer, tvUpdateMsg;
    private Button btnCheck;
    private UpdateManager.Info pendingUpdate;
    private final java.util.List<TextView> mirrorChips = new java.util.ArrayList<>();
    private final Handler handler = new Handler();
    private String lastGroupSignature = "";
    private boolean logExpanded = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(build());
        requestNotificationPermission();
        handler.post(refresh);
        autoResume();
        autoCheckUpdate();
    }

    private void autoResume() {
        if (!Profiles.lastRunning(this) || !Profiles.autoStart(this)) return;
        if (Profiles.enabled(this).isEmpty()) return;
        if (!ProxyService.isRunning()) ServiceStarter.start(this);
    }

    private View build() {
        scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setClipToPadding(false);
        root = Ui.column(this);
        root.setPadding(Ui.dp(this, 16), Ui.dp(this, 14) + statusBarHeight(), Ui.dp(this, 16), Ui.dp(this, 28));
        scroll.addView(root);

        // 顶部渐变头
        LinearLayout head = Ui.column(this);
        head.setBackground(Ui.bg(this, R.drawable.header));
        head.setPadding(Ui.dp(this, 18), Ui.dp(this, 18), Ui.dp(this, 18), Ui.dp(this, 18));
        head.addView(Ui.text(this, "EasyTier面板", 22, Color.WHITE, true));
        TextView sub = Ui.text(this, "EasyTier 组网 · 动态端口转发", 12, 0xCCFFFFFF, false);
        sub.setPadding(0, Ui.dp(this, 4), 0, 0);
        head.addView(sub);

        LinearLayout chips = Ui.row(this);
        chips.setPadding(0, Ui.dp(this, 14), 0, 0);
        tvOnline = Ui.chip(this, "0 组配置", Color.WHITE);
        tvOnline.setBackground(Ui.bg(this, R.drawable.chip_glass));
        tvAddr = Ui.chip(this, "192.168.2.100:8666", Color.WHITE);
        tvAddr.setBackground(Ui.bg(this, R.drawable.chip_glass));
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.rightMargin = Ui.dp(this, 8);
        chips.addView(tvOnline, clp);
        chips.addView(tvAddr);
        head.addView(chips);

        tvStatus = Ui.text(this, "已停止", 13, 0xFFFFFFFF, false);
        tvStatus.setPadding(0, Ui.dp(this, 12), 0, 0);
        head.addView(tvStatus);
        root.addView(head);

        LinearLayout btnRow = Ui.row(this);
        btnToggle = Ui.primary(this, "启动 EasyTier");
        btnForward = Ui.ghost(this, "启动转发");
        btnForward.setTextSize(13);
        LinearLayout.LayoutParams b1 = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        b1.rightMargin = Ui.dp(this, 10);
        btnRow.addView(btnToggle, b1);
        btnRow.addView(btnForward, new LinearLayout.LayoutParams(
                Ui.dp(this, 96), ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.topMargin = Ui.dp(this, 14);
        root.addView(btnRow, blp);
        btnToggle.setOnClickListener(v -> toggleKernel());
        btnForward.setOnClickListener(v -> toggleForward());

        // 网络组
        root.addView(Ui.sectionTitle(this, "网络组"));
        LinearLayout groupCard = Ui.card(this);
        groupBox = Ui.column(this);
        tvEmpty = Ui.sub(this, "还没有网络组，先添加一组：名称 + 网络名称 + 网络密钥 + 初始节点。");
        tvEmpty.setPadding(0, Ui.dp(this, 4), 0, Ui.dp(this, 4));
        groupBox.addView(tvEmpty);
        groupCard.addView(groupBox);

        Button btnAdd = Ui.ghost(this, "＋ 添加网络组");
        btnAdd.setTextColor(Ui.color(this, R.color.primary));
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        alp.topMargin = Ui.dp(this, 10);
        btnAdd.setOnClickListener(v -> startActivity(new Intent(this, ProfileActivity.class)));
        groupCard.addView(btnAdd, alp);
        root.addView(groupCard);

        // 转发设置
        root.addView(Ui.sectionTitle(this, "转发设置"));
        LinearLayout setCard = Ui.card(this);

        etPort = Ui.input(this, "8666");
        etPort.setInputType(InputType.TYPE_CLASS_NUMBER);
        etPort.setText(String.valueOf(Profiles.ctrlPort(this)));
        etPort.setOnFocusChangeListener((v, has) -> {
            if (!has) savePort();
        });
        setCard.addView(Ui.field(this, "控制端口（局域网电脑访问用这个端口）", etPort));
        TextView portHint = Ui.sub(this, "浏览器禁止 6665-6669 等端口，建议 8666 / 8660 / 8080");
        portHint.setPadding(0, Ui.dp(this, 6), 0, 0);
        setCard.addView(portHint);

        setCard.addView(Ui.divider(this));
        setCard.addView(Ui.switchRow(this, "开机自动运行", "开机或应用更新后自动恢复转发",
                Profiles.autoStart(this), (b, checked) -> Profiles.setAutoStart(this, checked)));
        setCard.addView(Ui.switchRow(this, "后台保活 / 断线重连", "内核掉线自动重启，被清理后定时拉回",
                Profiles.keepAlive(this), (b, checked) -> {
                    Profiles.setKeepAlive(this, checked);
                    if (checked) {
                        KeepAliveJob.schedule(this);
                        KeepAliveReceiver.schedule(this, 60_000);
                    } else {
                        KeepAliveJob.cancel(this);
                        KeepAliveReceiver.cancel(this);
                    }
                }));

        LinearLayout battRow = Ui.row(this);
        battRow.setPadding(0, Ui.dp(this, 10), 0, 0);
        Button batt = Ui.ghost(this, batteryOptimized() ? "后台白名单已开启 ✓" : "关闭电池优化（更稳）");
        batt.setEnabled(!batteryOptimized());
        batt.setOnClickListener(v -> askBattery());
        battRow.addView(batt, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        setCard.addView(battRow);
        root.addView(setCard);

        // 版本更新（OTA）
        root.addView(Ui.sectionTitle(this, "版本更新"));
        LinearLayout upCard = Ui.card(this);
        tvVer = Ui.title(this, "当前版本 " + UpdateManager.currentVersion(this));
        upCard.addView(tvVer);
        tvUpdateMsg = Ui.sub(this, "直连 GitHub 检查更新；公司/家里网络不通时，填一个代理就能升");
        tvUpdateMsg.setPadding(0, Ui.dp(this, 4), 0, 0);
        upCard.addView(tvUpdateMsg);

        etUpdateProxy = Ui.input(this, "http://192.168.1.2:7890 或 socks5://192.168.1.2:1080");
        etUpdateProxy.setText(UpdateManager.proxySetting(this));
        etUpdateProxy.setOnFocusChangeListener((v, has) -> {
            if (!has) UpdateManager.setProxySetting(this, etUpdateProxy.getText().toString());
        });
        LinearLayout proxyField = Ui.field(this, "更新代理（留空则直连）", etUpdateProxy);
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        plp.topMargin = Ui.dp(this, 10);
        upCard.addView(proxyField, plp);

        // 更新源：自动 / 直连 / 各加速站，点一下切换
        LinearLayout srcRow = Ui.row(this);
        srcRow.setPadding(0, Ui.dp(this, 10), 0, 0);
        srcRow.addView(Ui.text(this, "更新源", 12, Ui.color(this, R.color.sub), false));
        android.widget.HorizontalScrollView hsv = new android.widget.HorizontalScrollView(this);
        hsv.setHorizontalScrollBarEnabled(false);
        LinearLayout srcChips = Ui.row(this);
        srcChips.setPadding(Ui.dp(this, 8), 0, 0, 0);
        for (int i = 0; i < UpdateManager.MIRROR_NAMES.length; i++) {
            final int idx = i;
            TextView t = Ui.chip(this, UpdateManager.MIRROR_NAMES[i], Ui.color(this, R.color.sub));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.rightMargin = Ui.dp(this, 6);
            t.setLayoutParams(lp);
            t.setOnClickListener(v -> {
                UpdateManager.setMirrorIndex(this, idx);
                styleMirrorChips();
                tvUpdateMsg.setText("更新源：" + UpdateManager.MIRROR_NAMES[idx]
                        + (idx == 0 ? "（直连→gh-proxy→ghfast→ghproxy.net）" : ""));
            });
            mirrorChips.add(t);
            srcChips.addView(t);
        }
        hsv.addView(srcChips);
        srcRow.addView(hsv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        upCard.addView(srcRow);
        styleMirrorChips();

        btnCheck = Ui.primary(this, "检查更新");
        btnCheck.setTextSize(14);
        LinearLayout.LayoutParams clp2 = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp2.topMargin = Ui.dp(this, 10);
        upCard.addView(btnCheck, clp2);
        btnCheck.setOnClickListener(v -> {
            if (pendingUpdate != null) doDownload(pendingUpdate);
            else checkUpdate(false);
        });

        upCard.addView(Ui.divider(this));
        upCard.addView(Ui.switchRow(this, "启动时自动检查", "每 6 小时最多查一次",
                UpdateManager.autoCheck(this), (b, checked) -> UpdateManager.setAutoCheck(this, checked)));
        root.addView(upCard);

        // 日志
        root.addView(Ui.sectionTitle(this, "运行日志"));
        LinearLayout logCard = Ui.card(this);
        LinearLayout logHead = Ui.row(this);
        logHead.addView(Ui.title(this, "内核与转发日志"),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView toggle = Ui.text(this, "最近 6 行", 12, Ui.color(this, R.color.primary), false);
        toggle.setPadding(Ui.dp(this, 8), Ui.dp(this, 4), Ui.dp(this, 8), Ui.dp(this, 4));
        toggle.setOnClickListener(v -> {
            logExpanded = !logExpanded;
            toggle.setText(logExpanded ? "收起" : "最近 6 行");
            android.view.ViewGroup.LayoutParams lp = logScroll.getLayoutParams();
            lp.height = Ui.dp(this, logExpanded ? 300 : 96);
            logScroll.setLayoutParams(lp);
            refreshStatus();
        });
        logHead.addView(toggle);
        TextView clear = Ui.text(this, "清空", 12, Ui.color(this, R.color.sub), false);
        clear.setPadding(Ui.dp(this, 8), Ui.dp(this, 4), Ui.dp(this, 8), Ui.dp(this, 4));
        clear.setOnClickListener(v -> ProxyService.clearLogs());
        logHead.addView(clear);
        logCard.addView(logHead);

        logBox = Ui.column(this);
        logBox.setPadding(0, Ui.dp(this, 10), 0, 0);
        tvLog = Ui.text(this, "", 11, Ui.color(this, R.color.logtext), false);
        tvLog.setTypeface(Typeface.MONOSPACE);
        tvLog.setPadding(Ui.dp(this, 12), Ui.dp(this, 8), Ui.dp(this, 12), Ui.dp(this, 8));
        tvLog.setTextIsSelectable(true);
        logScroll = new android.widget.ScrollView(this);
        logScroll.setBackground(Ui.bg(this, R.drawable.logbg));
        logScroll.setVerticalScrollBarEnabled(false);
        LinearLayout.LayoutParams lslp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 96));
        lslp.topMargin = 0;
        logScroll.addView(tvLog);
        logBox.addView(logScroll, lslp);
        logCard.addView(logBox);

        LinearLayout copyRow = Ui.row(this);
        copyRow.setPadding(0, Ui.dp(this, 8), 0, 0);
        Button copyLog = Ui.ghost(this, "复制日志");
        Button copyDiag = Ui.ghost(this, "复制诊断");
        LinearLayout.LayoutParams cr1 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        cr1.rightMargin = Ui.dp(this, 8);
        copyRow.addView(copyLog, cr1);
        copyRow.addView(copyDiag, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        copyLog.setOnClickListener(v -> {
            copyToClipboard("meeko-log", logText());
            Ui.toast(this, "日志已复制");
        });
        copyDiag.setOnClickListener(v -> {
            copyToClipboard("meeko-diag", ProxyService.diagnostics(this));
            Ui.toast(this, "诊断信息已复制");
        });
        logCard.addView(copyRow);
        root.addView(logCard);

        TextView tip = Ui.sub(this, "用法：手机连 WiFi 后，局域网电脑访问\n"
                + "http://手机IP:控制端口/目标IP:端口\n"
                + "例：http://192.168.2.100:8666/192.168.3.3:80\n"
                + "也可把手机当 HTTP 代理（代理地址填 手机IP:控制端口），支持 HTTPS。");
        tip.setPadding(Ui.dp(this, 6), Ui.dp(this, 16), Ui.dp(this, 6), 0);
        root.addView(tip);

        return scroll;
    }

    private void toggleKernel() {
        if (ProxyService.isRunning()) {
            ServiceStarter.stop(this);
            return;
        }
        List<Profile> enabled = Profiles.enabled(this);
        if (enabled.isEmpty()) {
            Ui.toast(this, "先添加并启用至少一组网络");
            startActivity(new Intent(this, ProfileActivity.class));
            return;
        }
        savePort();
        ServiceStarter.start(this, true);
    }

    private void toggleForward() {
        if (!ProxyService.isRunning()) {
            Ui.toast(this, "先启动 EasyTier，再开转发");
            return;
        }
        if (ProxyService.isForwardOn()) {
            ServiceStarter.stopForward(this);
        } else {
            savePort();
            ServiceStarter.startForward(this);
        }
    }

    private void savePort() {
        try {
            int p = Integer.parseInt(etPort.getText().toString().trim());
            if (p > 0 && p <= 65535) {
                if (Profiles.ctrlPort(this) != p) {
                    Profiles.setCtrlPort(this, p);
                    if (ProxyService.isRunning()) ServiceStarter.restart(this);
                }
            } else {
                etPort.setText(String.valueOf(Profiles.ctrlPort(this)));
            }
        } catch (Exception e) {
            etPort.setText(String.valueOf(Profiles.ctrlPort(this)));
        }
    }

    private final Runnable refresh = new Runnable() {
        @Override
        public void run() {
            refreshStatus();
            refreshGroups();
            handler.postDelayed(this, 1000);
        }
    };

    private void refreshStatus() {
        boolean run = ProxyService.isRunning();
        boolean fwd = ProxyService.isForwardOn();
        tvStatus.setText(ProxyService.statusText());
        tvAddr.setText(ProxyService.lanIpText() + ":" + Profiles.ctrlPort(this));
        tvOnline.setText(ProxyService.states().size() + " 组配置");
        btnToggle.setText(run ? "停止 EasyTier" : "启动 EasyTier");
        if (run) {
            btnToggle.setBackground(Ui.bg(this, R.drawable.btn_danger));
            btnToggle.setTextColor(Ui.color(this, R.color.bad));
        } else {
            btnToggle.setBackground(Ui.bg(this, R.drawable.btn_primary));
            btnToggle.setTextColor(Color.WHITE);
        }
        btnForward.setText(fwd ? "停止转发" : "启动转发");
        btnForward.setEnabled(run);
        btnForward.setAlpha(run ? 1f : 0.45f);
        if (fwd) btnForward.setTextColor(Ui.color(this, R.color.primary));
        else btnForward.setTextColor(Ui.color(this, R.color.sub));

        StringBuilder sb = new StringBuilder();
        java.util.List<String> all = ProxyService.logs();
        int from = logExpanded ? Math.max(0, all.size() - 200) : Math.max(0, all.size() - 6);
        for (int i = from; i < all.size(); i++) sb.append(all.get(i)).append('\n');
        if (!sb.toString().equals(tvLog.getText().toString())) {
            tvLog.setText(sb.toString());
            logScroll.post(() -> logScroll.fullScroll(android.view.View.FOCUS_DOWN));
        }
    }

    private void refreshGroups() {
        List<Profile> list = Profiles.load(this);
        StringBuilder sig = new StringBuilder();
        for (Profile p : list) sig.append(p.id).append(p.title()).append(p.enabled).append(p.networkName);
        for (ProxyService.NetState s : ProxyService.states()) sig.append(s.id).append(s.alive).append(s.virtualIp);
        if (sig.toString().equals(lastGroupSignature)) return;
        lastGroupSignature = sig.toString();

        groupBox.removeAllViews();
        tvEmpty.setVisibility(list.isEmpty() ? View.VISIBLE : View.GONE);
        groupBox.addView(tvEmpty);
        int i = 0;
        for (final Profile p : list) {
            if (i > 0) groupBox.addView(Ui.divider(this));
            groupBox.addView(groupRow(p));
            i++;
        }
    }

    private View groupRow(final Profile p) {
        ProxyService.NetState st = null;
        for (ProxyService.NetState s : ProxyService.states()) if (s.id == p.id) st = s;

        LinearLayout top = Ui.row(this);
        top.setPadding(0, Ui.dp(this, 6), 0, Ui.dp(this, 6));

        View dot = new View(this);
        dot.setBackground(Ui.bg(this, st != null && st.alive ? R.drawable.dot_on : R.drawable.dot_off));
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(Ui.dp(this, 10), Ui.dp(this, 10));
        dlp.rightMargin = Ui.dp(this, 10);
        top.addView(dot, dlp);

        LinearLayout names = Ui.column(this);
        names.addView(Ui.text(this, p.title(), 15, Ui.color(this, R.color.text), true));
        TextView meta = Ui.sub(this, "网络: " + (p.networkName.isEmpty() ? "—" : p.networkName)
                + (st != null && !st.virtualIp.isEmpty() ? " · IP " + st.virtualIp : "")
                + (st != null && st.peers > 0 ? " · " + st.peers + " 节点" : "")
                + (st != null && st.restarts > 0 ? " · 重连 " + st.restarts + " 次" : ""));
        meta.setPadding(0, Ui.dp(this, 2), 0, 0);
        names.addView(meta);
        top.addView(names, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        android.widget.Switch sw = new android.widget.Switch(this);
        sw.setChecked(p.enabled);
        sw.setOnCheckedChangeListener((b, checked) -> {
            Profile np = p.copy();
            np.enabled = checked;
            Profiles.upsert(this, np);
            lastGroupSignature = "";
            if (ProxyService.isRunning()) ServiceStarter.restart(this);
        });
        top.addView(sw);

        top.setOnClickListener(v -> {
            Intent i = new Intent(this, ProfileActivity.class);
            i.putExtra("id", p.id);
            startActivity(i);
        });
        top.setOnLongClickListener(v -> {
            new android.app.AlertDialog.Builder(this)
                    .setTitle("删除网络组")
                    .setMessage("确定删除「" + p.title() + "」？")
                    .setNegativeButton("取消", null)
                    .setPositiveButton("删除", (d, w) -> {
                        Profiles.remove(this, p.id);
                        lastGroupSignature = "";
                        if (ProxyService.isRunning()) ServiceStarter.restart(this);
                    })
                    .show();
            return true;
        });
        return top;
    }

    private boolean batteryOptimized() {
        try {
            PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
            return pm == null || pm.isIgnoringBatteryOptimizations(getPackageName());
        } catch (Exception e) {
            return true;
        }
    }

    private void askBattery() {
        try {
            Intent i = new Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
            i.setData(Uri.parse("package:" + getPackageName()));
            startActivity(i);
        } catch (Exception e) {
            try {
                startActivity(new Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
            } catch (Exception ignored) {
                Ui.toast(this, "请在系统设置里允许后台运行");
            }
        }
    }

    private void styleMirrorChips() {
        int sel = UpdateManager.mirrorIndex(this);
        for (int i = 0; i < mirrorChips.size(); i++) {
            TextView t = mirrorChips.get(i);
            if (i == sel) {
                t.setBackground(Ui.bg(this, R.drawable.chip));
                t.setTextColor(Ui.color(this, R.color.primary));
            } else {
                t.setBackground(Ui.bg(this, R.drawable.btn_ghost));
                t.setTextColor(Ui.color(this, R.color.sub));
            }
        }
    }

    private void autoCheckUpdate() {
        if (!UpdateManager.autoCheck(this)) return;
        long last = UpdateManager.sp(this).getLong(UpdateManager.KEY_LAST_CHECK, 0);
        if (System.currentTimeMillis() - last < 6L * 3600_000L) return;
        tvUpdateMsg.setText("正在检查新版本…");
        checkUpdate(true);
    }

    private void checkUpdate(boolean silent) {
        btnCheck.setEnabled(false);
        btnCheck.setText("检查中…");
        UpdateManager.check(this, (info, err) -> {
            btnCheck.setEnabled(true);
            if (err != null) {
                btnCheck.setText(pendingUpdate != null ? "下载并安装 " + pendingUpdate.version : "检查更新");
                tvUpdateMsg.setText("检查失败：" + err);
                if (!silent) Ui.toast(this, "检查失败，可填代理后重试");
                return;
            }
            if (info == null) {
                pendingUpdate = null;
                btnCheck.setText("检查更新");
                tvUpdateMsg.setText("已是最新版本（" + UpdateManager.currentVersion(this) + "）");
                if (!silent) Ui.toast(this, "已是最新版本");
                return;
            }
            pendingUpdate = info;
            tvUpdateMsg.setText("发现新版本 " + info.version + "，点下面按钮下载安装");
            btnCheck.setText("下载并安装 " + info.version);
            showUpdateDialog(info);
        });
    }

    private void showUpdateDialog(UpdateManager.Info info) {
        String notes = info.notes == null ? "" : info.notes.trim();
        if (notes.length() > 1200) notes = notes.substring(0, 1200) + "…";
        new android.app.AlertDialog.Builder(this)
                .setTitle("新版本 " + info.version)
                .setMessage(notes.isEmpty() ? "有新版本可以更新。" : notes)
                .setNegativeButton("以后再说", null)
                .setPositiveButton("下载并安装", (d, w) -> doDownload(info))
                .show();
    }

    private void doDownload(UpdateManager.Info info) {
        btnCheck.setEnabled(false);
        btnCheck.setText("准备下载…");
        tvUpdateMsg.setText("正在下载 " + info.version + "，请保持前台…");
        new Thread(() -> {
            try {
                java.io.File f = UpdateManager.download(this, info, (done, total) -> {
                    if (total <= 0) return;
                    handler.post(() -> btnCheck.setText("下载中 " + (done * 100 / total) + "%"));
                });
                handler.post(() -> {
                    btnCheck.setEnabled(true);
                    btnCheck.setText("下载并安装 " + info.version);
                    tvUpdateMsg.setText("下载完成，正在拉起安装器");
                    UpdateManager.install(this, f);
                });
            } catch (Exception e) {
                handler.post(() -> {
                    btnCheck.setEnabled(true);
                    btnCheck.setText("下载并安装 " + info.version);
                    tvUpdateMsg.setText("下载失败：" + e.getMessage());
                    Ui.toast(this, "下载失败，换个代理再试");
                });
            }
        }, "ota-download").start();
    }

    private String logText() {
        StringBuilder sb = new StringBuilder();
        for (String line : ProxyService.logs()) sb.append(line).append('\n');
        return sb.toString();
    }

    private void copyToClipboard(String label, String text) {
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            cm.setPrimaryClip(ClipData.newPlainText(label, text));
        } catch (Exception e) {
            Ui.toast(this, "复制失败: " + e.getMessage());
        }
    }

    private int statusBarHeight() {
        int id = getResources().getIdentifier("status_bar_height", "dimen", "android");
        return id > 0 ? getResources().getDimensionPixelSize(id) : Ui.dp(this, 24);
    }

    private void requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 100);
        }
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        super.onDestroy();
    }
}
