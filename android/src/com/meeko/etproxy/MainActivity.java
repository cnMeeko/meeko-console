package com.meeko.etproxy;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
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
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** 主界面：底部三个页签（EasyTier / 转发设置 / 我的）。 */
public class MainActivity extends Activity {

    private LinearLayout rootEasy, rootSet, rootMine;
    private ScrollView scEasy, scSet, scMine;
    private LinearLayout groupBox, logBox, navBar, peerBox, fwdBox;
    private FrameLayout overlay;
    private String lastPeerSig = "";
    private TextView tvStatus, tvAddr, tvOnline, tvLog, tvEmpty;
    private Button btnToggle, btnForward, btnCheck, btnVpn;
    private EditText etPort;
    private TextView tvVer, tvUpdateMsg;
    private android.widget.ScrollView logScroll;
    private UpdateManager.Info pendingUpdate;
    private final Handler handler = new Handler();
    private final Set<Long> expandedGroups = new HashSet<>();
    private final java.util.List<TextView> navItems = new java.util.ArrayList<>();
    private String lastGroupSignature = "";
    private boolean logExpanded = false;
    private boolean checking = false;
    private int tab = 0;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(build());
        // 不再提供手填代理，固定走「自动多源」
        UpdateManager.setMirrorIndex(this, 0);
        UpdateManager.setProxySetting(this, "");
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

    // ---------------- 界面搭建 ----------------

    private View build() {
        LinearLayout wrap = Ui.column(this);
        wrap.setBackgroundColor(0xFFF3F4F7);

        FrameLayout host = new FrameLayout(this);
        scEasy = page(rootEasy = Ui.column(this));
        scSet = page(rootSet = Ui.column(this));
        scMine = page(rootMine = Ui.column(this));
        host.addView(scEasy, new FrameLayout.LayoutParams(-1, -1));
        host.addView(scSet, new FrameLayout.LayoutParams(-1, -1));
        host.addView(scMine, new FrameLayout.LayoutParams(-1, -1));
        wrap.addView(host, new LinearLayout.LayoutParams(-1, 0, 1f));

        View line = new View(this);
        line.setBackgroundColor(0xFFE5E7EB);
        wrap.addView(line, new LinearLayout.LayoutParams(-1, Ui.dp(this, 1)));

        navBar = Ui.row(this);
        navBar.setBackgroundColor(Color.WHITE);
        navBar.setGravity(Gravity.CENTER_VERTICAL);
        navBar.setPadding(0, Ui.dp(this, 4), 0, Ui.dp(this, 4));
        String[] names = {"EasyTier", "转发设置", "我的"};
        for (int i = 0; i < names.length; i++) {
            final int idx = i;
            TextView t = Ui.text(this, names[i], 14, Ui.color(this, R.color.sub), false);
            t.setGravity(Gravity.CENTER);
            t.setPadding(0, Ui.dp(this, 12), 0, Ui.dp(this, 12));
            t.setOnClickListener(v -> showTab(idx));
            navItems.add(t);
            navBar.addView(t, new LinearLayout.LayoutParams(0, -2, 1f));
        }
        wrap.addView(navBar, new LinearLayout.LayoutParams(-1, -2));

        buildEasyPage();
        buildSetPage();
        buildMinePage();
        showTab(0);
        return wrap;
    }

    private ScrollView page(LinearLayout content) {
        ScrollView sv = new ScrollView(this);
        sv.setFillViewport(true);
        sv.setClipToPadding(false);
        content.setPadding(Ui.dp(this, 14), Ui.dp(this, 12), Ui.dp(this, 14), Ui.dp(this, 24));
        sv.addView(content);
        return sv;
    }

