package com.meeko.etproxy;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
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
 * 前台服务：为每一组网络拉起一个内置 easytier-core（无 TUN，只开 SOCKS5），
 * 再用本机 HTTP 代理把 /IP:端口/ 的请求按顺序经各实例的 SOCKS5 转发出去。
 * 带看门狗：内核掉线自动重启；被系统杀后由闹钟/JobScheduler 拉回（可开关）。
 */
public class ProxyService extends Service {

    public static final String ACTION_START = "com.meeko.etproxy.START";
    public static final String ACTION_STOP = "com.meeko.etproxy.STOP";
    public static final String ACTION_RESTART = "com.meeko.etproxy.RESTART";
    public static final String ACTION_START_FORWARD = "com.meeko.etproxy.START_FORWARD";
    public static final String ACTION_STOP_FORWARD = "com.meeko.etproxy.STOP_FORWARD";
    public static final String ACTION_RELOAD_FIXED = "com.meeko.etproxy.RELOAD_FIXED";

    private static final int NOTIFY_ID = 2001;
    private static final String CHANNEL = "meeko_proxy";
    private static final String CHANNEL_LOW = "meeko_keepalive";

    private static final Object LOCK = new Object();
    private static final List<String> LOGS = new ArrayList<>();
    private static final List<Session> SESSIONS = new ArrayList<>();
    private static final List<NetState> NET_STATES = new ArrayList<>();
    private static final List<PeerInfo> PEERS = new ArrayList<>();
    private static volatile String PEER_SIG = "";

    private static volatile boolean running = false;
    private static volatile boolean forwardOn = false;
    private static volatile String statusText = "已停止";
    private static volatile String lanIp = "127.0.0.1";
    private static volatile int ctrlPort = Profiles.DEFAULT_CTRL_PORT;

    private HttpProxy proxy;
    private PowerManager.WakeLock wakeLock;
    private WifiManager.WifiLock wifiLock;
    private Thread watchdog;

    /** 一组网络在内核里的运行态，供界面展示 */
    public static class NetState {
        public long id;
        public String name = "";
        public String virtualIp = "";
        public int peers = -1;
        /** 进程在跑（不代表已经入网，别再拿来显示「已连接」） */
        public boolean alive = false;
        /** 真正跟节点拉上了：peers>0 或已经分到虚拟 IP */
        public boolean online = false;
        /** stopped / starting / waiting / online / error */
        public String phase = "stopped";
        /** 本地 SOCKS5 是否已经监听 */
        public boolean socksReady = false;
        public int restarts = 0;
        public int rpcPort = 0;
        public String lastError = "";
        public long startedAt = 0;
    }

    /** 节点信息（来自内置 easytier-cli，和网页端看到的一样） */
    public static class PeerInfo {
        public String name = "";
        public String ipv4 = "";
        public String cost = "";
        public String proto = "";
        public String lat = "";
        public String loss = "";
        public String rx = "";
        public String tx = "";
        public String nat = "";
        public String version = "";
        public boolean local = false;
    }

    private static class Session {
        Profile profile;
        Process process;
        long lastStart;
        int restarts;
        long nextAttempt;
        boolean portWarned;
        /** 本次入网用不用 UDP；每失败一次翻转一次，不在一种协议上卡死 */
        boolean useUdp;
        /** 已经切换过几次 TCP/UDP */
        int protoSwitches;
        /** 内核“活着但不监听 SOCKS5”被重启过几次 */
        int hungKills;
        boolean dhcpWarned;
        boolean hungWarned;
    }

    public static boolean isRunning() {
        return running;
    }

    public static boolean isForwardOn() {
        return running && forwardOn;
    }

    public static String statusText() {
        return statusText;
    }

    public static String lanIpText() {
        return lanIp;
    }

    public static int ctrlPort() {
        return ctrlPort;
    }

    public static List<String> logs() {
        synchronized (LOCK) {
            return new ArrayList<>(LOGS);
        }
    }

    public static List<PeerInfo> peers() {
        synchronized (LOCK) {
            return new ArrayList<>(PEERS);
        }
    }

    public static String peerSignature() {
        return PEER_SIG;
    }

    public static List<NetState> states() {
        synchronized (LOCK) {
            List<NetState> out = new ArrayList<>();
            for (NetState s : NET_STATES) out.add(s);
            return out;
        }
    }

    /** 有几组真的入网了（不是「进程在跑」） */
    public static int onlineCount() {
        int n = 0;
        synchronized (LOCK) {
            for (NetState s : NET_STATES) if (s.online) n++;
        }
        return n;
    }

    /** 至少一组真的入网了 */
    public static boolean anyOnline() {
        return onlineCount() > 0;
    }

    /** 是否有内核进程在跑 */
    public static boolean anyAlive() {
        synchronized (LOCK) {
            for (NetState s : NET_STATES) if (s.alive) return true;
        }
        return false;
    }

