package com.meeko.etproxy;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * 极简界面：EasyTier 基础设置 + 一个开关 + 运行状态与日志。
 * 没有服务端字样，也没有多余的端口输入框（端口只在安装/首次设置时定一次）。
 */
public class MainActivity extends Activity {

    private EditText etNet, etSecret, etPeer, etPort;
    private Button btnToggle;
    private TextView tvStatus, tvHint, tvLog;
    private final Handler handler = new Handler();

    private final Runnable refresh = new Runnable() {
        @Override
        public void run() {
            tvStatus.setText(buildStatus());
            StringBuilder sb = new StringBuilder();
            for (String line : ProxyService.logs()) {
                sb.append(line).append('\n');
            }
            tvLog.setText(sb.toString());
            btnToggle.setText(ProxyService.isRunning() ? "停止" : "启动");
            handler.postDelayed(this, 1000);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(buildView());
        load();
        requestNotificationPermission();
        handler.post(refresh);
    }

    private View buildView() {
        ScrollView scroll = new ScrollView(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(20), dp(24), dp(20), dp(24));
        scroll.addView(root);

        TextView title = new TextView(this);
        title.setText("Meeko 转发");
        title.setTextSize(22);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        root.addView(title);

        TextView sub = new TextView(this);
        sub.setText("EasyTier 组网 + 动态端口代理，两个功能就够了。");
        sub.setTextSize(12);
        sub.setTextColor(Color.GRAY);
        root.addView(sub);

        etNet = addField(root, "网络名称", "network-name", false);
        etSecret = addField(root, "网络密钥", "可留空", false);
        etPeer = addField(root, "初始节点", "tcp://1.2.3.4:11010（可留空，多个用逗号分隔）", false);
        etPort = addField(root, "控制端口", "8666", true);
        etPort.setInputType(InputType.TYPE_CLASS_NUMBER);

        tvHint = new TextView(this);
        tvHint.setTextSize(11);
        tvHint.setTextColor(Color.GRAY);
        tvHint.setPadding(0, dp(4), 0, dp(12));
        root.addView(tvHint);

        btnToggle = new Button(this);
        btnToggle.setText("启动");
        btnToggle.setOnClickListener(v -> toggle());
        root.addView(btnToggle);

        tvStatus = new TextView(this);
        tvStatus.setTextSize(13);
        tvStatus.setTypeface(Typeface.DEFAULT_BOLD);
        tvStatus.setPadding(0, dp(16), 0, dp(8));
        root.addView(tvStatus);

        TextView logTitle = new TextView(this);
        logTitle.setText("运行日志");
        logTitle.setTextSize(12);
        logTitle.setTextColor(Color.GRAY);
        root.addView(logTitle);

        tvLog = new TextView(this);
        tvLog.setTextSize(10);
        tvLog.setTypeface(Typeface.MONOSPACE);
        tvLog.setGravity(Gravity.START);
        tvLog.setPadding(dp(8), dp(8), dp(8), dp(8));
        tvLog.setBackgroundColor(Color.parseColor("#F3F4F6"));
        root.addView(tvLog);

        TextView foot = new TextView(this);
        foot.setTextSize(10);
        foot.setTextColor(Color.GRAY);
        foot.setPadding(0, dp(12), 0, 0);
        foot.setText("提示：手机和电脑在同一 WiFi 时，电脑浏览器访问 http://手机IP:控制端口/目标IP:端口 即可。"
                + "锁屏后请允许后台运行，否则转发会中断。");
        root.addView(foot);
        return scroll;
    }

    private EditText addField(LinearLayout parent, String label, String hint, boolean number) {
        TextView t = new TextView(this);
        t.setText(label);
        t.setTextSize(12);
        t.setPadding(0, dp(10), 0, dp(2));
        parent.addView(t);
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setTextSize(14);
        e.setSingleLine(true);
        parent.addView(e);
        return e;
    }

    private void load() {
        SharedPreferences sp = getSharedPreferences("meeko", MODE_PRIVATE);
        etNet.setText(sp.getString("net", ""));
        etSecret.setText(sp.getString("secret", ""));
        etPeer.setText(sp.getString("peer", ""));
        etPort.setText(String.valueOf(sp.getInt("port", 8666)));
    }

    private void save() {
        SharedPreferences sp = getSharedPreferences("meeko", MODE_PRIVATE);
        sp.edit()
                .putString("net", etNet.getText().toString().trim())
                .putString("secret", etSecret.getText().toString().trim())
                .putString("peer", etPeer.getText().toString().trim())
                .putInt("port", portValue())
                .apply();
    }

    private int portValue() {
        try {
            int p = Integer.parseInt(etPort.getText().toString().trim());
            if (p >= 1 && p <= 65535) return p;
        } catch (Exception ignored) {
        }
        return 8666;
    }

    private void toggle() {
        if (ProxyService.isRunning()) {
            Intent i = new Intent(this, ProxyService.class);
            i.setAction(ProxyService.ACTION_STOP);
            startService(i);
            return;
        }
        String net = etNet.getText().toString().trim();
        if (net.isEmpty()) {
            tvStatus.setText("请先填网络名称");
            return;
        }
        save();
        ProxyService.clearLogs();
        Intent i = new Intent(this, ProxyService.class);
        i.setAction(ProxyService.ACTION_START);
        i.putExtra(ProxyService.EXTRA_NET, net);
        i.putExtra(ProxyService.EXTRA_SECRET, etSecret.getText().toString().trim());
        i.putExtra(ProxyService.EXTRA_PEER, etPeer.getText().toString().trim());
        i.putExtra(ProxyService.EXTRA_PORT, portValue());
        if (Build.VERSION.SDK_INT >= 26) {
            startForegroundService(i);
        } else {
            startService(i);
        }
    }

    private String buildStatus() {
        if (!ProxyService.isRunning()) {
            return "状态：" + ProxyService.statusText();
        }
        String ip = ProxyService.lanIpText();
        String v = ProxyService.virtualIpText();
        int port = portValue();
        StringBuilder sb = new StringBuilder();
        sb.append("状态：运行中\n");
        sb.append("本机局域网：").append(ip).append("\n");
        if (!v.isEmpty()) sb.append("虚拟地址：").append(v).append("\n");
        int peers = ProxyService.peerCountText();
        if (peers > 0) sb.append("已连接节点：").append(peers).append("\n");
        sb.append("访问示例：http://").append(ip).append(':').append(port).append("/192.168.3.3:80");
        return sb.toString();
    }

    private void requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
        }
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacks(refresh);
        super.onDestroy();
    }
}
