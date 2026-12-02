package com.meeko.etproxy;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;

/**
 * 前台服务：拉起内置 easytier-core（无 TUN，只开 SOCKS5），并启动 HTTP 动态端口代理。
 */
public class ProxyService extends Service {

    public static final String ACTION_START = "com.meeko.etproxy.START";
    public static final String ACTION_STOP = "com.meeko.etproxy.STOP";
    public static final String EXTRA_NET = "network_name";
    public static final String EXTRA_SECRET = "network_secret";
    public static final String EXTRA_PEER = "peer";
    public static final String EXTRA_PORT = "ctrl_port";

    private static final int SOCKS_PORT = 1080;
    private static final int NOTIFY_ID = 2001;
    private static final String CHANNEL = "meeko_proxy";

    private static final Object LOCK = new Object();
    private static final List<String> LOGS = new ArrayList<>();
    private static volatile String statusText = "已停止";
    private static volatile boolean running = false;
    private static volatile String lanIp = "127.0.0.1";
    private static volatile String virtualIp = "";
    private static volatile int peerCount = -1;

    private Process etProcess;
    private HttpProxy proxy;
    private PowerManager.WakeLock wakeLock;
    private WifiManager.WifiLock wifiLock;

    public static boolean isRunning() {
        return running;
    }

    public static String statusText() {
        return statusText;
    }

    public static String lanIpText() {
        return lanIp;
    }

    public static String virtualIpText() {
        return virtualIp;
    }

    public static int peerCountText() {
        return peerCount;
    }

    public static List<String> logs() {
        synchronized (LOCK) {
            return new ArrayList<>(LOGS);
        }
    }

    private static void addLog(String line) {
        synchronized (LOCK) {
            LOGS.add(line);
            while (LOGS.size() > 300) LOGS.remove(0);
        }
    }

    public static void clearLogs() {
        synchronized (LOCK) {
            LOGS.clear();
        }
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            stopAll();
            stopSelf();
            return START_NOT_STICKY;
        }
        String net = intent != null ? intent.getStringExtra(EXTRA_NET) : null;
        String secret = intent != null ? intent.getStringExtra(EXTRA_SECRET) : null;
        String peer = intent != null ? intent.getStringExtra(EXTRA_PEER) : null;
        int port = intent != null ? intent.getIntExtra(EXTRA_PORT, 8666) : 8666;

        if (net == null) {
            SharedPreferences sp = getSharedPreferences("meeko", MODE_PRIVATE);
            net = sp.getString("net", "");
            secret = sp.getString("secret", "");
            peer = sp.getString("peer", "");
            port = sp.getInt("port", 8666);
        }