    private void showTab(int idx) {
        tab = idx;
        scEasy.setVisibility(idx == 0 ? View.VISIBLE : View.GONE);
        scSet.setVisibility(idx == 1 ? View.VISIBLE : View.GONE);
        scMine.setVisibility(idx == 2 ? View.VISIBLE : View.GONE);
        for (int i = 0; i < navItems.size(); i++) {
            TextView t = navItems.get(i);
            boolean on = i == idx;
            t.setTextColor(Ui.color(this, on ? R.color.primary : R.color.sub));
            t.setTypeface(on ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        }
    }

    private void buildEasyPage() {
        // 顶部面板：尽量紧凑，启动按钮放右侧
        LinearLayout head = Ui.row(this);
        head.setBackground(Ui.bg(this, R.drawable.header));
        head.setPadding(Ui.dp(this, 14), Ui.dp(this, 12), Ui.dp(this, 12), Ui.dp(this, 12));

        LinearLayout left = Ui.column(this);
        left.addView(Ui.text(this, "EasyTier", 17, Color.WHITE, true));
        tvStatus = Ui.text(this, "已停止", 11, 0xEEFFFFFF, false);
        tvStatus.setPadding(0, Ui.dp(this, 3), 0, 0);
        left.addView(tvStatus);
        tvAddr = Ui.text(this, "192.168.0.199:8666", 11, 0x99FFFFFF, false);
        tvAddr.setPadding(0, Ui.dp(this, 2), 0, 0);
        left.addView(tvAddr);
        tvOnline = Ui.text(this, "0 组配置", 11, 0x99FFFFFF, false);
        tvOnline.setPadding(0, Ui.dp(this, 1), 0, 0);
        left.addView(tvOnline);
        head.addView(left, new LinearLayout.LayoutParams(0, -2, 1f));

        LinearLayout right = Ui.column(this);
        btnToggle = Ui.primary(this, "启动");
        btnToggle.setTextSize(13);
        right.addView(btnToggle, new LinearLayout.LayoutParams(Ui.dp(this, 104), -2));
        btnForward = Ui.ghost(this, "启动转发");
        btnForward.setTextSize(11);
        LinearLayout.LayoutParams fpl = new LinearLayout.LayoutParams(Ui.dp(this, 104), -2);
        fpl.topMargin = Ui.dp(this, 6);
        right.addView(btnForward, fpl);
        btnVpn = Ui.ghost(this, "开 VPN");
        btnVpn.setTextSize(11);
        LinearLayout.LayoutParams vpl = new LinearLayout.LayoutParams(Ui.dp(this, 104), -2);
        vpl.topMargin = Ui.dp(this, 6);
        right.addView(btnVpn, vpl);
        head.addView(right);
        btnToggle.setOnClickListener(v -> toggleKernel());
        btnForward.setOnClickListener(v -> toggleForward());
        btnVpn.setOnClickListener(v -> toggleVpn());
        rootEasy.addView(head);

        // 网络组（标题右侧就是添加入口）
        rootEasy.addView(Ui.sectionTitleWithAction(this, "网络组", "＋ 添加",
                v -> startActivity(new Intent(this, ProfileActivity.class))));
        LinearLayout groupCard = Ui.card(this);
        groupBox = Ui.column(this);
        tvEmpty = Ui.sub(this, "还没有网络组，点右上角「＋ 添加」新建：名称 + 网络名称 + 网络密钥 + 初始节点。");
        groupBox.addView(tvEmpty);
        groupCard.addView(groupBox);
        rootEasy.addView(groupCard);
        // 节点信息（来自内核，含其他客户端）
        rootEasy.addView(Ui.sectionTitle(this, "节点信息"));
        LinearLayout peerCard = Ui.card(this);
        peerBox = Ui.column(this);
        peerCard.addView(peerBox);
        rootEasy.addView(peerCard);



    }

    private void buildSetPage() {
        rootSet.addView(Ui.sectionTitle(this, "转发设置"));
        LinearLayout setCard = Ui.card(this);

        etPort = Ui.input(this, "8666");
        etPort.setInputType(InputType.TYPE_CLASS_NUMBER);
        etPort.setText(String.valueOf(Profiles.ctrlPort(this)));
        etPort.setOnFocusChangeListener((v, has) -> {
            if (!has) savePort();
        });
        setCard.addView(Ui.text(this, "控制端口（局域网电脑访问用这个端口）", 12, Ui.color(this, R.color.sub), false));
        LinearLayout portRow = Ui.row(this);
        portRow.setGravity(Gravity.CENTER_VERTICAL);
        portRow.setPadding(0, Ui.dp(this, 6), 0, 0);
        portRow.addView(etPort, new LinearLayout.LayoutParams(0, -2, 1f));
        Button btnSavePort = Ui.primary(this, "保存");
        btnSavePort.setTextSize(13);
        LinearLayout.LayoutParams psp = new LinearLayout.LayoutParams(-2, -2);
        psp.leftMargin = Ui.dp(this, 8);
        portRow.addView(btnSavePort, psp);
        btnSavePort.setOnClickListener(v -> savePort());
        setCard.addView(portRow);
        TextView portHint = Ui.sub(this, "浏览器禁止 6665-6669 等端口，建议 8666 / 8660 / 8080。"
                + "访问方式：http://手机IP:控制端口/目标IP:端口");
        portHint.setPadding(0, Ui.dp(this, 6), 0, 0);
        setCard.addView(portHint);

        rootSet.addView(setCard);

        // 手动（固定）转发：标题右侧就是添加入口
        rootSet.addView(Ui.sectionTitleWithAction(this, "手动转发（固定）", "＋ 添加",
                v -> showAddForwardDialog()));
        LinearLayout fwdCard = Ui.card(this);
        TextView fwdHint = Ui.sub(this, "一对一固定端口映射，规则一直有效、不占虚拟 IP、不会自动释放。"
                + "例如 本地端口 8667 → 192.168.3.3:80，电脑访问 http://手机IP:8667/ 即可。");
        fwdCard.addView(fwdHint);
        fwdBox = Ui.column(this);
        LinearLayout.LayoutParams fblp = new LinearLayout.LayoutParams(-1, -2);
        fblp.topMargin = Ui.dp(this, 8);
        fwdCard.addView(fwdBox, fblp);
        rootSet.addView(fwdCard);
        renderForwards();
    }

    /** 添加一条固定转发 */
    private void showAddForwardDialog() {
        LinearLayout box = Ui.column(this);
        box.setPadding(Ui.dp(this, 20), Ui.dp(this, 8), Ui.dp(this, 20), 0);
        EditText etTarget = Ui.input(this, "192.168.3.3:80");
        etTarget.setInputType(InputType.TYPE_CLASS_TEXT);
        box.addView(Ui.field(this, "目标地址（IP:端口，EasyTier 网络里的设备）", etTarget));
        EditText etLocal = Ui.input(this, "留空自动（8667 起）");
        etLocal.setInputType(InputType.TYPE_CLASS_NUMBER);
        box.addView(Ui.field(this, "本地端口", etLocal));
        new AlertDialog.Builder(this)
                .setTitle("添加固定转发")
                .setView(box)
                .setNegativeButton("取消", null)
                .setPositiveButton("添加", (d, w) -> {
                    String target = etTarget.getText().toString().trim();
                    String local = etLocal.getText().toString().trim();
                    if (target.isEmpty()) {
                        Ui.toast(this, "目标地址不能为空，格式 IP:端口");
                        return;
                    }
                    int idx = target.lastIndexOf(':');
                    int tport = 80;
                    String host = target;
                    if (idx > 0) {
                        try {
                            tport = Integer.parseInt(target.substring(idx + 1));
                            host = target.substring(0, idx);
                        } catch (NumberFormatException e) {
                            Ui.toast(this, "端口格式不对，写成 IP:端口，例如 192.168.3.3:80");
                            return;
                        }
                    }
                    host = host.trim();
                    if (host.isEmpty() || host.contains(" ") || host.contains("/")) {
                        Ui.toast(this, "目标主机不对，写成 IP:端口，例如 192.168.3.3:80");
                        return;
                    }
                    if (tport < 1 || tport > 65535) {
                        Ui.toast(this, "目标端口要在 1-65535 之间");
                        return;
                    }
                    int lport;
                    try {
                        lport = local.isEmpty() ? nextFreeForwardPort() : Integer.parseInt(local);
                    } catch (NumberFormatException e) {
                        Ui.toast(this, "本地端口格式不对");
                        return;
                    }
                    if (lport < 1024 || lport > 65535) {
                        Ui.toast(this, "本地端口用 1024-65535");
                        return;
                    }
                    List<String> rules = Profiles.manualForwards(MainActivity.this);
                    for (String r : rules) {
                        if (r.startsWith(lport + "|")) {
                            Ui.toast(this, "本地端口 " + lport + " 已被另一条规则占用");
                            return;
                        }
                    }
                    if (lport == Profiles.ctrlPort(MainActivity.this)) {
                        Ui.toast(this, "本地端口不能和控制端口相同");
                        return;
                    }
                    if (!ProxyService.portFree(lport)) {
                        Ui.toast(this, "本地端口 " + lport + " 已被其他程序占用，换一个");
                        return;
                    }
                    rules.add(lport + "|" + host + "|" + tport);
                    Profiles.setManualForwards(MainActivity.this, rules);
                    renderForwards();
                    ServiceStarter.reloadFixed(MainActivity.this);
                    Ui.toast(this, "已添加：" + lport + " → " + host + ":" + tport
                            + (ProxyService.isForwardOn() ? "，立刻生效" : "，启动转发后生效"));
                })
                .show();
    }

    private int nextFreeForwardPort() {
        Set<Integer> used = new HashSet<>();
        used.add(Profiles.ctrlPort(this));
        for (String r : Profiles.manualForwards(this)) {
            try {
                used.add(Integer.parseInt(r.split("\\|")[0]));
            } catch (Exception ignored) {
            }
        }
        for (int p = 8667; p < 9000; p++) if (!used.contains(p)) return p;
        return 8667;
    }

    private void renderForwards() {
        if (fwdBox == null) return;
        fwdBox.removeAllViews();
        List<String> rules = Profiles.manualForwards(this);
        if (rules.isEmpty()) {
            fwdBox.addView(Ui.sub(this, "还没有手动转发。点下面「添加转发」加一条固定映射。"));
            return;
        }
        boolean first = true;
        for (final String r : rules) {
            String[] p = r.split("\\|");
            if (!first) fwdBox.addView(Ui.divider(this));
            first = false;
            LinearLayout row = Ui.row(this);
            row.setPadding(0, Ui.dp(this, 6), 0, Ui.dp(this, 6));
            String show = p.length == 3 ? ("本机 " + p[0] + " → " + p[1] + ":" + p[2]) : r;
            row.addView(Ui.text(this, show, 13, Ui.color(this, R.color.text), false),
                    new LinearLayout.LayoutParams(0, -2, 1f));
            TextView del = Ui.text(this, "删除", 12, Ui.color(this, R.color.bad), false);
            del.setPadding(Ui.dp(this, 10), Ui.dp(this, 2), 0, Ui.dp(this, 2));
            del.setOnClickListener(v -> {
                List<String> list = Profiles.manualForwards(MainActivity.this);
                list.remove(r);
                Profiles.setManualForwards(MainActivity.this, list);
                renderForwards();
                ServiceStarter.reloadFixed(MainActivity.this);
                Ui.toast(MainActivity.this, "已删除该条手动转发");
            });
            row.addView(del);
            fwdBox.addView(row);
        }
    }

    private void buildMinePage() {
        LinearLayout card = Ui.card(this);
        card.setPadding(0, 0, 0, 0);

        card.addView(mineRow("开机自动运行", "开机或应用更新后自动恢复上次的运行状态", mineSwitch(
                Profiles.autoStart(this), (b, checked) -> Profiles.setAutoStart(this, checked)), null));
        card.addView(mineDivider());
        card.addView(mineRow("后台保活 / 断线重连", "内核掉线自动重启，被清理后定时拉回", mineSwitch(
                Profiles.keepAlive(this), (b, checked) -> {
                    Profiles.setKeepAlive(this, checked);
                    if (checked) {
                        KeepAliveJob.schedule(this);
                        KeepAliveReceiver.schedule(this, 60_000);
                    } else {
                        KeepAliveJob.cancel(this);
                        KeepAliveReceiver.cancel(this);
                    }
                }), null));
        card.addView(mineDivider());
        card.addView(mineRow("启动即建 VPN", "点启动时一并申请 VPN 授权，入网后自动建 TUN，整机可直接访问内网", mineSwitch(
                Profiles.autoVpn(this), (b, checked) -> {
                    Profiles.setAutoVpn(this, checked);
                    if (checked && !EtVpnService.isRunning() && ProxyService.isRunning()) {
                        autoVpnSuppressed = false;
                        autoVpnRetryAt = 0;
                        Ui.toast(this, "已打开：入网后会自动建 VPN");
                    }
                }), null));
        card.addView(mineDivider());
        card.addView(mineRow("后台白名单",
                batteryOptimized() ? "已加入白名单（已允许后台运行）" : "未加入，拨开右侧开关去系统设置允许",
                mineSwitch(batteryOptimized(), (b, checked) -> {
                    if (checked && !batteryOptimized()) {
                        askBattery();
                    } else if (!checked && batteryOptimized()) {
                        b.setChecked(true);
                        Ui.toast(MainActivity.this, "如需恢复限制，请到系统设置里手动开启电池优化");
                    }
                }), null));
        card.addView(mineDivider());
        card.addView(mineRow("运行日志", "查看内核与转发日志 / 复制诊断", mineChevron(), v -> openLogOverlay()));
        card.addView(mineDivider());
        card.addView(mineRow("使用说明", "用法、代理设置与网络组说明", mineChevron(), v -> openHelpOverlay()));
        card.addView(mineDivider());
        card.addView(mineRow("版本更新", "当前 " + UpdateManager.currentVersion(this) + "，检查并安装新版本",
                mineChevron(), v -> openVersionOverlay()));
        card.addView(mineDivider());
        card.addView(mineRow("关于", "版本、设备信息、项目地址与反馈入口", mineChevron(), v -> openAboutOverlay()));

        rootMine.addView(card);
    }

    /** 我的页统一列表行：标题 + 说明 + 右侧控件，七行同一套尺寸与间距 */
    private View mineRow(String title, String desc, View right, View.OnClickListener click) {
        LinearLayout row = Ui.row(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(Ui.dp(this, 16), Ui.dp(this, 14), Ui.dp(this, 14), Ui.dp(this, 14));
        LinearLayout col = Ui.column(this);
        col.addView(Ui.text(this, title, 15, Ui.color(this, R.color.text), true));
        TextView d = Ui.sub(this, desc);
        d.setPadding(0, Ui.dp(this, 4), 0, 0);
        col.addView(d);
        row.addView(col, new LinearLayout.LayoutParams(0, -2, 1f));
        if (right != null) row.addView(right);
        if (click != null) row.setOnClickListener(click);
        return row;
    }

    private View mineSwitch(boolean checked, android.widget.CompoundButton.OnCheckedChangeListener l) {
        android.widget.Switch sw = new android.widget.Switch(this);
        sw.setChecked(checked);
        sw.setOnCheckedChangeListener(l);
        return sw;
    }

    private View mineChevron() {
        return Ui.text(this, "›", 22, Ui.color(this, R.color.sub), false);
    }

    private View mineDivider() {
        View v = new View(this);
        v.setBackgroundColor(Ui.color(this, R.color.line));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, Ui.dp(this, 1));
        lp.leftMargin = Ui.dp(this, 16);
        v.setLayoutParams(lp);
        return v;
    }

    // ---------------- 全屏子页面 ----------------

    private void openOverlay(String title, View content) {
        if (overlay != null) return;
        ViewGroup holder = findViewById(android.R.id.content);
        overlay = new FrameLayout(this);
        overlay.setBackgroundColor(0xFFF3F4F7);
        LinearLayout col = Ui.column(this);

        LinearLayout bar = Ui.row(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackgroundColor(Color.WHITE);
        bar.setPadding(Ui.dp(this, 6), Ui.dp(this, 6), Ui.dp(this, 12), Ui.dp(this, 6));
        TextView back = Ui.text(this, "‹ 返回", 14, Ui.color(this, R.color.primary), true);
        back.setPadding(Ui.dp(this, 8), Ui.dp(this, 10), Ui.dp(this, 8), Ui.dp(this, 10));
        back.setOnClickListener(v -> closeOverlay());
        bar.addView(back);
        bar.addView(Ui.text(this, title, 15, Ui.color(this, R.color.text), true),
                new LinearLayout.LayoutParams(0, -2, 1f));
        col.addView(bar, new LinearLayout.LayoutParams(-1, -2));

        View line = new View(this);
        line.setBackgroundColor(Ui.color(this, R.color.line));
        col.addView(line, new LinearLayout.LayoutParams(-1, Ui.dp(this, 1)));

        col.addView(content, new LinearLayout.LayoutParams(-1, 0, 1f));
        overlay.addView(col, new FrameLayout.LayoutParams(-1, -1));
        holder.addView(overlay, new FrameLayout.LayoutParams(-1, -1));
    }

    private void closeOverlay() {
        if (overlay == null) return;
        ViewGroup holder = findViewById(android.R.id.content);
        holder.removeView(overlay);
        overlay = null;
        tvLog = null;
        logScroll = null;
        logBox = null;
        tvVer = null;
        tvUpdateMsg = null;
        btnCheck = null;
    }

    @Override
    public void onBackPressed() {
        if (overlay != null) {
            closeOverlay();
            return;
        }
        super.onBackPressed();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (rootMine != null) {
            // 从系统设置返回后，白名单状态可能已经变了，重建「我的」页
            rootMine.removeAllViews();
            buildMinePage();
        }
    }

    private void openLogOverlay() {
        LinearLayout body = Ui.column(this);
        body.setPadding(Ui.dp(this, 14), Ui.dp(this, 12), Ui.dp(this, 14), Ui.dp(this, 18));

        LinearLayout head = Ui.row(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.addView(Ui.title(this, "内核与转发日志"), new LinearLayout.LayoutParams(0, -2, 1f));
        TextView clear = Ui.text(this, "清空", 12, Ui.color(this, R.color.sub), false);
        clear.setPadding(Ui.dp(this, 8), Ui.dp(this, 4), 0, Ui.dp(this, 4));
        clear.setOnClickListener(v -> ProxyService.clearLogs());
        head.addView(clear);
        body.addView(head);

        tvLog = Ui.text(this, "", 11, Ui.color(this, R.color.logtext), false);
        tvLog.setTypeface(Typeface.MONOSPACE);
        tvLog.setPadding(Ui.dp(this, 10), Ui.dp(this, 8), Ui.dp(this, 10), Ui.dp(this, 8));
        tvLog.setTextIsSelectable(true);
        logScroll = new ScrollView(this);
        logScroll.setBackground(Ui.bg(this, R.drawable.logbg));
        logScroll.addView(tvLog);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(-1, 0, 1f);
        slp.topMargin = Ui.dp(this, 8);
        body.addView(logScroll, slp);

        LinearLayout copyRow = Ui.row(this);
        copyRow.setPadding(0, Ui.dp(this, 10), 0, 0);
        Button copyLog = Ui.ghost(this, "复制日志");
        Button copyDiag = Ui.ghost(this, "复制诊断");
        LinearLayout.LayoutParams cr1 = new LinearLayout.LayoutParams(0, -2, 1f);
        cr1.rightMargin = Ui.dp(this, 8);
        copyRow.addView(copyLog, cr1);
        copyRow.addView(copyDiag, new LinearLayout.LayoutParams(0, -2, 1f));
        copyLog.setOnClickListener(v -> {
            copyToClipboard("meeko-log", logText());
            Ui.toast(this, "日志已复制");
        });
        copyDiag.setOnClickListener(v -> {
            copyToClipboard("meeko-diag", ProxyService.diagnostics(this));
            Ui.toast(this, "诊断信息已复制");
        });
        body.addView(copyRow);

        openOverlay("运行日志", body);
        refreshStatus();
    }

    private void openHelpOverlay() {
        LinearLayout body = Ui.column(this);
        body.setPadding(Ui.dp(this, 16), Ui.dp(this, 14), Ui.dp(this, 16), Ui.dp(this, 24));
        TextView help = Ui.text(this, "1. EasyTier 页：先填网络组（网络名称、网络密钥、初始节点），点右侧「启动」。\n\n"
                + "2. 启动时会顺带弹出一次 VPN 授权（跟官方客户端一样），授权后等这组显示「已入网」，"
                + "App 会自动建 VPN——之后手机整机就像连进内网，浏览器、远程桌面、SSH 都能直接访问内网地址。\n\n"
                + "3. VPN 只接管虚拟网段和你填的子网，正常上网不受影响；不想用时点右上「关 VPN」，"
                + "或在「我的」里关掉「启动即建 VPN」。\n\n"
                + "4. 不想开 VPN 时点「启动转发」，电脑访问 http://手机IP:控制端口/目标IP:端口，"
                + "例如 http://192.168.0.199:8666/192.168.3.3:80。\n\n"
                + "5. 也可把手机当 HTTP 代理用：代理地址填 手机IP:控制端口，支持 HTTPS。\n\n"
                + "6. 手机浏览器无法访问 6665-6669 端口，控制端口请用 8666 之类。\n\n"
                + "7. 转发设置页可加「手动转发」：一条固定映射 本地端口 → 目标 IP:端口，长期有效、不占虚拟 IP、不会自动释放。\n\n"
                + "8. 自动转发（路径方式）连接空闲 5 分钟会自动释放，属正常现象。\n\n"
                + "9. 网络组卡片点一下展开详情，长按可删除；开关控制该组是否参与组网。\n\n"
                + "10. 我的 → 后台运行：开机自动运行、后台保活、后台白名单，三项都开更稳。\n\n"
                + "11. 要访问对端内网（比如家里飞牛所在的 192.168.1.0/24）：飞牛那端把 192.168.1.0/24 填成「子网代理」，"
                + "手机这端只在「访问路由」里填 192.168.1.0/24，千万别填到子网代理里——手机不在那个网段，"
                + "填了会把这个网段认到自己名下，反而访问不到。", 14, Ui.color(this, R.color.text), false);
        help.setLineSpacing(Ui.dp(this, 4), 1.15f);
        ScrollView sv = new ScrollView(this);
        sv.addView(help);
        body.addView(sv, new LinearLayout.LayoutParams(-1, 0, 1f));
        openOverlay("使用说明", body);
    }

    private void openVersionOverlay() {
        LinearLayout body = Ui.column(this);
        body.setPadding(Ui.dp(this, 16), Ui.dp(this, 14), Ui.dp(this, 16), Ui.dp(this, 24));

        LinearLayout card = Ui.card(this);
        tvVer = Ui.title(this, "当前版本 " + UpdateManager.currentVersion(this));
        card.addView(tvVer);
        tvUpdateMsg = Ui.sub(this, "自动依次尝试 直连 → gh-proxy.com → ghfast.top → ghproxy.net，"
                + "前一个不通自动换下一个，不用手填代理");
        tvUpdateMsg.setPadding(0, Ui.dp(this, 4), 0, 0);
        card.addView(tvUpdateMsg);

        btnCheck = Ui.primary(this, pendingUpdate != null ? "下载并安装 " + pendingUpdate.version : "检查更新");
        btnCheck.setTextSize(14);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(-1, -2);
        clp.topMargin = Ui.dp(this, 12);
        card.addView(btnCheck, clp);
        btnCheck.setOnClickListener(v -> {
            if (checking) {
                Ui.toast(this, "正在检查更新，请稍候…");
                return;
            }
            if (pendingUpdate != null) {
                doDownload(pendingUpdate);
            } else {
                Ui.toast(this, "开始检查更新…");
                checkUpdate(false);
            }
        });

        card.addView(Ui.divider(this));
        card.addView(Ui.switchRow(this, "启动时自动检查", "每 6 小时最多查一次",
                UpdateManager.autoCheck(this), (b, checked) -> UpdateManager.setAutoCheck(this, checked)));
        body.addView(card);
        openOverlay("版本更新", body);
    }

    private void openAboutOverlay() {
        LinearLayout body = Ui.column(this);
        body.setPadding(Ui.dp(this, 16), Ui.dp(this, 14), Ui.dp(this, 16), Ui.dp(this, 24));

        LinearLayout card = Ui.card(this);
        card.setPadding(Ui.dp(this, 14), Ui.dp(this, 14), Ui.dp(this, 14), Ui.dp(this, 14));
        card.addView(Ui.title(this, "EasyTier 面板"));
        TextView ver = Ui.sub(this, "版本 " + UpdateManager.currentVersion(this)
                + "（versionCode " + buildVersionCode() + "）\n包名 com.meeko.etproxy\n"
                + "内置 EasyTier 内核 2.6.4（arm64-v8a / armeabi-v7a）");
        ver.setPadding(0, Ui.dp(this, 6), 0, 0);
        card.addView(ver);
        body.addView(card);

        body.addView(Ui.spacerH(this, 10));
        LinearLayout devCard = Ui.card(this);
        devCard.setPadding(Ui.dp(this, 14), Ui.dp(this, 14), Ui.dp(this, 14), Ui.dp(this, 14));
        devCard.addView(Ui.title(this, "设备信息"));
        TextView dev = Ui.sub(this, deviceInfo());
        dev.setPadding(0, Ui.dp(this, 6), 0, 0);
        devCard.addView(dev);
        body.addView(devCard);

        body.addView(Ui.spacerH(this, 10));
        LinearLayout linkCard = Ui.card(this);
        linkCard.setPadding(Ui.dp(this, 6), Ui.dp(this, 6), Ui.dp(this, 6), Ui.dp(this, 6));
        linkCard.addView(linkItem("项目地址", "https://github.com/cnMeeko/meeko-console"));
        linkCard.addView(Ui.divider(this));
        linkCard.addView(linkItem("发布记录", "https://github.com/cnMeeko/meeko-console/releases"));
        linkCard.addView(Ui.divider(this));
        linkCard.addView(linkItem("问题反馈", "https://github.com/cnMeeko/meeko-console/issues"));
        body.addView(linkCard);
        openOverlay("关于", body);
    }

    private int buildVersionCode() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionCode;
        } catch (Exception e) {
            return 0;
        }
    }

    private String deviceInfo() {
        String abi = Build.VERSION.SDK_INT >= 21 ? (Build.SUPPORTED_ABIS.length > 0 ? Build.SUPPORTED_ABIS[0] : "未知") : "未知";
        return "厂商：" + Build.MANUFACTURER + "\n型号：" + Build.MODEL
                + "\n系统：Android " + Build.VERSION.RELEASE + "（API " + Build.VERSION.SDK_INT + "）"
                + "\n架构：" + abi
                + "\n本机 IP：" + HttpProxy.lanIp
                + "\n控制端口：" + Profiles.ctrlPort(this);
    }

    private View linkItem(String title, final String url) {
        LinearLayout row = Ui.row(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(Ui.dp(this, 10), Ui.dp(this, 12), Ui.dp(this, 10), Ui.dp(this, 12));
        LinearLayout col = Ui.column(this);
        col.addView(Ui.text(this, title, 14, Ui.color(this, R.color.text), true));
        TextView d = Ui.text(this, url, 12, Ui.color(this, R.color.primary), false);
        d.setPadding(0, Ui.dp(this, 3), 0, 0);
        col.addView(d);
        row.addView(col, new LinearLayout.LayoutParams(0, -2, 1f));
        row.addView(Ui.text(this, "›", 20, Ui.color(this, R.color.sub), false));
        row.setOnClickListener(v -> {
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
            } catch (Exception e) {
                Ui.toast(this, "没有可用的浏览器打开该链接");
            }
        });
        return row;
    }

    // ---------------- 按钮 ----------------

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
        for (Profile p : enabled) {
            String problem = p.peerProblem();
            if (problem != null) {
                Ui.toast(this, "「" + p.title() + "」的初始节点写错了：" + problem);
                Intent i = new Intent(this, ProfileActivity.class);
                i.putExtra("id", p.id);
                startActivity(i);
                return;
            }
        }
        savePort();
        // 跟官方客户端一致：点启动就顺带把 VPN 授权要过来，等入网后自动建 TUN
        if (Profiles.autoVpn(this)) {
            Intent prep = null;
            try {
                prep = android.net.VpnService.prepare(this);
            } catch (Exception ignored) {
            }
            if (prep != null) {
                pendingKernelStart = true;
                startActivityForResult(prep, REQ_VPN_START);
                return;
            }
        }
        doStartKernel();
    }