    static void addLog(String line) {
        synchronized (LOCK) {
            String stamped = new java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US)
                    .format(new java.util.Date()) + "  " + line;
            LOGS.add(stamped);
            while (LOGS.size() > 400) LOGS.remove(0);
        }
    }

    /** 把日志追加到应用私有目录，方便用户复制或重启后回看 */
    private static void appendFileLog(Context c, String line) {
        try {
            File f = new File(c.getFilesDir(), "meeko.log");
            if (f.exists() && f.length() > 512 * 1024) {
                File old = new File(c.getFilesDir(), "meeko.old.log");
                if (old.exists()) old.delete();
                f.renameTo(old);
            }
            java.io.FileOutputStream fos = new java.io.FileOutputStream(f, true);
            fos.write((line + "\n").getBytes("UTF-8"));
            fos.close();
        } catch (Exception ignored) {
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
        String action = intent != null ? intent.getAction() : null;

        if (ACTION_STOP.equals(action)) {
            Profiles.setLastRunning(this, false);
            stopAll();
            KeepAliveJob.cancel(this);
            stopForeground(true);
            stopSelf();
            return START_NOT_STICKY;
        }

        startForegroundSafely();

        if (ACTION_START_FORWARD.equals(action)) {
            if (!running) {
                log("先启动 EasyTier，再开转发");
                notifyStatus(statusText);
                return START_STICKY;
            }
            startForwardInternal();
            return START_STICKY;
        }

        if (ACTION_STOP_FORWARD.equals(action)) {
            stopForwardInternal();
            return START_STICKY;
        }

        if (ACTION_RELOAD_FIXED.equals(action)) {
            if (proxy != null) {
                proxy.stopFixed();
                startFixedForwards();
            }
            return START_STICKY;
        }

        if (ACTION_RESTART.equals(action)) {
            log("收到重连指令");
            stopAll();
            startAll();
            return START_STICKY;
        }

        if (running && ACTION_START.equals(action) && intent != null && !intent.getBooleanExtra("force", false)) {
            return START_STICKY;
        }

        startAll();
        return START_STICKY;
    }

    private void log(String line) {
        addLog(line);
        appendFileLog(this, line);
    }

    private String binPathForProbe() {
        return new File(getApplicationInfo().nativeLibraryDir, "libeasytiercore.so").getAbsolutePath();
    }

    /** 内核查不到、端口不通这类问题，先把能自证的信息都打出来 */
    private void probeBinary(String binPath) {
        try {
            java.io.File f = new java.io.File(binPath);
            log("内置内核: " + binPath + " 存在=" + f.exists() + " 可执行=" + f.canExecute()
                    + " 大小=" + (f.exists() ? f.length() : 0));
        } catch (Exception e) {
            log("检查内核失败: " + e);
        }
        Process p = null;
        try {
            p = new ProcessBuilder(binPath, "--version").redirectErrorStream(true).start();
            java.io.BufferedReader r = new java.io.BufferedReader(new java.io.InputStreamReader(p.getInputStream()));
            String line = r.readLine();
            log("内核自检: " + (line == null ? "无输出" : line.trim()));
            p.waitFor();
        } catch (Exception e) {
            log("内核无法执行（" + e.getClass().getSimpleName() + ": " + e.getMessage()
                    + "），这通常是系统拒绝运行内置二进制，请把这段日志发给我");
        } finally {
            if (p != null) try {
                p.destroy();
            } catch (Exception ignored) {
            }
        }
    }

    /** Java 侧先试一次 TCP 连接，区分「手机网络到节点不通」还是「内核问题」；全部不通时把原因写进状态 */
    private boolean probePeers(Profile p, List<String> peers, NetState st) {
        if (peers.isEmpty()) return false;
        boolean anyOk = false;
        String lastFail = "";
        for (String u : peers) {
            String uri = u;
            int i = uri.indexOf("://");
            if (i > 0) uri = uri.substring(i + 3);
            int slash = uri.indexOf('/');
            if (slash >= 0) uri = uri.substring(0, slash);
            int c = uri.lastIndexOf(':');
            if (c <= 0) continue;
            String host = uri.substring(0, c);
            int port;
            try {
                port = Integer.parseInt(uri.substring(c + 1));
            } catch (Exception e) {
                continue;
            }
            long t0 = System.currentTimeMillis();
            java.net.Socket sock = new java.net.Socket();
            try {
                sock.connect(new java.net.InetSocketAddress(host, port), 3000);
                anyOk = true;
                log("[" + p.title() + "] 节点可达性 " + host + ":" + port + " OK（"
                        + (System.currentTimeMillis() - t0) + "ms）");
            } catch (Exception e) {
                lastFail = host + ":" + port + " " + e.getClass().getSimpleName();
                log("[" + p.title() + "] 节点可达性 " + host + ":" + port + " 失败（"
                        + e.getClass().getSimpleName() + "），若一直是失败，说明当前网络到该节点被拦，"
                        + "需要用 UDP / ws / wss 或换节点");
            } finally {
                try {
                    sock.close();
                } catch (Exception ignored) {
                }
            }
        }
        if (!anyOk && st != null && !lastFail.isEmpty()) {
            st.lastError = "节点地址连不上（" + lastFail + "），检查是否写错或被网络拦截";
        }
        return anyOk;
    }

    /**
     * 安卓上没有 /etc/resolv.conf，内核自带的域名解析经常 "resolve timeout"，
     * 这里先用系统 DNS 把节点域名解析成 IP，再交给内核。
     */
    String resolvePeer(String uri) {
        try {
            int i = uri.indexOf("://");
            String scheme = i > 0 ? uri.substring(0, i + 3) : "";
            String rest = i > 0 ? uri.substring(i + 3) : uri;
            int slash = rest.indexOf('/');
            String authority = slash >= 0 ? rest.substring(0, slash) : rest;
            String path = slash >= 0 ? rest.substring(slash) : "";
            String host = authority;
            String portPart = "";
            if (authority.startsWith("[")) {
                int e = authority.indexOf(']');
                if (e < 0) return uri;
                host = authority.substring(1, e);
                portPart = authority.substring(e + 1);
            } else {
                int c = authority.lastIndexOf(':');
                if (c > 0) {
                    host = authority.substring(0, c);
                    portPart = authority.substring(c);
                }
            }
            if (host.isEmpty()) return uri;
            // 已经是 IP 就不用解析
            if (host.matches("[0-9.]+") || host.contains(":")) return uri;
            java.net.InetAddress[] all = java.net.InetAddress.getAllByName(host);
            java.net.InetAddress pick = null;
            for (java.net.InetAddress a : all) {
                if (a instanceof java.net.Inet4Address) {
                    pick = a;
                    break;
                }
            }
            if (pick == null) pick = all[0];
            String ip = pick.getHostAddress();
            if (pick instanceof java.net.Inet6Address) ip = "[" + ip + "]";
            String out = scheme + ip + portPart + path;
            if (!out.equals(uri)) log("节点域名解析: " + uri + " -> " + out);
            return out;
        } catch (Exception e) {
            log("节点域名解析失败（" + uri + "）：" + e.getClass().getSimpleName()
                    + "，内核会自己再试一次");
            return uri;
        }
    }

    /** 端口是否没人占用（临时 bind 一下就关掉） */
    static boolean portFree(int port) {
        java.net.ServerSocket ss = null;
        try {
            ss = new java.net.ServerSocket();
            ss.setReuseAddress(true);
            ss.bind(new java.net.InetSocketAddress("0.0.0.0", port), 1);
            return true;
        } catch (Exception e) {
            return false;
        } finally {
            if (ss != null) try {
                ss.close();
            } catch (Exception ignored) {
            }
        }
    }

    /** 端口被自己监听成功才会是 true；用于判断内核是否真的起来了 */
    static boolean portOpen(int port) {
        java.net.Socket s = new java.net.Socket();
        try {
            s.connect(new java.net.InetSocketAddress("127.0.0.1", port), 1500);
            return true;
        } catch (Exception e) {
            return false;
        } finally {
            try {
                s.close();
            } catch (Exception ignored) {
            }
        }
    }

    /** 给界面「复制诊断」用：一次性把关键状态吐成文本 */
    public static String diagnostics(Context c) {
        StringBuilder sb = new StringBuilder();
        sb.append("EasyTier面板 诊断\n");
        sb.append("版本: ").append(UpdateManager.currentVersion(c)).append("\n");
        sb.append("控制端口: ").append(Profiles.ctrlPort(c)).append(" 运行中: ").append(running).append("\n");
        sb.append("局域网 IP: ").append(lanIp).append("\n");
        sb.append("状态: ").append(statusText).append("\n");
        sb.append("保活: ").append(Profiles.keepAlive(c)).append(" 自启: ").append(Profiles.autoStart(c)).append("\n");
        List<NetState> st = states();
        for (NetState s : st) {
            sb.append("- ").append(s.name).append(" 入网=").append(s.online)
                    .append(" 内核在跑=").append(s.alive)
                    .append(" 虚拟IP=").append(s.virtualIp.isEmpty() ? "无" : s.virtualIp)
                    .append(" 节点=").append(s.peers).append(" 重连=").append(s.restarts)
                    .append(" 阶段=").append(s.phase);
            if (!s.lastError.isEmpty()) sb.append(" 错误=").append(s.lastError);
            sb.append("\n");
        }
        synchronized (LOCK) {
            for (Session s : SESSIONS) {
                sb.append("  [进程] ").append(s.profile.title())
                        .append(" pid=").append(pidOf(s.process))
                        .append(" socks=").append(s.profile.socksPort)
                        .append(" 端口可连=").append(portOpen(s.profile.socksPort))
                        .append("\n");
            }
        }
        sb.append("--- 最近日志 ---\n");
        List<String> logs = logs();
        int from = Math.max(0, logs.size() - 40);
        for (int i = from; i < logs.size(); i++) sb.append(logs.get(i)).append('\n');
        return sb.toString();
    }

    private static String pidOf(Process p) {
        if (p == null) return "null";
        try {
            java.lang.reflect.Field f = p.getClass().getDeclaredField("pid");
            f.setAccessible(true);
            return String.valueOf(f.getInt(p));
        } catch (Exception e) {
            return "?";
        }
    }

    private void startAll() {
        running = false;
        stopWatchdog();
        if (proxy != null) {
            proxy.stop();
            proxy = null;
        }
        forwardOn = false;
        stopSessions();
        lanIp = detectLanIp();
        HttpProxy.lanIp = lanIp;
        ctrlPort = Profiles.ctrlPort(this);
        statusText = "启动中…";

        probeBinary(binPathForProbe());
        List<Profile> list = Profiles.enabled(this);
        log("本机局域网 IP: " + lanIp + " · 启用网络 " + list.size() + " 组 · 控制端口 " + ctrlPort);

        if (list.isEmpty()) {
            statusText = "没有启用中的网络组";
            log("请先添加并启用至少一组网络");
            notifyStatus(statusText);
            return;
        }
        if (ctrlPort <= 0 || ctrlPort > 65535) ctrlPort = Profiles.DEFAULT_CTRL_PORT;

        synchronized (LOCK) {
            NET_STATES.clear();
        }
        String binPath = new File(getApplicationInfo().nativeLibraryDir, "libeasytiercore.so").getAbsolutePath();
        if (!new File(binPath).exists()) {
            log("内核文件缺失: " + binPath);
            statusText = "内核缺失，安装包不完整";
            notifyStatus(statusText);
            return;
        }

        List<Session> created = new ArrayList<>();
        java.util.Set<Integer> usedPorts = new java.util.HashSet<>();
        for (Profile p0 : list) {
            Profile p = p0.copy();
            // 多组抢端口、或端口被别的 App/残留内核占用：先往后找空闲端口，实在没有才只出站
            if (p.listenPort > 0) {
                int base = p.listenPort;
                int candidate = base;
                boolean found = false;
                for (int k = 0; k < 10; k++) {
                    candidate = base + k;
                    if (candidate > 65535) break;
                    if (usedPorts.contains(candidate) || !portFree(candidate)) continue;
                    found = true;
                    break;
                }
                if (found) {
                    if (candidate != base) {
                        log("[" + p.title() + "] 监听端口 " + base + " 被占用，改用 " + candidate);
                    }
                    usedPorts.add(candidate);
                    p.listenPort = candidate;
                } else {
                    log("[" + p.title() + "] 监听端口 " + base + " 附近都被占用，本组改为仅出站（不影响访问别人）");
                    p.listenPort = 0;
                }
            }
            // SOCKS5 本地端口也顺手避让一下
            int guard = 0;
            while (!portFree(p.socksPort) && guard++ < 20) {
                p.socksPort++;
                if (p.socksPort > 65535) p.socksPort = 10800;
            }
            NetState st = new NetState();
            st.id = p.id;
            st.rpcPort = p.rpcPort;
            st.name = p.title();
            st.phase = LinkState.STARTING;
            st.startedAt = System.currentTimeMillis();
            synchronized (LOCK) {
                NET_STATES.add(st);
            }
            Session s = new Session();
            s.profile = p;
            created.add(s);
            launch(s, binPath, st);
        }
        synchronized (LOCK) {
            SESSIONS.clear();
            SESSIONS.addAll(created);
        }

        running = true;
        Profiles.setLastRunning(this, true);
        rebuildStatus();
        acquireLocks();
        startWatchdog();
        startPeerPoller();
        notifyStatus(statusText);
        KeepAliveJob.schedule(this);
        KeepAliveReceiver.schedule(this);
        log("EasyTier 已启动（转发需要单独点「启动转发」）");
        if (Profiles.lastForward(this)) startForwardInternal();
    }

    /** 只启动 HTTP 转发（依赖已经跑着的各个 SOCKS5 实例） */
    private void startForwardInternal() {
        if (proxy != null) {
            log("转发已经在运行");
            return;
        }
        // 控制端口可能在内核启动后被改过，这里现取一次
        ctrlPort = Profiles.ctrlPort(this);
        if (ctrlPort <= 0 || ctrlPort > 65535) ctrlPort = Profiles.DEFAULT_CTRL_PORT;
        List<Integer> ports = new ArrayList<>();
        List<Integer> backup = new ArrayList<>();
        synchronized (LOCK) {
            for (Session s : SESSIONS) {
                NetState st = null;
                for (NetState n : NET_STATES) if (n.id == s.profile.id) st = n;
                // 真正入网的组排前面：先走通的那条路，避免先卡在没连上的组上（每次 5 秒超时）
                if (st != null && st.online) ports.add(s.profile.socksPort);
                else backup.add(s.profile.socksPort);
            }
        }
        ports.addAll(backup);
        if (ports.isEmpty()) {
            log("转发启动失败：还没有运行的 EasyTier 内核");
            return;
        }
        int[] socksPorts = new int[ports.size()];
        for (int i = 0; i < ports.size(); i++) socksPorts[i] = ports.get(i);
        try {
            proxy = new HttpProxy(ctrlPort, socksPorts, ProxyService::addLog);
            proxy.start();
            forwardOn = true;
            Profiles.setLastForward(this, true);
            log("转发已启动: http://" + lanIp + ":" + ctrlPort + "/目标IP:端口");
            startFixedForwards();
            int online = onlineCount();
            if (online == 0) log("注意：当前 0 组入网，访问目标会报「路由不通」，等组网连上后自动可用");
            else log("当前 " + online + " 组已入网，转发可用");
            rebuildStatus();
        } catch (Exception e) {
            proxy = null;
            forwardOn = false;
            log("控制端口启动失败: " + e.getMessage()
                    + "（端口 " + ctrlPort + " 可能被占用，换一个再试）");
            notifyStatus(statusText);
        }
    }

    /** 启动用户在「转发设置」里手动加的固定端口转发（不会自动释放） */
    private void startFixedForwards() {
        if (proxy == null) return;
        for (String rule : Profiles.manualForwards(this)) {
            String[] p = rule.split("\\|");
            if (p.length != 3) continue;
            try {
                int local = Integer.parseInt(p[0].trim());
                String host = p[1].trim();
                int target = Integer.parseInt(p[2].trim());
                proxy.startFixed(host, target, local);
            } catch (Exception e) {
                log("手动转发 " + rule + " 启动失败: " + e.getMessage());
            }
        }
    }

    private void stopForwardInternal() {
        if (proxy != null) {
            try {
                proxy.stopFixed();
                proxy.stop();
            } catch (Exception ignored) {
            }
            proxy = null;
        }
        if (forwardOn) log("转发已停止（EasyTier 保持在线）");
        forwardOn = false;
        Profiles.setLastForward(this, false);
        rebuildStatus();
    }

    private void launch(Session s, String binPath, NetState st) {
        Profile p = s.profile;
        List<String> cmd = new ArrayList<>();
        cmd.add(binPath);
        cmd.add("--network-name");
        cmd.add(p.networkName.trim());
        if (p.secret != null && !p.secret.trim().isEmpty()) {
            cmd.add("--network-secret");
            cmd.add(p.secret.trim());
        }
        List<String> peers = p.peerList();
        String peerProblem = p.peerProblem();
        if (peerProblem != null) {
            log("[" + p.title() + "] 初始节点写错了，这一段被忽略：" + peerProblem);
            if (st != null) st.lastError = peerProblem;
        }
        if (peers.isEmpty() && p.peers != null && !p.peers.trim().isEmpty()) {
            log("[" + p.title() + "] 初始节点里没有能用的地址，本组只能等别人来连");
        } else if (peers.isEmpty()) {
            log("[" + p.title() + "] 没有填初始节点，只能等别人来连；连不上时先补一个可达的 节点:11010");
        }
        if (!peers.isEmpty()) {
            for (int i = 0; i < peers.size(); i++) peers.set(i, resolvePeer(peers.get(i)));
            if (s.useUdp) {
                for (int i = 0; i < peers.size(); i++) {
                    String u = peers.get(i);
                    if (u.startsWith("tcp://")) peers.set(i, "udp://" + u.substring(6));
                }
                log("[" + p.title() + "] 本次用 UDP 入网：" + String.join(",", peers));
            }
            cmd.add("--peers");
            cmd.add(String.join(",", peers));
        }
        cmd.add("--no-tun");
        cmd.add("true");
        cmd.add("--socks5");
        cmd.add(String.valueOf(p.socksPort));
        cmd.add("--rpc-portal");
        cmd.add("127.0.0.1:" + p.rpcPort);
        if (p.ipv4 != null && !p.ipv4.trim().isEmpty()) {
            cmd.add("--ipv4");
            cmd.add(p.ipv4.trim());
        } else {
            cmd.add("--dhcp");
            cmd.add("true");
        }
        List<String> subs = p.subnetList();
        if (!subs.isEmpty()) {
            List<String> fixed = new ArrayList<>();
            for (String sub : subs) {
                String n = normalizeCidr(sub);
                if (!n.equals(sub)) {
                    log("[" + p.title() + "] 子网代理 " + sub + " 主机位不是 0，已按网段改成 " + n);
                }
                fixed.add(n);
            }
            cmd.add("--proxy-networks");
            cmd.add(String.join(",", fixed));
        }
        if (p.listenPort > 0 && p.listenPort <= 65535) {
            cmd.add("--listeners");
            cmd.add("udp://0.0.0.0:" + p.listenPort + ",tcp://0.0.0.0:" + p.listenPort);
        }
        if (p.mtu > 0) {
            cmd.add("--mtu");
            cmd.add(String.valueOf(p.mtu));
        }
        cmd.add("--instance-name");
        cmd.add(sanitize(p.title()) + "-" + p.id);
        cmd.add("--hostname");
        cmd.add(sanitize(Build.MODEL));
        cmd.add("--multi-thread");
        cmd.add(String.valueOf(p.multiThread));
        if (p.privateMode) {
            cmd.add("--private-mode");
            cmd.add("true");
        }
        if (p.latencyFirst) {
            cmd.add("--latency-first");
            cmd.add("true");
        }
        if (!p.enableP2p) {
            cmd.add("--disable-p2p");
            cmd.add("true");
        }
        List<String> exits = exitNodeList(p.exitNodes);
        if (!exits.isEmpty()) {
            cmd.add("--exit-nodes");
            cmd.add(String.join(",", exits));
        }
        if (p.enableExitNode) {
            cmd.add("--enable-exit-node");
            cmd.add("true");
        }
        if (p.disableEncryption) {
            cmd.add("--disable-encryption");
            cmd.add("true");
        }
        if (p.p2pOnly) {
            cmd.add("--p2p-only");
            cmd.add("true");
        }

        log("[" + p.title() + "] 启动: " + String.join(" ", cmd));
        try {
            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.directory(getFilesDir());
            pb.redirectErrorStream(true);
            s.process = pb.start();
            s.lastStart = System.currentTimeMillis();
            s.portWarned = false;
            s.hungWarned = false;
            // 进程起来 != 已经入网。这里只记「进程在跑」，online/peers 由日志与 easytier-cli 决定
            st.alive = true;
            st.online = false;
            st.phase = LinkState.STARTING;
            st.startedAt = System.currentTimeMillis();
            st.socksReady = false;
            pipe(s, st);
            final List<String> probeList = new ArrayList<>(peers);
            if (!probeList.isEmpty() && !s.useUdp) {
                new Thread(() -> {
                    try {
                        probePeers(p, probeList, st);
                    } catch (Exception ignored) {
                    }
                }, "et-probe-" + p.id).start();
            }
        } catch (Exception e) {
            log("[" + p.title() + "] 内核启动失败: " + e);
            st.alive = false;
            st.online = false;
            st.phase = LinkState.ERROR;
            st.lastError = String.valueOf(e.getMessage());
        }
    }

    private void pipe(Session s, NetState st) {
        final Process proc = s.process;
        final Profile p = s.profile;
        Thread t = new Thread(() -> {
            try {
                BufferedReader r = new BufferedReader(new InputStreamReader(proc.getInputStream()));
                String line;
                while ((line = r.readLine()) != null) {
                    log("[" + p.title() + "] " + line);
                    parseLine(line, st);
                    if (line.contains("Address in use") && s.profile.listenPort > 0) {
                        s.profile.listenPort = 0;
                        log("[" + p.title() + "] 监听端口被占用，改为仅出站，马上重连");
                        try {
                            proc.destroy();
                        } catch (Exception ignored) {
                        }
                    }
                }
            } catch (Exception ignored) {
            }
            if (running) {
                st.alive = false;
                st.online = false;
                st.socksReady = false;
                st.phase = LinkState.STOPPED;
                log("[" + p.title() + "] 内核退出（看门狗会自动重连）");
                rebuildStatus();
            }
        }, "et-log-" + p.id);
        t.setDaemon(true);
        t.start();
    }

    private void parseLine(String line, NetState st) {
        try {
            if (line.contains("dhcp ip changed")) {
                int i = line.indexOf("new=Some(");
                if (i > 0) {
                    String s = line.substring(i + "new=Some(".length());
                    int j = s.indexOf('/');
                    st.virtualIp = j > 0 ? s.substring(0, j) : s;
                }
            } else if (line.contains("ipv4=")) {
                int k = line.indexOf("ipv4=");
                String s = line.substring(k + 5);
                int e = s.indexOf(' ');
                String v = e > 0 ? s.substring(0, e) : s;
                if (!v.isEmpty() && !st.virtualIp.equals(v)) st.virtualIp = v;
            }
            if (line.contains("peer added")) {
                st.peers = st.peers < 0 ? 1 : st.peers + 1;
            } else if (line.contains("peer removed")) {
                if (st.peers > 0) st.peers--;
            }
        } catch (Exception ignored) {
        }
    }

    private void startWatchdog() {
        stopWatchdog();
        watchdog = new Thread(() -> {
            String binPath = new File(getApplicationInfo().nativeLibraryDir, "libeasytiercore.so").getAbsolutePath();
            while (running) {
                try {
                    Thread.sleep(2000);
                } catch (InterruptedException e) {
                    return;
                }
                if (!running) return;
                List<Session> snapshot;
                synchronized (LOCK) {
                    snapshot = new ArrayList<>(SESSIONS);
                }
                long now = System.currentTimeMillis();
                for (Session s : snapshot) {
                    if (!running) return;
                    NetState st = stateOf(s.profile.id);
                    boolean alive = s.process != null && s.process.isAlive();
                    if (st != null) st.alive = alive;
                    long life = now - s.lastStart;

                    if (alive) {
                        boolean socksOk = portOpen(s.profile.socksPort);
                        if (st != null) st.socksReady = socksOk;
                        if (!s.portWarned && life > 6000 && !socksOk) {
                            s.portWarned = true;
                            log("[" + s.profile.title() + "] 进程在跑但本地 SOCKS5 " + s.profile.socksPort
                                    + " 没监听，内核可能没起来（看上面几行日志）");
                        }
                        // 进程活着但 45 秒都不监听：内核真卡住了，重启它（最多 3 次，别无限折腾）
                        if (!socksOk && life > 45000) {
                            if (s.hungKills >= 3) {
                                if (!s.hungWarned) {
                                    s.hungWarned = true;
                                    log("[" + s.profile.title() + "] 内核重启 3 次后 SOCKS5 " + s.profile.socksPort
                                            + " 还是没监听，先停在这里，看上面内核自己打的日志");
                                    if (st != null) st.lastError = "内核起不来：本地 SOCKS5 一直没监听";
                                }
                            } else {
                                s.hungKills++;
                                s.hungWarned = false;
                                log("[" + s.profile.title() + "] 45 秒没监听 SOCKS5，重启内核（第 " + s.hungKills + " 次）");
                                try {
                                    s.process.destroy();
                                } catch (Exception ignored) {
                                }
                                s.nextAttempt = now + 3000;
                                continue;
                            }
                        }

                        boolean online = st != null && st.peers > 0;
                        if (st != null) {
                            st.online = online;
                            if (online) {
                                st.phase = LinkState.ONLINE;
                                st.restarts = 0;
                                s.restarts = 0;
                                s.useUdp = false;
                                s.protoSwitches = 0;
                                s.hungKills = 0;
                                if (st.lastError.startsWith("节点地址连不上")) st.lastError = "";
                            } else if (!LinkState.ERROR.equals(st.phase)) {
                                st.phase = LinkState.phase(true, false, life);
                            }
                        }

                        // TCP 35s 还没 peer：换成 udp:// 再试；UDP 也不成就切回 TCP，最多来回 4 次
                        // （以前切到 UDP 就再也不回头，UDP 被封等于永久连不上）
                        if (!online && life > 35000 && s.protoSwitches < 4 && hasSwappablePeer(s.profile)) {
                            s.protoSwitches++;
                            s.useUdp = !s.useUdp;
                            log("[" + s.profile.title() + "] 35 秒没入网，改用 " + (s.useUdp ? "UDP" : "TCP")
                                    + " 重新连（第 " + s.protoSwitches + " 次切换）");
                            try {
                                s.process.destroy();
                            } catch (Exception ignored) {
                            }
                            s.nextAttempt = now + 2000;
                            continue;
                        }
                        if (!s.dhcpWarned && st != null && st.peers > 0 && st.virtualIp.isEmpty()
                                && life > 25000) {
                            s.dhcpWarned = true;
                            log("[" + s.profile.title() + "] 已连上 " + st.peers + " 个节点但没分配到虚拟IP，"
                                    + "可在网络组里手动填虚拟IP（如 10.0.0.6/24）再试");
                        }
                        // 一直连不上：把最可能的原因写进状态，界面直接显示，不用翻日志
                        if (!online && life > 30000 && st != null && s.restarts >= 3
                                && st.lastError.isEmpty()) {
                            st.lastError = s.profile.peerList().isEmpty()
                                    ? "没有可用的初始节点，只能等别人来连"
                                    : "节点一直没回应：地址可能写错、被网络拦截，或网络名称/密钥不对";
                        }
                        continue;
                    }

                    if (st != null) {
                        st.alive = false;
                        st.online = false;
                        st.socksReady = false;
                        if (!LinkState.ERROR.equals(st.phase)) st.phase = LinkState.STOPPED;
                    }
                    // 只有开了保活才自动重连；关了就给用户一个明确的状态
                    if (!Profiles.keepAlive(ProxyService.this)) {
                        if (st != null && st.lastError.isEmpty()) st.lastError = "内核已退出（保活已关闭，不会自动重连）";
                        continue;
                    }
                    if (now < s.nextAttempt) continue;
                    s.restarts++;
                    int backoff = (int) Math.min(30, 2 + s.restarts * 3);
                    s.nextAttempt = now + backoff * 1000L;
                    log("[重连] " + s.profile.title() + " 第 " + s.restarts + " 次重启，退避 " + backoff + "s");
                    launch(s, binPath, st != null ? st : new NetState());
                    if (st != null) st.restarts = s.restarts;
                }
                rebuildStatus();
            }
        }, "et-watchdog");
        watchdog.setDaemon(true);
        watchdog.start();
    }

    /**
     * EasyTier 要求子网代理写成网络地址（主机位必须为 0），
     * 192.168.0.1/24 会被内核直接拒绝，这里自动改写成 192.168.0.0/24。
     */
    static String normalizeCidr(String cidr) {
        String in = cidr == null ? "" : cidr.trim();
        int slash = in.indexOf('/');
        String ip = slash >= 0 ? in.substring(0, slash) : in;
        String prefixStr = slash >= 0 ? in.substring(slash + 1) : "";
        String[] parts = ip.split("\\.");
        if (parts.length != 4) return in;
        int[] v = new int[4];
        try {
            for (int i = 0; i < 4; i++) v[i] = Integer.parseInt(parts[i]);
        } catch (Exception e) {
            return in;
        }
        int prefix;
        try {
            prefix = prefixStr.isEmpty() ? -1 : Integer.parseInt(prefixStr);
        } catch (Exception e) {
            return in;
        }
        if (prefix < 0 || prefix > 32) return in;
        int mask;
        if (prefix == 0) mask = 0;
        else mask = 0xFFFFFFFF << (32 - prefix);
        long addr = ((long) v[0] << 24) | ((long) v[1] << 16) | ((long) v[2] << 8) | v[3];
        long masked = addr & mask & 0xFFFFFFFFL;
        return ((masked >>> 24) & 0xFF) + "." + ((masked >>> 16) & 0xFF) + "."
                + ((masked >>> 8) & 0xFF) + "." + (masked & 0xFF) + "/" + prefix;
    }

    /** 有没有能在 tcp/udp 之间互换的初始节点（ws/wss/quic 之类换不了） */
    private boolean hasSwappablePeer(Profile p) {
        for (String u : p.peerList()) {
            if (u.startsWith("tcp://") || u.startsWith("udp://")) return true;
        }
        return false;
    }

    private Thread peerPoller;

    /**
     * 单独的轮询线程：每隔几秒用内置 easytier-cli 问一次每个内核的真实 peer 列表。
     * 界面上的「已入网 / 未入网 / 几个节点 / 虚拟 IP」全部以这里的结果为准，
     * 而不是「进程活着就算连上」。
     */
    private void startPeerPoller() {
        stopPeerPoller();
        peerPoller = new Thread(() -> {
            while (running) {
                List<Session> snapshot;
                synchronized (LOCK) {
                    snapshot = new ArrayList<>(SESSIONS);
                }
                List<PeerInfo> merged = new ArrayList<>();
                for (Session s : snapshot) {
                    if (!running) return;
                    if (s.process == null || !s.process.isAlive()) continue;
                    // 内核刚起来那几秒先别问，避免启动期一堆 easytier-cli 抢 CPU
                    if (System.currentTimeMillis() - s.lastStart < 3000) continue;
                    List<PeerInfo> list = readPeers(s.profile.rpcPort);
                    if (list == null) continue;          // 内核还没准备好，下一轮再问
                    int remote = 0;
                    String localIp = "";
                    for (PeerInfo pi : list) {
                        if (pi.local) {
                            if (!pi.ipv4.isEmpty()) localIp = pi.ipv4;
                        } else {
                            remote++;
                        }
                    }
                    NetState st = stateOf(s.profile.id);
                    if (st != null) {
                        if (!localIp.isEmpty()) st.virtualIp = localIp;
                        st.peers = remote;
                        st.socksReady = portOpen(s.profile.socksPort);
                        // 只认「有对端」：自己的虚拟 IP 一启动就有，拿它当已连接就是误报
                        st.online = remote > 0;
                        if (st.online) {
                            st.phase = LinkState.ONLINE;
                        } else if (LinkState.ONLINE.equals(st.phase)) {
                            st.phase = LinkState.WAITING;
                        }
                    }
                    merged.addAll(list);
                }
                StringBuilder sig = new StringBuilder();
                for (PeerInfo pi : merged) {
                    sig.append(pi.name).append(pi.ipv4).append(pi.cost).append(pi.lat)
                            .append(pi.loss).append(pi.rx).append(pi.tx).append(pi.nat);
                }
                synchronized (LOCK) {
                    PEERS.clear();
                    PEERS.addAll(merged);
                    PEER_SIG = sig.toString();
                }
                rebuildStatus();
                try {
                    Thread.sleep(4000);
                } catch (InterruptedException e) {
                    return;
                }
            }
        }, "et-peer-poller");
        peerPoller.setDaemon(true);
        peerPoller.start();
    }

    private void stopPeerPoller() {
        Thread t = peerPoller;
        peerPoller = null;
        if (t != null) t.interrupt();
    }

    /** 调内置 easytier-cli 拿 peer 列表（含虚拟IP、主机名、路由、协议、延迟、上下行、丢包、NAT、版本） */
    private List<PeerInfo> readPeers(int rpcPort) {
        java.io.File cli = new java.io.File(getApplicationInfo().nativeLibraryDir, "libeasytiercli.so");
        if (!cli.exists()) {
            synchronized (LOCK) {
                if (PEER_SIG.isEmpty()) PEER_SIG = "缺少 easytier-cli";
            }
            return null;
        }
        Process p = null;
        String out = null;
        try {
            p = new ProcessBuilder(cli.getAbsolutePath(),
                    "-p", "127.0.0.1:" + rpcPort, "-o", "json", "peer")
                    .redirectErrorStream(true).start();
            final Process fp = p;
            Thread killer = new Thread(() -> {
                try {
                    Thread.sleep(5000);
                    fp.destroy();
                } catch (Exception ignored) {
                }
            });
            killer.setDaemon(true);
            killer.start();
            java.io.BufferedReader r = new java.io.BufferedReader(
                    new java.io.InputStreamReader(p.getInputStream()));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = r.readLine()) != null) sb.append(line).append('\n');
            out = sb.toString();
            p.waitFor();
        } catch (Exception e) {
            return null;
        } finally {
            if (p != null) try {
                p.destroy();
            } catch (Exception ignored) {
            }
        }
        if (out == null) return null;
        int lb = out.indexOf('[');
        int rb = out.lastIndexOf(']');
        if (lb < 0 || rb <= lb) return null;
        try {
            org.json.JSONArray arr = new org.json.JSONArray(out.substring(lb, rb + 1));
            List<PeerInfo> list = new ArrayList<>();
            for (int i = 0; i < arr.length(); i++) {
                org.json.JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                PeerInfo pi = new PeerInfo();
                pi.ipv4 = o.optString("ipv4", "");
                pi.name = o.optString("hostname", "");
                pi.cost = o.optString("cost", "");
                pi.proto = o.optString("tunnel_proto", "");
                pi.lat = o.optString("lat_ms", "");
                pi.loss = o.optString("loss_rate", "");
                pi.rx = o.optString("rx_bytes", "");
                pi.tx = o.optString("tx_bytes", "");
                pi.nat = o.optString("nat_type", "");
                pi.version = o.optString("version", "");
                pi.local = pi.cost.equalsIgnoreCase("Local");
                list.add(pi);
            }
            return list;
        } catch (Exception ignored) {
            return null;
        }
    }

    private NetState stateOf(long id) {
        synchronized (LOCK) {
            for (NetState s : NET_STATES) if (s.id == id) return s;
        }
        return null;
    }

    private void stopWatchdog() {
        Thread t = watchdog;
        watchdog = null;
        if (t != null) t.interrupt();
        stopPeerPoller();
    }

    /** 状态栏：只有真正入网才算「在线」，进程在跑但没入网会明说 */
    private void rebuildStatus() {
        if (!running) return;
        List<NetState> st = states();
        int aliveCount = 0;
        int online = 0;
        StringBuilder sb = new StringBuilder();
        for (NetState s : st) {
            if (s.alive) aliveCount++;
            if (s.online) online++;
            if (sb.length() > 0) sb.append(" · ");
            sb.append(s.name).append(s.online ? "✓" : (s.alive ? "…" : "×"));
            if (!s.virtualIp.isEmpty()) sb.append(" ").append(s.virtualIp);
            if (s.peers > 0) sb.append(" 节点").append(s.peers);
        }
        String fwd = forwardOn ? "转发开 " + lanIp + ":" + ctrlPort : "转发关";
        if (aliveCount == 0) {
            statusText = "内核未运行（0/" + st.size() + "）· " + fwd + " · 看日志找原因";
        } else if (online == 0) {
            statusText = "未入网（0/" + st.size() + " 组）· " + fwd + " · 节点没回应，看日志/节点信息";
        } else {
            statusText = online + "/" + st.size() + " 组已入网 · " + fwd
                    + (sb.length() > 0 ? " · " + sb : "");
        }
        notifyStatus(statusText);
    }

    @SuppressWarnings("deprecation")
    private void acquireLocks() {
        try {
            PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "meeko:proxy");
            wakeLock.setReferenceCounted(false);
            wakeLock.acquire();
        } catch (Exception e) {
            log("获取 CPU 锁失败: " + e.getMessage());
        }
        try {
            WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            wifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "meeko:wifi");
            wifiLock.acquire();
        } catch (Exception e) {
            log("获取 WiFi 锁失败: " + e.getMessage());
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

    private void stopSessions() {
        synchronized (LOCK) {
            for (Session s : SESSIONS) {
                if (s.process != null) {
                    try {
                        s.process.destroy();
                    } catch (Exception ignored) {
                    }
                }
            }
            SESSIONS.clear();
        }
    }

    private boolean reconnecting = false;

    private void stopAll() {
        stopAll(false);
    }

    private void stopAll(boolean quiet) {
        reconnecting = quiet;
        running = false;
        if (forwardOn) log("转发已停止");
        forwardOn = false;
        Profiles.setLastForward(this, false);
        stopWatchdog();
        if (proxy != null) {
            proxy.stop();
            proxy = null;
        }
        forwardOn = false;
        stopSessions();
        releaseLocks();
        // 停止 EasyTier 一并关掉 VPN：不依赖界面还在前台，服务被直接停止时也要释放 TUN
        try {
            Intent vi = new Intent(this, EtVpnService.class);
            vi.setAction(EtVpnService.ACTION_STOP);
            startService(vi);
        } catch (Exception ignored) {
        }
        statusText = "已停止";
        log("已停止");
        notifyStatus(statusText);
        synchronized (LOCK) {
            NET_STATES.clear();
            PEERS.clear();
            PEER_SIG = "";
        }
    }

    @Override
    public void onDestroy() {
        stopAll();
        super.onDestroy();
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        // 用户在最近任务里划掉 App：仍按保活开关决定是否拉回
        if (Profiles.lastRunning(this) && Profiles.keepAlive(this)) {
            KeepAliveReceiver.schedule(this, 3000);
        }
        super.onTaskRemoved(rootIntent);
    }

    private void startForegroundSafely() {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(CHANNEL, "转发服务", NotificationManager.IMPORTANCE_LOW);
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);
            NotificationChannel low = new NotificationChannel(CHANNEL_LOW, "保活提醒", NotificationManager.IMPORTANCE_MIN);
            nm.createNotificationChannel(low);
        }
        Notification n = buildNotification(statusText);
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIFY_ID, n, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        } else {
            startForeground(NOTIFY_ID, n);
        }
    }

    private Notification buildNotification(String text) {
        Intent open = new Intent(this, MainActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open,
                Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);

        Intent stop = new Intent(this, ProxyService.class).setAction(ACTION_STOP);
        PendingIntent ps = PendingIntent.getService(this, 1, stop,
                Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);

        Intent restart = new Intent(this, ProxyService.class).setAction(ACTION_RESTART);
        PendingIntent pr = PendingIntent.getService(this, 2, restart,
                Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);

        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL) : new Notification.Builder(this);
        b.setContentTitle("EasyTier面板" + (running ? " · 运行中" : " · 已停止"))
                .setContentText(text)
                .setSmallIcon(android.R.drawable.stat_sys_upload)
                .setOngoing(running)
                .setOnlyAlertOnce(true)
                .setContentIntent(pi)
                .setShowWhen(false);
        if (running) b.addAction(new Notification.Action.Builder(
                android.R.drawable.ic_menu_rotate, "重连", pr).build());
        b.addAction(new Notification.Action.Builder(
                android.R.drawable.ic_menu_close_clear_cancel, "停止", ps).build());
        return b.build();
    }

    private void notifyStatus(String text) {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            nm.notify(NOTIFY_ID, buildNotification(text));
        } catch (Exception ignored) {
        }
    }

    /** 出口节点参数只吃虚拟 IP，用户随手写的 tcp://x:port 也兼容成 IP */
    private static List<String> exitNodeList(String raw) {
        List<String> out = new ArrayList<>();
        if (raw == null) return out;
        for (String part : raw.split("[,，;；\\n\\s]+")) {
            String q = part.trim();
            if (q.isEmpty()) continue;
            q = q.replaceAll("^[A-Za-z0-9]+://", "");
            if (q.contains(":")) q = q.substring(0, q.indexOf(':'));
            if (!q.isEmpty() && q.matches("[0-9.]+")) out.add(q);
        }
        return out;
    }

    /** 把逗号/空格分隔的地址切成列表，缺协议的补默认协议 */
    private static List<String> splitList(String raw, String defaultScheme) {
        List<String> out = new ArrayList<>();
        if (raw == null) return out;
        for (String part : raw.split("[,，;；\\n\\s]+")) {
            String q = part.trim();
            if (q.isEmpty()) continue;
            if (!q.contains("://")) q = defaultScheme + q;
            out.add(q);
        }
        return out;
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
