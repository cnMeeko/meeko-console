package com.meeko.etproxy;

import android.Manifest;
import android.app.Activity;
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
    private Button btnToggle;
    private EditText etPort;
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
        head.addView(Ui.text(this, "Meeko 转发", 22, Color.WHITE, true));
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

        btnToggle = Ui.primary(this, "启动转发");
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.topMargin = Ui.dp(this, 14);
        root.addView(btnToggle, blp);
        btnToggle.setOnClickListener(v -> toggle());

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

        // 日志
        root.addView(Ui.sectionTitle(this, "运行日志"));
        LinearLayout logCard = Ui.card(this);
        LinearLayout logHead = Ui.row(this);
        logHead.addView(Ui.title(this, "内核与转发日志"),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView toggle = Ui.text(this, "展开", 12, Ui.color(this, R.color.primary), false);
        toggle.setPadding(Ui.dp(this, 8), Ui.dp(this, 4), Ui.dp(this, 8), Ui.dp(this, 4));
        toggle.setOnClickListener(v -> {
            logExpanded = !logExpanded;
            toggle.setText(logExpanded ? "收起" : "展开");
            logBox.setVisibility(logExpanded ? View.VISIBLE : View.GONE);
        });
        logHead.addView(toggle);
        TextView clear = Ui.text(this, "清空", 12, Ui.color(this, R.color.sub), false);
        clear.setPadding(Ui.dp(this, 8), Ui.dp(this, 4), Ui.dp(this, 8), Ui.dp(this, 4));
        clear.setOnClickListener(v -> ProxyService.clearLogs());
        logHead.addView(clear);
        logCard.addView(logHead);

        logBox = Ui.column(this);
        logBox.setVisibility(View.GONE);
        logBox.setPadding(0, Ui.dp(this, 10), 0, 0);
        tvLog = Ui.text(this, "", 11, Ui.color(this, R.color.logtext), false);
        tvLog.setTypeface(Typeface.MONOSPACE);
        tvLog.setBackground(Ui.bg(this, R.drawable.logbg));
        tvLog.setPadding(Ui.dp(this, 12), Ui.dp(this, 10), Ui.dp(this, 12), Ui.dp(this, 10));
        tvLog.setTextIsSelectable(true);
        logBox.addView(tvLog);
        logCard.addView(logBox);
        root.addView(logCard);

        TextView tip = Ui.sub(this, "用法：手机连 WiFi 后，局域网电脑访问\n"
                + "http://手机IP:控制端口/目标IP:端口\n"
                + "例：http://192.168.2.100:8666/192.168.3.3:80\n"
                + "也可把手机当 HTTP 代理（代理地址填 手机IP:控制端口），支持 HTTPS。");
        tip.setPadding(Ui.dp(this, 6), Ui.dp(this, 16), Ui.dp(this, 6), 0);
        root.addView(tip);

        return scroll;
    }

    private void toggle() {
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
        tvStatus.setText(ProxyService.statusText());
        tvAddr.setText(ProxyService.lanIpText() + ":" + Profiles.ctrlPort(this));
        tvOnline.setText(ProxyService.states().size() + " 组配置");
        btnToggle.setText(run ? "停止转发" : "启动转发");
        if (run) {
            btnToggle.setBackground(Ui.bg(this, R.drawable.btn_danger));
            btnToggle.setTextColor(Ui.color(this, R.color.bad));
        } else {
            btnToggle.setBackground(Ui.bg(this, R.drawable.btn_primary));
            btnToggle.setTextColor(Color.WHITE);
        }
        if (logExpanded) {
            StringBuilder sb = new StringBuilder();
            for (String line : ProxyService.logs()) sb.append(line).append('\n');
            tvLog.setText(sb.toString());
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