        startForegroundSafely();
        startAll(net, secret, peer, port);
        return START_STICKY;
    }

    private void startAll(String net, String secret, String peer, int port) {
        stopAll();
        lanIp = detectLanIp();
        HttpProxy.lanIp = lanIp;
        statusText = "启动中…";
        addLog("本机局域网 IP: " + lanIp);

        String binDir = getApplicationInfo().nativeLibraryDir;
        String binPath = new File(binDir, "libeasytiercore.so").getAbsolutePath();
        if (!new File(binPath).exists()) {
            // 32 位设备回退
            binPath = new File(binDir, "libeasytiercore.so").getAbsolutePath();
        }

        List<String> cmd = new ArrayList<>();
        cmd.add(binPath);
        cmd.add("--network-name");
        cmd.add(net);
        if (secret != null && !secret.isEmpty()) {
            cmd.add("--network-secret");
            cmd.add(secret);
        }
        if (peer != null && !peer.isEmpty()) {
            for (String p : peer.split(",")) {
                String q = p.trim();
                if (q.isEmpty()) continue;
                cmd.add("--peers");
                cmd.add(q.contains("://") ? q : "tcp://" + q);
            }
        }
        cmd.add("--no-tun");
        cmd.add("true");
        cmd.add("--ipv4");
        cmd.add("10.126.126.126");
        cmd.add("--socks5");
        cmd.add(String.valueOf(SOCKS_PORT));
        cmd.add("--listeners");
        cmd.add("udp://0.0.0.0:11010");
        cmd.add("--instance-name");
        cmd.add("meeko-android");
        cmd.add("--multi-thread");
        cmd.add("true");
        cmd.add("--hostname");
        cmd.add(sanitize(Build.MODEL));

        addLog("启动内核: " + String.join(" ", cmd));
        try {
            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.directory(getFilesDir());
            pb.redirectErrorStream(true);
            etProcess = pb.start();
        } catch (Exception e) {
            addLog("内核启动失败: " + e);
            statusText = "内核启动失败";
            return;
        }

        final Process p = etProcess;
        Thread reader = new Thread(() -> {
            BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream()));
            try {
                String line;
                while ((line = r.readLine()) != null) {
                    addLog(line);
                    parseLine(line);
                }
            } catch (Exception ignored) {
            }
            if (running) {
                statusText = "内核已退出";
                addLog("内核进程结束，请检查网络名称/密钥/节点是否正确");
            }
        }, "easytier-log");
        reader.setDaemon(true);
        reader.start();

        try {
            proxy = new HttpProxy(port, SOCKS_PORT, ProxyService::addLog);
            proxy.start();
        } catch (Exception e) {
            addLog("代理端口启动失败: " + e.getMessage());
            statusText = "控制端口 " + port + " 启动失败";
            return;
        }

        running = true;
        statusText = "运行中 · 控制端口 " + port + " · 局域网 " + lanIp;
        addLog("转发地址示例: http://" + lanIp + ":" + port + "/192.168.3.3:80");
        acquireLocks();
        notifyStatus(statusText);
    }

    private void parseLine(String line) {
        // 从内核日志里抓虚拟 IP 与邻居数量，用于界面展示
        if (line.contains("dhcp ip changed")) {
            int i = line.indexOf("new=Some(");
            if (i > 0) {
                String s = line.substring(i + "new=Some(".length());
                int j = s.indexOf('/');
                if (j > 0) virtualIp = s.substring(0, j);
            }
        } else if (line.contains("peer added")) {
            peerCount = peerCount < 0 ? 1 : peerCount + 1;
        }
        if (virtualIp.isEmpty()) {
            int k = line.indexOf("ipv4=");
            if (k > 0) {
                String s = line.substring(k + 5);
                int e = s.indexOf(' ');
                virtualIp = e > 0 ? s.substring(0, e) : s;
            }
        }
    }

    @SuppressWarnings("deprecation")
    private void acquireLocks() {
        try {
            PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "meeko:proxy");
            wakeLock.setReferenceCounted(false);
            wakeLock.acquire();
            WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            wifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "meeko:proxy");
            wifiLock.acquire();
        } catch (Exception e) {
            addLog("获取休眠锁失败: " + e.getMessage());
        }
    }

    private void releaseLocks() {
        try {
            if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        } catch (Exception ignored) {
        }
        try {
            if (wifiLock != null && wifiLock.isHeld()) wifiLock.release();
        } catch (Exception ignored) {
        }
        wakeLock = null;
        wifiLock = null;
    }

    private void stopAll() {
        running = false;
        if (proxy != null) {
            proxy.stop();
            proxy = null;
        }
        if (etProcess != null) {
            etProcess.destroy();
            etProcess = null;
        }
        releaseLocks();
        statusText = "已停止";
        addLog("已停止");
        virtualIp = "";
        peerCount = -1;
        notifyStatus(statusText);
    }

    @Override
    public void onDestroy() {
        stopAll();
        super.onDestroy();
    }

    private void startForegroundSafely() {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(CHANNEL, "转发服务", NotificationManager.IMPORTANCE_LOW);
            nm.createNotificationChannel(ch);
        }
        Intent open = new Intent(this, MainActivity.class);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open,
                Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
        Notification.Builder b = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(this, CHANNEL) : new Notification.Builder(this);
        b.setContentTitle("Meeko 转发运行中")
                .setContentText(statusText)
                .setSmallIcon(android.R.drawable.stat_sys_upload)
                .setOngoing(true)
                .setContentIntent(pi);
        startForeground(NOTIFY_ID, b.build());
    }

    private void notifyStatus(String text) {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            Notification.Builder b = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(this, CHANNEL) : new Notification.Builder(this);
            b.setContentTitle("Meeko 转发" + (running ? "运行中" : "已停止"))
                    .setContentText(text)
                    .setSmallIcon(android.R.drawable.stat_sys_upload)
                    .setOngoing(running);
            nm.notify(NOTIFY_ID, b.build());
        } catch (Exception ignored) {
        }
    }

    static String sanitize(String s) {
        if (s == null || s.isEmpty()) return "android";
        return s.replaceAll("[^A-Za-z0-9_.-]", "_");
    }

    /** 取本机局域网 IPv4，优先 192.168 / 10. / 172. 私网地址。 */
    public static String detectLanIp() {
        List<String> candidates = new ArrayList<>();
        try {
            Enumeration<NetworkInterface> nis = NetworkInterface.getNetworkInterfaces();
            while (nis != null && nis.hasMoreElements()) {
                NetworkInterface ni = nis.nextElement();
                if (!ni.isUp() || ni.isLoopback()) continue;
                String name = ni.getName() == null ? "" : ni.getName();
                if (name.startsWith("tun") || name.startsWith("utun") || name.contains("rmnet")) continue;
                Enumeration<InetAddress> addrs = ni.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress a = addrs.nextElement();
                    if (a instanceof Inet4Address && a.isSiteLocalAddress()) {
                        candidates.add(a.getHostAddress());
                    }
                }
            }
        } catch (Exception ignored) {
        }
        Collections.sort(candidates, (x, y) -> {
            int sx = score(x), sy = score(y);
            return sx != sy ? sy - sx : x.compareTo(y);
        });
        return candidates.isEmpty() ? "127.0.0.1" : candidates.get(0);
    }

    private static int score(String ip) {
        if (ip.startsWith("192.168.")) return 3;
        if (ip.startsWith("10.")) return 2;
        if (ip.startsWith("172.")) return 1;
        return 0;
    }
}
