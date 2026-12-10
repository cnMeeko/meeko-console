package com.meeko.etproxy;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.text.InputType;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** 单组网络的编辑页：基础接入参数 + 高级 EasyTier 选项。 */
public class ProfileActivity extends Activity {

    private long editingId = 0;
    private EditText etDisplay, etNet, etSecret, etPeers, etIpv4, etSubnet, etRoutes, etListen, etMtu, etExit;
    private boolean multiThread = true, privateMode = false, latencyFirst = false, enableP2p = true, enabled = true;
    private boolean enableExitNode = false, disableEncryption = false, p2pOnly = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(build());
        Intent i = getIntent();
        if (i != null && i.hasExtra("id")) {
            editingId = i.getLongExtra("id", 0);
            Profile p = Profiles.find(Profiles.load(this), editingId);
            if (p != null) fill(p);
        }
    }

    private void fill(Profile p) {
        etDisplay.setText(p.displayName);
        etNet.setText(p.networkName);
        etSecret.setText(p.secret);
        etPeers.setText(p.peers);
        etIpv4.setText(p.ipv4);
        etSubnet.setText(p.subnetProxy);
        etRoutes.setText(p.routes);
        etListen.setText(String.valueOf(p.listenPort));
        etMtu.setText(p.mtu > 0 ? String.valueOf(p.mtu) : "");
        multiThread = p.multiThread;
        privateMode = p.privateMode;
        latencyFirst = p.latencyFirst;
        enableP2p = p.enableP2p;
        etExit.setText(p.exitNodes);
        enableExitNode = p.enableExitNode;
        disableEncryption = p.disableEncryption;
        p2pOnly = p.p2pOnly;
        enabled = p.enabled;
    }

    private View build() {
        ScrollView scroll = new ScrollView(this);
        LinearLayout root = Ui.column(this);
        root.setPadding(Ui.dp(this, 16), Ui.dp(this, 12) + statusBarHeight(), Ui.dp(this, 16), Ui.dp(this, 26));
        scroll.addView(root);

        LinearLayout bar = Ui.row(this);
        TextView back = Ui.text(this, "← 返回", 14, Ui.color(this, R.color.primary), false);
        back.setPadding(0, Ui.dp(this, 8), Ui.dp(this, 12), Ui.dp(this, 8));
        back.setOnClickListener(v -> finish());
        bar.addView(back);
        bar.addView(Ui.text(this, editingId > 0 ? "编辑网络组" : "新建网络组", 17,
                Ui.color(this, R.color.text), true),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(bar);

        root.addView(Ui.sectionTitle(this, "基础"));
        LinearLayout base = Ui.card(this);

        etDisplay = Ui.input(this, "例如：公司内网");
        base.addView(Ui.field(this, "显示名称（界面上看到的对外名称）", etDisplay));
        base.addView(Ui.spacerH(this, 10));

        etNet = Ui.input(this, "例如：meeko-net");
        etNet.setInputType(InputType.TYPE_CLASS_TEXT);
        base.addView(Ui.field(this, "网络名称（EasyTier network name，必填）", etNet));
        base.addView(Ui.spacerH(this, 10));

        etSecret = Ui.input(this, "网络密钥（可留空）");
        base.addView(Ui.field(this, "网络密钥（EasyTier network secret）", etSecret));
        base.addView(Ui.spacerH(this, 10));

        etPeers = Ui.inputMulti(this, "节点地址:11010（可只写域名，默认 11010）；多个用逗号分隔", 3);
        base.addView(Ui.field(this, "初始节点（peers，可填域名/IP:端口）", etPeers));
        root.addView(base);

        root.addView(Ui.sectionTitle(this, "网络地址"));
        LinearLayout net2 = Ui.card(this);
        etIpv4 = Ui.input(this, "留空自动分配，例如 10.126.126.1");
        net2.addView(Ui.field(this, "虚拟 IPv4（DHCP 可留空）", etIpv4));
        net2.addView(Ui.spacerH(this, 10));
        etSubnet = Ui.input(this, "例如 192.168.1.0/24，多个逗号分隔");
        net2.addView(Ui.field(this, "子网代理（把本机所在网段导出给其他节点）", etSubnet));
        net2.addView(Ui.spacerH(this, 10));
        etRoutes = Ui.input(this, "例如 192.168.1.0/24，多个逗号分隔");
        net2.addView(Ui.field(this, "访问路由（要访问对端内网时填这里，只加进 VPN 路由）", etRoutes));
        root.addView(net2);

        root.addView(Ui.sectionTitle(this, "高级 EasyTier 选项"));
        LinearLayout adv = Ui.card(this);
        etListen = Ui.input(this, "11010");
        etListen.setInputType(InputType.TYPE_CLASS_NUMBER);
        adv.addView(Ui.field(this, "监听端口（0 = 不监听，只能主动连接）", etListen));
        adv.addView(Ui.spacerH(this, 10));
        etMtu = Ui.input(this, "默认自动，例如 1380");
        etMtu.setInputType(InputType.TYPE_CLASS_NUMBER);
        adv.addView(Ui.field(this, "MTU（留空用默认）", etMtu));
        adv.addView(Ui.divider(this));
        adv.addView(Ui.switchRow(this, "多线程", "multi-thread，默认开启",
                multiThread, (b, v) -> multiThread = v));
        adv.addView(Ui.switchRow(this, "私有模式", "private-mode，不参与公共中继发现",
                privateMode, (b, v) -> privateMode = v));
        adv.addView(Ui.switchRow(this, "延迟优先", "latency-first，弱网优先低延迟链路",
                latencyFirst, (b, v) -> latencyFirst = v));
        adv.addView(Ui.switchRow(this, "允许 P2P 直连", "关闭后走中继（disable-p2p）",
                enableP2p, (b, v) -> enableP2p = v));
        adv.addView(Ui.spacerH(this, 10));
        etExit = Ui.inputMulti(this, "填对方的虚拟 IP，例如 10.126.126.5，多个逗号分隔", 2);
        adv.addView(Ui.field(this, "出口节点（虚拟 IP，借对方网络出网）", etExit));
        adv.addView(Ui.divider(this));
        adv.addView(Ui.switchRow(this, "本机作为出口节点", "enable-exit-node，允许其他节点走本机出网",
                enableExitNode, (b, v) -> enableExitNode = v));
        adv.addView(Ui.switchRow(this, "关闭加密", "disable-encryption，一般保持关闭",
                disableEncryption, (b, v) -> disableEncryption = v));
        adv.addView(Ui.switchRow(this, "仅 P2P 模式", "p2p-only，不经过任何中继",
                p2pOnly, (b, v) -> p2pOnly = v));
        adv.addView(Ui.switchRow(this, "启用这一组", "关掉后不会随服务启动",
                enabled, (b, v) -> enabled = v));
        root.addView(adv);

        Button save = Ui.primary(this, "保存");
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.topMargin = Ui.dp(this, 18);
        root.addView(save, slp);
        save.setOnClickListener(v -> save());

        if (editingId > 0) {
            Button del = Ui.ghost(this, "删除这一组");
            del.setTextColor(Ui.color(this, R.color.bad));
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            dlp.topMargin = Ui.dp(this, 10);
            root.addView(del, dlp);
            del.setOnClickListener(v -> confirmDelete());
        }

        TextView tip = Ui.sub(this, "提示：一个 App 可以同时跑多组网络，每组自动分配独立的本地 SOCKS5 端口；"
                + "转发时按顺序尝试，哪组能连通就用哪组。");
        tip.setPadding(Ui.dp(this, 6), Ui.dp(this, 16), Ui.dp(this, 6), 0);
        root.addView(tip);

        return scroll;
    }

    private void save() {
        Profile p = editingId > 0 ? Profiles.find(Profiles.load(this), editingId) : null;
        p = p == null ? new Profile() : p.copy();
        if (editingId == 0) p.id = System.currentTimeMillis();
        p.displayName = etDisplay.getText().toString().trim();
        p.networkName = etNet.getText().toString().trim();
        if (p.networkName.isEmpty()) {
            Ui.toast(this, "网络名称必填");
            return;
        }
        p.secret = etSecret.getText().toString().trim();
        p.peers = etPeers.getText().toString().trim();
        Profile.PeerParse parsed = Profile.parsePeers(p.peers);
        if (!parsed.errors.isEmpty()) {
            // 写错的地址绝不再悄悄放行：否则内核连不上，界面却显示「已连接」
            StringBuilder msg = new StringBuilder();
            for (String e : parsed.errors) msg.append("· ").append(e).append("\n");
            if (parsed.peers.isEmpty()) {
                new AlertDialog.Builder(this)
                        .setTitle("初始节点写错了")
                        .setMessage(msg.toString().trim() + "\n\n正确写法：节点地址:11010 或 tcp://节点地址:11010")
                        .setPositiveButton("返回修改", null)
                        .show();
                etPeers.requestFocus();
                return;
            }
            msg.append("\n点「只用能用的」会保存上面 ").append(parsed.peers.size()).append(" 个有效地址。");
            final Profile fp = p;
            new AlertDialog.Builder(this)
                    .setTitle("初始节点有写错的部分")
                    .setMessage(msg.toString().trim())
                    .setNegativeButton("返回修改", (d, w) -> etPeers.requestFocus())
                    .setPositiveButton("只用能用的", (d, w) -> doSave(fp))
                    .show();
            return;
        }
        doSave(p);
    }

    private void doSave(Profile p) {
        p.ipv4 = etIpv4.getText().toString().trim();
        p.subnetProxy = etSubnet.getText().toString().trim();
        p.routes = etRoutes.getText().toString().trim();
        p.listenPort = parseInt(etListen.getText().toString(), 11010);
        p.mtu = parseInt(etMtu.getText().toString(), 0);
        p.multiThread = multiThread;
        p.privateMode = privateMode;
        p.latencyFirst = latencyFirst;
        p.enableP2p = enableP2p;
        p.exitNodes = etExit.getText().toString().trim();
        p.enableExitNode = enableExitNode;
        p.disableEncryption = disableEncryption;
        p.p2pOnly = p2pOnly;
        p.enabled = enabled;

        Profiles.upsert(this, p);
        if (ProxyService.isRunning()) ServiceStarter.restart(this);
        finish();
    }

    private void confirmDelete() {
        new AlertDialog.Builder(this)
                .setTitle("删除网络组")
                .setMessage("删除后该组配置不再保留。")
                .setNegativeButton("取消", null)
                .setPositiveButton("删除", (d, w) -> {
                    Profiles.remove(this, editingId);
                    if (ProxyService.isRunning()) ServiceStarter.restart(this);
                    finish();
                })
                .show();
    }

    private int parseInt(String s, int def) {
        try {
            int v = Integer.parseInt(s.trim());
            return v;
        } catch (Exception e) {
            return def;
        }
    }

    private int statusBarHeight() {
        int id = getResources().getIdentifier("status_bar_height", "dimen", "android");
        return id > 0 ? getResources().getDimensionPixelSize(id) : Ui.dp(this, 24);
    }
}