    private void doStartKernel() {
        autoVpnSuppressed = false;
        autoVpnRetryAt = 0;
        ServiceStarter.start(this, true);
    }

    private void toggleForward() {
        if (!ProxyService.isRunning()) {
            Ui.toast(this, "先启动 EasyTier，再开转发");
            return;
        }
        if (!ProxyService.isForwardOn() && !ProxyService.anyOnline()) {
            Ui.toast(this, "还没有任何一组真正入网（节点没回应或地址写错），先看「节点信息」和日志");
            return;
        }
        if (ProxyService.isForwardOn()) {
            ServiceStarter.stopForward(this);
        } else {
            savePort();
            ServiceStarter.startForward(this);
            Ui.toast(this, "转发地址 http://" + ProxyService.lanIpText() + ":" + Profiles.ctrlPort(this) + "/目标IP:端口");
        }
    }

    private static final int REQ_VPN = 2001;
    private static final int REQ_VPN_START = 2002;
    private long pendingVpnId = 0;
    private boolean pendingKernelStart = false;
    private boolean autoVpnSuppressed = false;
    private long autoVpnRetryAt = 0;

    /** VPN 开关：真建 TUN，把内网网段导进 EasyTier；只接管内网，不动正常上网 */
    private void toggleVpn() {
        if (EtVpnService.isRunning()) {
            autoVpnSuppressed = true;   // 用户主动关掉，就别在后台自己又开
            stopVpn("已手动关闭 VPN");
            return;
        }
        if (!ProxyService.isRunning()) {
            Ui.toast(this, "先点「启动」把 EasyTier 跑起来，再开 VPN");
            return;
        }
        ProxyService.NetState pick = null;
        for (ProxyService.NetState st : ProxyService.states()) {
            if (st.online && st.peers > 0 && st.virtualIp != null && !st.virtualIp.isEmpty()) {
                pick = st;
                break;
            }
        }
        if (pick == null) {
            Ui.toast(this, "还没有任何一组真正入网（拿到虚拟 IP），等显示「已入网」再开 VPN");
            return;
        }
        pendingVpnId = pick.id;
        autoVpnSuppressed = false;
        Intent prep;
        try {
            prep = android.net.VpnService.prepare(this);
        } catch (Exception e) {
            Ui.toast(this, "这个系统不给建 VPN：" + e);
            return;
        }
        if (prep != null) {
            startActivityForResult(prep, REQ_VPN);
            return;
        }
        startVpn(pick.id);
    }

    private void startVpn(long id) {
        startVpn(id, false);
    }

    private void startVpn(long id, boolean quiet) {
        Intent i = new Intent(this, EtVpnService.class);
        i.setAction(EtVpnService.ACTION_START);
        i.putExtra(EtVpnService.EXTRA_ID, id);
        startService(i);
        if (!quiet) Ui.toast(this, "正在开 VPN：只接管虚拟网段与内网子网，正常上网不受影响");
    }

    private void stopVpn(String why) {
        Intent i = new Intent(this, EtVpnService.class);
        i.setAction(EtVpnService.ACTION_STOP);
        startService(i);
        if (why != null) Ui.toast(this, why);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_VPN) {
            if (resultCode == RESULT_OK) startVpn(pendingVpnId);
            else Ui.toast(this, "没拿到 VPN 授权，开不了 VPN");
        } else if (requestCode == REQ_VPN_START) {
            if (resultCode != RESULT_OK) {
                Ui.toast(this, "没授权 VPN：先按转发模式用，想整机访问内网再去「我的」里打开 VPN");
            }
            doStartKernel();
        }
    }

    private void savePort() {
        try {
            int p = Integer.parseInt(etPort.getText().toString().trim());
            if (p > 0 && p <= 65535) {
                if (Profiles.ctrlPort(this) != p) {
                    Profiles.setCtrlPort(this, p);
                    if (ProxyService.isForwardOn()) {
                        ServiceStarter.stopForward(this);
                        handler.postDelayed(() -> ServiceStarter.startForward(this), 600);
                    }
                }
            } else {
                etPort.setText(String.valueOf(Profiles.ctrlPort(this)));
            }
        } catch (Exception e) {
            etPort.setText(String.valueOf(Profiles.ctrlPort(this)));
        }
    }

    // ---------------- 刷新 ----------------

    private final Runnable refresh = new Runnable() {
        @Override
        public void run() {
            refreshStatus();
            refreshGroups();
            refreshPeers();
            handler.postDelayed(this, 1000);
        }
    };

    private void refreshStatus() {
        boolean run = ProxyService.isRunning();
        boolean fwd = ProxyService.isForwardOn();
        tvStatus.setText(ProxyService.statusText());
        tvAddr.setText(ProxyService.lanIpText() + ":" + Profiles.ctrlPort(this));
        int onlineCount = 0;
        for (ProxyService.NetState st : ProxyService.states()) if (st.online) onlineCount++;
        tvOnline.setText(ProxyService.states().size() + " 组配置 · " + onlineCount + " 组已入网");

        btnToggle.setText(run ? "停止" : "启动");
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

        boolean vpn = EtVpnService.isRunning();
        if (vpn && !run) stopVpn("EasyTier 已停止，VPN 一并关掉");
        if (!run) autoVpnSuppressed = false;

        // 启动后自动建 VPN：等到某组真正入网（拿到虚拟 IP 且有对端）就自己建 TUN
        if (run && !vpn && Profiles.autoVpn(this) && !autoVpnSuppressed
                && System.currentTimeMillis() >= autoVpnRetryAt) {
            ProxyService.NetState pick = null;
            for (ProxyService.NetState st : ProxyService.states()) {
                if (st.online && st.peers > 0 && st.virtualIp != null && !st.virtualIp.isEmpty()) {
                    pick = st;
                    break;
                }
            }
            if (pick != null) {
                autoVpnRetryAt = System.currentTimeMillis() + 30000;
                startVpn(pick.id, true);
                vpn = true;
            }
        }

        btnVpn.setText(vpn ? "关 VPN" : "开 VPN");
        btnVpn.setEnabled(run || vpn);
        btnVpn.setAlpha(run || vpn ? 1f : 0.45f);
        btnForward.setTextColor(Ui.color(this, fwd ? R.color.primary : R.color.sub));

        StringBuilder sb = new StringBuilder();
        List<String> all = ProxyService.logs();
        int from = logExpanded ? Math.max(0, all.size() - 250) : Math.max(0, all.size() - 6);
        for (int i = from; i < all.size(); i++) sb.append(all.get(i)).append('\n');
        if (tvLog != null && !sb.toString().equals(tvLog.getText().toString())) {
            tvLog.setText(sb.toString());
            if (logScroll != null) logScroll.post(() -> logScroll.fullScroll(View.FOCUS_DOWN));
        }
    }

    /** 节点信息：本机 + 其他客户端（飞牛/iStoreOS/服务器…） */
    private void refreshPeers() {
        List<ProxyService.PeerInfo> list = ProxyService.peers();
        String sig = ProxyService.peerSignature() + "#" + list.size();
        if (sig.equals(lastPeerSig)) return;
        lastPeerSig = sig;
        peerBox.removeAllViews();
        if (list.isEmpty()) {
            TextView empty = Ui.sub(this, "暂无节点信息。点「启动」组网成功后，这里会列出网络里的所有客户端"
                    + "（虚拟IP、主机名、路由、协议、延迟、上下行、丢包、NAT、内核版本）。");
            peerBox.addView(empty);
            return;
        }
        boolean first = true;
        for (ProxyService.PeerInfo pi : list) {
            if (!first) peerBox.addView(Ui.divider(this));
            first = false;
            LinearLayout row = Ui.column(this);
            row.setPadding(0, Ui.dp(this, 6), 0, Ui.dp(this, 6));

            LinearLayout titleRow = Ui.row(this);
            View dot = new View(this);
            dot.setBackground(Ui.bg(this, R.drawable.dot_on));
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(Ui.dp(this, 9), Ui.dp(this, 9));
            dlp.rightMargin = Ui.dp(this, 8);
            titleRow.addView(dot, dlp);
            titleRow.addView(Ui.text(this, (pi.name.isEmpty() ? "未命名节点" : pi.name)
                    + (pi.local ? "（本机）" : ""), 14, Ui.color(this, R.color.text), true),
                    new LinearLayout.LayoutParams(0, -2, 1f));
            titleRow.addView(Ui.text(this, pi.ipv4, 12, Ui.color(this, R.color.primary), true));
            row.addView(titleRow);

            TextView l2 = Ui.sub(this, "路由 " + dash(pi.cost) + " · 延迟 " + dash(pi.lat) + " ms · 丢包 "
                    + dash(pi.loss) + " · 协议 " + dash(pi.proto));
            l2.setPadding(0, Ui.dp(this, 3), 0, 0);
            row.addView(l2);

            TextView l3 = Ui.sub(this, "上传 " + dash(pi.tx) + " · 下载 " + dash(pi.rx)
                    + " · NAT " + dash(pi.nat) + " · 内核 " + dash(pi.version));
            l3.setPadding(0, Ui.dp(this, 1), 0, 0);
            row.addView(l3);
            peerBox.addView(row);
        }
    }

    private String dash(String v) {
        return (v == null || v.isEmpty() || v.equals("-")) ? "—" : v;
    }

    private void refreshGroups() {
        List<Profile> list = Profiles.load(this);
        StringBuilder sig = new StringBuilder();
        for (Profile p : list) sig.append(p.id).append(p.title()).append(p.enabled).append(p.networkName);
        for (ProxyService.NetState s : ProxyService.states()) sig.append(s.id).append(s.alive).append(s.online)
                .append(s.phase).append(s.virtualIp).append(s.peers).append(s.restarts).append(s.lastError);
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

    /** 一行网络组：默认收起，只显示名称 + 节点信息，点一下展开详情 */
    private View groupRow(final Profile p) {
        ProxyService.NetState st = null;
        for (ProxyService.NetState s : ProxyService.states()) if (s.id == p.id) st = s;

        LinearLayout card = Ui.column(this);
        card.setPadding(0, Ui.dp(this, 4), 0, Ui.dp(this, 4));

        LinearLayout headRow = Ui.row(this);
        headRow.setPadding(0, Ui.dp(this, 4), 0, Ui.dp(this, 4));

        View dot = new View(this);
        dot.setBackground(Ui.bg(this, st != null && st.online ? R.drawable.dot_on
                : (st != null && st.alive ? R.drawable.dot_warn : R.drawable.dot_off)));
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(Ui.dp(this, 10), Ui.dp(this, 10));
        dlp.rightMargin = Ui.dp(this, 10);
        headRow.addView(dot, dlp);

        LinearLayout names = Ui.column(this);
        names.addView(Ui.text(this, p.title(), 15, Ui.color(this, R.color.text), true));
        String nodeInfo = "未启动";
        int infoColor = Ui.color(this, R.color.sub);
        if (st != null) {
            nodeInfo = LinkState.cardText(st.alive, st.online, st.phase, st.virtualIp, st.peers);
            if (st.online) infoColor = Ui.color(this, R.color.ok);
            else if (st.alive) infoColor = Ui.color(this, R.color.warn);
            else if (LinkState.ERROR.equals(st.phase)) infoColor = Ui.color(this, R.color.bad);
        }
        TextView meta = Ui.sub(this, "网络 " + (p.networkName.isEmpty() ? "—" : p.networkName)
                + " · " + nodeInfo
                + (st != null && st.restarts > 0 ? " · 重连 " + st.restarts + " 次" : ""));
        meta.setTextColor(infoColor);
        meta.setPadding(0, Ui.dp(this, 2), 0, 0);
        names.addView(meta);
        if (st != null && !st.lastError.isEmpty() && !st.online) {
            TextView err = Ui.sub(this, st.lastError);
            err.setTextColor(Ui.color(this, R.color.bad));
            err.setPadding(0, Ui.dp(this, 2), 0, 0);
            names.addView(err);
        }
        headRow.addView(names, new LinearLayout.LayoutParams(0, -2, 1f));

        android.widget.Switch sw = new android.widget.Switch(this);
        sw.setChecked(p.enabled);
        sw.setOnCheckedChangeListener((b, checked) -> {
            Profile np = p.copy();
            np.enabled = checked;
            Profiles.upsert(this, np);
            lastGroupSignature = "";
            if (ProxyService.isRunning()) ServiceStarter.restart(this);
        });
        headRow.addView(sw);

        boolean expanded = expandedGroups.contains(p.id);
        TextView arrow = Ui.text(this, expanded ? "收起" : "详情", 11, Ui.color(this, R.color.primary), false);
        arrow.setPadding(Ui.dp(this, 8), Ui.dp(this, 2), Ui.dp(this, 2), Ui.dp(this, 2));
        headRow.addView(arrow);

        LinearLayout detail = Ui.column(this);
        detail.setVisibility(expanded ? View.VISIBLE : View.GONE);
        detail.setPadding(0, Ui.dp(this, 4), 0, Ui.dp(this, 6));
        detail.addView(Ui.sub(this, "初始节点: " + (p.peers == null || p.peers.trim().isEmpty() ? "未填" : p.peers)
                + "\n监听端口: " + (p.listenPort > 0 ? String.valueOf(p.listenPort) : "只出站不监听")
                + " · SOCKS5: " + p.socksPort
                + "\n虚拟 IP: " + (st != null && !st.virtualIp.isEmpty() ? st.virtualIp : "未分配")
                + (st != null && st.peers > 0 ? " · 节点数: " + st.peers : "")
                + (st != null && !st.lastError.isEmpty() ? "\n最近错误: " + st.lastError : "")));
        Button edit = Ui.ghost(this, "编辑");
        edit.setTextColor(Ui.color(this, R.color.primary));
        edit.setTextSize(12);
        edit.setPadding(Ui.dp(this, 14), Ui.dp(this, 6), Ui.dp(this, 14), Ui.dp(this, 6));
        LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(-2, -2);
        elp.topMargin = Ui.dp(this, 6);
        elp.gravity = Gravity.END;
        edit.setOnClickListener(v -> {
            Intent i = new Intent(this, ProfileActivity.class);
            i.putExtra("id", p.id);
            startActivity(i);
        });
        detail.addView(edit, elp);

        card.addView(headRow);
        card.addView(detail);

        headRow.setOnClickListener(v -> {
            if (expandedGroups.contains(p.id)) expandedGroups.remove(p.id);
            else expandedGroups.add(p.id);
            lastGroupSignature = "";
            refreshGroups();
        });
        headRow.setOnLongClickListener(v -> {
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
        return card;
    }

    // ---------------- 其它 ----------------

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

    private void autoCheckUpdate() {
        if (!UpdateManager.autoCheck(this)) return;
        long last = UpdateManager.sp(this).getLong(UpdateManager.KEY_LAST_CHECK, 0);
        if (System.currentTimeMillis() - last < 6L * 3600_000L) return;
        if (tvUpdateMsg != null) tvUpdateMsg.setText("正在检查新版本…");
        checkUpdate(true);
    }

    private void checkUpdate(boolean silent) {
        if (checking) return;
        checking = true;
        if (!silent && btnCheck != null) {
            btnCheck.setEnabled(false);
            btnCheck.setText("检查中…");
        }
        if (tvUpdateMsg != null) tvUpdateMsg.setText("正在检查 " + UpdateManager.currentVersion(this) + " 之后的新版本…");
        UpdateManager.check(this, (info, err) -> {
            checking = false;
            if (btnCheck != null) btnCheck.setEnabled(true);
            if (err != null) {
                if (btnCheck != null) btnCheck.setText(pendingUpdate != null ? "下载并安装 " + pendingUpdate.version : "检查更新");
                if (tvUpdateMsg != null) tvUpdateMsg.setText("检查失败：" + err);
                if (!silent) Ui.toast(this, "检查失败，稍后再试（会自动换源）");
                return;
            }
            if (info == null) {
                pendingUpdate = null;
                if (btnCheck != null) btnCheck.setText("检查更新");
                if (tvUpdateMsg != null) tvUpdateMsg.setText("已是最新版本（" + UpdateManager.currentVersion(this) + "）");
                if (!silent) Ui.toast(this, "已是最新版本");
                return;
            }
            pendingUpdate = info;
            if (tvUpdateMsg != null) tvUpdateMsg.setText("发现新版本 " + info.version + "，点下面按钮下载安装");
            if (btnCheck != null) btnCheck.setText("下载并安装 " + info.version);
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
        if (btnCheck != null) {
            btnCheck.setEnabled(false);
            btnCheck.setText("准备下载…");
        }
        if (tvUpdateMsg != null) tvUpdateMsg.setText("正在下载 " + info.version + "，前一个源不通会自动换下一个");
        new Thread(() -> {
            try {
                java.io.File f = UpdateManager.download(this, info, (done, total) -> {
                    if (total <= 0) return;
                    handler.post(() -> { if (btnCheck != null) btnCheck.setText("下载中 " + (done * 100 / total) + "%"); });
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
                    Ui.toast(this, "下载失败，换个时间再试");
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
