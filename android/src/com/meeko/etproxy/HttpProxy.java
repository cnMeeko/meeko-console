package com.meeko.etproxy;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 动态端口代理：把 /目标IP:端口/路径 形式的请求，经 EasyTier 的 SOCKS5 隧道转发到虚拟网络里的目标。
 * <p>
 * 三种用法：
 * 1) 浏览器直接访问 http://<手机IP>:8666/192.168.3.3:80/xxx —— 前缀形式；
 * 2) 把手机设为电脑的 HTTP 代理（IP:8666），访问任意网址 —— 绝对 URI 形式；
 * 3) CONNECT 隧道（HTTPS）。
 */
public class HttpProxy {

    public interface Log {
        void log(String line);
    }

    /** 手机当前局域网 IP，服务启动时写入，用于提示与跳转地址 */
    public static volatile String lanIp = "127.0.0.1";

    private static final Charset LATIN1 = Charset.forName("ISO-8859-1");
    private static final Pattern HOSTPORT = Pattern.compile("^[A-Za-z0-9._\\-]+(:[0-9]{1,5})?$");

    private final int port;
    private final int[] socksPorts;
    private final Log log;
    private volatile ServerSocket server;
    private volatile boolean running;
    private final List<ServerSocket> fixedServers = new ArrayList<>();

    /** 临时端口转发：本机 40000-50000 随机端口 → EasyTier 网络里的 host:targetPort，空闲超时自动释放 */
    private static final int TEMP_PORT_MIN = 40000;
    private static final int TEMP_PORT_MAX = 50000;
    private final Map<String, TempFwd> temps = new LinkedHashMap<>();
    private final java.util.Random tempRand = new java.util.Random();
    private Thread sweeper;

    /** 一条临时转发映射的运行态 */
    private static class TempFwd {
        final String host;
        final int targetPort;
        final int localPort;
        final ServerSocket ss;
        volatile long lastActive;
        volatile int active;
        volatile boolean dead;

        TempFwd(String host, int targetPort, int localPort, ServerSocket ss) {
            this.host = host;
            this.targetPort = targetPort;
            this.localPort = localPort;
            this.ss = ss;
            this.lastActive = System.currentTimeMillis();
        }
    }

    public HttpProxy(int port, int socksPort, Log log) {
        this(port, new int[]{socksPort}, log);
    }

    /** 多条网络时按顺序尝试每个 EasyTier 实例的 SOCKS5 端口，谁先连上就用谁。 */
    public HttpProxy(int port, int[] socksPorts, Log log) {
        this.port = port;
        this.socksPorts = socksPorts == null ? new int[0] : socksPorts;
        this.log = log;
    }

    public synchronized void start() throws IOException {
        if (running) return;
        ServerSocket ss = new ServerSocket();
        ss.setReuseAddress(true);
        ss.bind(new InetSocketAddress("0.0.0.0", port), 100);
        server = ss;
        running = true;
        Thread t = new Thread(() -> {
            log.log("控制端口已监听 0.0.0.0:" + port);
            while (running) {
                try {
                    final Socket s = ss.accept();
                    Thread h = new Thread(() -> handle(s));
                    h.setDaemon(true);
                    h.start();
                } catch (IOException e) {
                    if (running) log.log("accept 失败: " + e.getMessage());
                }
            }
        }, "http-proxy-accept");
        t.start();
        startTempSweeper();
    }

    public synchronized void stop() {
        running = false;
        if (sweeper != null) {
            sweeper.interrupt();
            sweeper = null;
        }
        for (TempFwd t : new ArrayList<>(temps.values())) removeTemp(t);
        try {
            if (server != null) server.close();
        } catch (IOException ignored) {
        }
        server = null;
    }

    public boolean isRunning() {
        return running;
    }

    private static final int IDLE_MS = 300_000;

    /** 手动（固定）端口转发：本机 localPort → EasyTier 网络里的 host:targetPort，不会自动释放。 */
    public synchronized void startFixed(final String host, final int targetPort, final int localPort) throws IOException {
        ServerSocket ss = new ServerSocket();
        ss.setReuseAddress(true);
        ss.bind(new InetSocketAddress("0.0.0.0", localPort), 50);
        fixedServers.add(ss);
        log.log("手动转发已监听 0.0.0.0:" + localPort + " → " + host + ":" + targetPort + "（固定）");
        Thread t = new Thread(() -> {
            while (running && !ss.isClosed()) {
                try {
                    final Socket c = ss.accept();
                    Thread h = new Thread(() -> fixedHandle(c, host, targetPort, localPort));
                    h.setDaemon(true);
                    h.start();
                } catch (IOException e) {
                    if (!ss.isClosed()) log.log("手动转发 accept 失败: " + e.getMessage());
                }
            }
        }, "fixed-fwd-" + localPort);
        t.setDaemon(true);
        t.start();
    }

    public synchronized void stopFixed() {
        for (ServerSocket ss : fixedServers) {
            try {
                ss.close();
            } catch (IOException ignored) {
            }
        }
        if (!fixedServers.isEmpty()) log.log("手动转发已停止（" + fixedServers.size() + " 条）");
        fixedServers.clear();
    }

    // ---------- 临时端口转发（40000-50000，空闲 5 分钟释放） ----------

    /** 确保到 host:targetPort 的临时本地端口已存在；返回分配到的本地端口。 */
    public synchronized int ensureTemp(String host, int targetPort) throws IOException {
        String key = host + ":" + targetPort;
        TempFwd old = temps.get(key);
        if (old != null && !old.dead) {
            old.lastActive = System.currentTimeMillis();
            return old.localPort;
        }
        IOException last = null;
        for (int attempt = 0; attempt < 200; attempt++) {
            int candidate = TEMP_PORT_MIN + tempRand.nextInt(TEMP_PORT_MAX - TEMP_PORT_MIN + 1);
            ServerSocket ss = new ServerSocket();
            ss.setReuseAddress(true);
            try {
                ss.bind(new InetSocketAddress("0.0.0.0", candidate), 50);
            } catch (IOException e) {
                closeQuietlySocket(ss);
                last = e;
                continue;
            }
            TempFwd t = new TempFwd(host, targetPort, candidate, ss);
            temps.put(key, t);
            launchTemp(t);
            log.log("临时转发已监听 0.0.0.0:" + candidate + " → " + host + ":" + targetPort
                    + "（临时，空闲 5 分钟释放）");
            return candidate;
        }
        throw new IOException("40000-50000 临时端口均被占用", last);
    }

    private void launchTemp(final TempFwd t) {
        Thread th = new Thread(() -> {
            while (running && !t.ss.isClosed()) {
                try {
                    final Socket c = t.ss.accept();
                    t.active++;
                    Thread h = new Thread(() -> tempHandle(t, c));
                    h.setDaemon(true);
                    h.start();
                } catch (IOException e) {
                    if (!t.ss.isClosed()) log.log("临时转发 accept 失败: " + e.getMessage());
                }
            }
        }, "temp-fwd-" + t.localPort);
        th.setDaemon(true);
        th.start();
    }

    private void tempHandle(TempFwd t, Socket client) {
        Socket upstream = null;
        try {
            client.setSoTimeout(IDLE_MS);
            upstream = connect(t.host, t.targetPort);
            upstream.setSoTimeout(IDLE_MS);
            t.lastActive = System.currentTimeMillis();
            log.log("临时转发 " + t.localPort + " → " + t.host + ":" + t.targetPort + " 已连接");
            pumpBoth(client, upstream);
        } catch (IOException e) {
            log.log("临时转发 " + t.localPort + " → " + t.host + ":" + t.targetPort + " 失败: " + e.getMessage());
        } finally {
            closeQuietly(upstream);
            closeQuietly(client);
            synchronized (this) {
                t.active--;
                t.lastActive = System.currentTimeMillis();
            }
        }
    }

    private void startTempSweeper() {
        sweeper = new Thread(() -> {
            while (running) {
                try {
                    Thread.sleep(30_000);
                } catch (InterruptedException ignored) {
                    return;
                }
                long now = System.currentTimeMillis();
                List<TempFwd> expired = new ArrayList<>();
                synchronized (this) {
                    for (TempFwd t : temps.values()) {
                        if (t.active <= 0 && now - t.lastActive > IDLE_MS) expired.add(t);
                    }
                    for (TempFwd t : expired) removeTemp(t);
                }
                for (TempFwd t : expired) {
                    log.log("临时转发 " + t.localPort + " 空闲超时已释放 → " + t.host + ":" + t.targetPort);
                }
            }
        }, "temp-fwd-sweeper");
        sweeper.setDaemon(true);
        sweeper.start();
    }

    private synchronized void removeTemp(TempFwd t) {
        if (t == null || t.dead) return;
        t.dead = true;
        closeQuietlySocket(t.ss);
        for (java.util.Iterator<TempFwd> it = temps.values().iterator(); it.hasNext(); ) {
            if (it.next() == t) it.remove();
        }
    }

    /** 当前临时映射的 HTML 摘要，供控制端口首页 / 跳转页展示。 */
    public synchronized String tempSummaryHtml() {
        if (temps.isEmpty()) return "";
        StringBuilder sb = new StringBuilder("<p>临时本地端口（空闲 5 分钟释放）：</p><ul>");
        for (TempFwd t : temps.values()) {
            sb.append("<li><code>127.0.0.1:").append(t.localPort)
              .append("</code> → ").append(t.host).append(':').append(t.targetPort)
              .append("（局域网也可用 <code>").append(lanIp).append(':').append(t.localPort).append("</code>）</li>");
        }
        sb.append("</ul>");
        return sb.toString();
    }

    private static void closeQuietlySocket(ServerSocket s) {
        if (s == null) return;
        try {
            s.close();
        } catch (IOException ignored) {
        }
    }

    private void fixedHandle(Socket client, String host, int targetPort, int localPort) {
        Socket upstream = null;
        try {
            client.setSoTimeout(0);
            upstream = connect(host, targetPort);
            log.log("手动转发 " + localPort + " → " + host + ":" + targetPort + " 已连接");
            pumpBoth(client, upstream);
        } catch (IOException e) {
            log.log("手动转发 " + localPort + " → " + host + ":" + targetPort + " 失败: " + e.getMessage());
        } finally {
            closeQuietly(upstream);
            closeQuietly(client);
        }
    }

    /** CONNECT 隧道的空闲超时版本：5 分钟没有任何数据就释放。 */
    private void tunnel(final Socket a, final Socket b, final String target) {
        Thread down = new Thread(() -> {
            try {
                pipeIdle(b.getInputStream(), a.getOutputStream(), a, b, target);
            } catch (IOException ignored) {
            }
        });
        down.setDaemon(true);
        down.start();
        try {
            pipeIdle(a.getInputStream(), b.getOutputStream(), a, b, target);
        } catch (IOException ignored) {
        }
        try {
            down.join(3000);
        } catch (InterruptedException ignored) {
        }
    }

    private void pipeIdle(InputStream in, OutputStream out, Socket a, Socket b, String target) throws IOException {
        byte[] buf = new byte[16384];
        int n;
        try {
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                out.flush();
            }
        } catch (java.net.SocketTimeoutException e) {
            log.log("自动转发 " + target + " 空闲超过 5 分钟，已释放");
            closeQuietly(a);
            closeQuietly(b);
        }
    }

    private void handle(Socket client) {
        Socket upstream = null;
        try {
            client.setSoTimeout(30000);
            InputStream cin = new BufferedInputStream(client.getInputStream());
            OutputStream cout = new BufferedOutputStream(client.getOutputStream());

            String requestLine = readLine(cin);
            if (requestLine == null || requestLine.isEmpty()) {
                client.close();
                return;
            }
            String[] parts = requestLine.split(" ");
            if (parts.length < 3) {
                writeSimple(cout, 400, "Bad Request");
                return;
            }
            String method = parts[0];
            String target = parts[1];

            // 读取请求头
            Map<String, List<String>> headers = new LinkedHashMap<>();
            String line;
            while ((line = readLine(cin)) != null && !line.isEmpty()) {
                int idx = line.indexOf(':');
                if (idx <= 0) continue;
                String name = line.substring(0, idx).trim();
                String value = line.substring(idx + 1).trim();
                List<String> list = headers.get(name);
                if (list == null) {
                    list = new ArrayList<>();
                    headers.put(name, list);
                }
                list.add(value);
            }

            if ("CONNECT".equalsIgnoreCase(method)) {
                String[] hp = splitHostPort(target, 443);
                upstream = connect(hp[0], Integer.parseInt(hp[1]));
                cout.write("HTTP/1.1 200 Connection Established\r\n\r\n".getBytes(LATIN1));
                cout.flush();
                // 自动转发隧道：空闲 5 分钟自动释放，避免长期占用内核映射
                try {
                    client.setSoTimeout(IDLE_MS);
                    upstream.setSoTimeout(IDLE_MS);
                } catch (IOException ignored) {
                }
                tunnel(client, upstream, hp[0] + ":" + hp[1]);
                return;
            }

            // 解析目标
            String host;
            int targetPort;
            String path;
            boolean prefixMode;

            if (target.startsWith("http://") || target.startsWith("https://")) {
                String rest = target.substring(target.indexOf("://") + 3);
                int slash = rest.indexOf('/');
                String hostport = slash >= 0 ? rest.substring(0, slash) : rest;
                path = slash >= 0 ? rest.substring(slash) : "/";
                String[] hp = splitHostPort(hostport, 80);
                host = hp[0];
                targetPort = Integer.parseInt(hp[1]);
                prefixMode = false;
            } else if (target.startsWith("/")) {
                String p = target.substring(1);
                String hostport;
                int slash = p.indexOf('/');
                boolean hadSlash = slash >= 0;
                if (hadSlash) {
                    hostport = p.substring(0, slash);
                    path = p.substring(slash);
                } else {
                    hostport = p;
                    path = "/";
                }
                if (hostport.isEmpty()) {
                    // 根路径：给出使用说明 + 当前临时端口映射
                    String ip = HttpProxy.lanIp;
                    writeSimple(cout, 200, helpPage(ip) + tempSummaryHtml());
                    return;
                }
                if (!HOSTPORT.matcher(hostport).matches()) {
                    writeSimple(cout, 400, "目标格式应为 /IP:端口/路径，例如 /" + HttpProxy.lanIp + ":8666/192.168.3.3:80");
                    return;
                }
                String[] hp = splitHostPort(hostport, 80);
                host = hp[0];
                targetPort = Integer.parseInt(hp[1]);
                prefixMode = true;
                if (!hadSlash) {
                    // 为该目标分配一个 40000-50000 的临时本地端口：访问 127.0.0.1:临时端口 即经 EasyTier(P2P) 到 host:targetPort
                    String ip = HttpProxy.lanIp;
                    String loc = "http://" + ip + ":" + port + "/" + hostport + "/";
                    int tempPort = -1;
                    try {
                        tempPort = ensureTemp(host, targetPort);
                    } catch (Exception e) {
                        log.log("临时端口分配失败: " + e.getMessage());
                    }
                    StringBuilder bodyHtml = new StringBuilder();
                    bodyHtml.append("正在跳转 <a href=\"").append(loc).append("\">").append(loc).append("</a>");
                    if (tempPort > 0) {
                        bodyHtml.append("<br>临时本地端口：<code>127.0.0.1:").append(tempPort)
                                .append("</code> → ").append(host).append(':').append(targetPort)
                                .append("（局域网用 <code>").append(ip).append(':').append(tempPort).append("</code>，空闲 5 分钟释放）");
                    }
                    byte[] body = bodyHtml.toString().getBytes(Charset.forName("UTF-8"));
                    cout.write(("HTTP/1.1 302 Found\r\nLocation: " + loc + "\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: "
                            + body.length + "\r\nConnection: close\r\n\r\n").getBytes(LATIN1));
                    cout.write(body);
                    cout.flush();
                    return;
                }
            } else {
                writeSimple(cout, 400, "不认识的请求目标: " + target);
                return;
            }

            // 前缀方式访问的目标：顺带确保临时本地端口映射存在（绝对 URI / CONNECT 代理模式不占临时端口）
            if (prefixMode) {
                try {
                    ensureTemp(host, targetPort);
                } catch (Exception e) {
                    log.log("临时端口分配失败: " + e.getMessage());
                }
            }
            upstream = connect(host, targetPort);

            StringBuilder sb = new StringBuilder();
            sb.append(method).append(' ').append(path).append(" HTTP/1.1\r\n");
            boolean hostSet = false;
            for (Map.Entry<String, List<String>> e : headers.entrySet()) {
                String name = e.getKey();
                String lower = name.toLowerCase();
                if (lower.equals("proxy-connection") || lower.equals("connection") || lower.equals("keep-alive")) continue;
                if (lower.equals("host")) continue;
                for (String v : e.getValue()) {
                    sb.append(name).append(": ").append(v).append("\r\n");
                }
            }
            sb.append("Host: ").append(host).append(':').append(targetPort).append("\r\n");
            sb.append("Connection: close\r\n\r\n");
            hostSet = true;

            OutputStream uout = new BufferedOutputStream(upstream.getOutputStream());
            uout.write(sb.toString().getBytes(LATIN1));
            uout.flush();

            // 响应头 + 响应体原样转发，prefix 模式改写 Location
            InputStream uin = new BufferedInputStream(upstream.getInputStream());
            StringBuilder rhead = new StringBuilder();
            String status = readLine(uin);
            if (status == null) {
                writeSimple(cout, 502, "隧道内目标无响应");
                return;
            }
            rhead.append(status).append("\r\n");
            while ((line = readLine(uin)) != null && !line.isEmpty()) {
                if (prefixMode && line.toLowerCase().startsWith("location:")) {
                    String value = line.substring(9).trim();
                    String rewritten = rewriteLocation(value, host, targetPort);
                    rhead.append("Location: ").append(rewritten).append("\r\n");
                    continue;
                }
                rhead.append(line).append("\r\n");
            }
            rhead.append("Connection: close\r\n\r\n");
            cout.write(rhead.toString().getBytes(LATIN1));
            cout.flush();

            // 请求体（若有）与响应体同时搬
            pumpBoth(client, upstream, cin, uin, cout);
        } catch (IOException e) {
            try {
                OutputStream o = client.getOutputStream();
                writeSimple(o, 502, "转发失败: " + e.getMessage());
            } catch (IOException ignored) {
            }
            log.log("转发失败: " + e.getMessage());
        } catch (Throwable t) {
            log.log("转发异常: " + t);
        } finally {
            closeQuietly(upstream);
            closeQuietly(client);
        }
    }

    /** 把上游的绝对跳转地址改写成「前缀 + 目标」形式，供浏览器经本机再跳一次。 */
    private String rewriteLocation(String value, String host, int targetPort) {
        String schemePrefix = "http://" + host + ":" + targetPort;
        String shortPrefix = "http://" + host;
        String rest = null;
        if (value.startsWith(schemePrefix)) {
            rest = value.substring(schemePrefix.length());
        } else if (targetPort == 80 && value.startsWith(shortPrefix + "/")) {
            rest = value.substring(shortPrefix.length());
        }
        if (rest != null) {
            String hostport = host + ":" + targetPort;
            if (rest.isEmpty()) rest = "/";
            return "/" + hostport + (rest.startsWith("/") ? rest : "/" + rest);
        }
        return value;
    }

    /** 通过 EasyTier 的 SOCKS5 建立到目标的 TCP 连接；socksPort<=0 时直连。 */
    public Socket connect(String host, int port) throws IOException {
        if (socksPorts.length == 0) return direct(host, port);
        IOException last = null;
        // 组网刚连上时内核的路由表还没收敛，code=6/3/4 多见，先等一秒再重试一次
        for (int attempt = 0; attempt < 2; attempt++) {
            for (int sp : socksPorts) {
                if (sp <= 0) continue;
                try {
                    Socket s = socksConnect(sp, host, port);
                    log.log("经 SOCKS5 " + sp + " 连上 " + host + ":" + port);
                    return s;
                } catch (IOException e) {
                    last = e;
                    // 对端明确拒绝（端口没开）换别的网络组也一样，直接报错，别让浏览器干等
                    if (e.getMessage() != null && e.getMessage().contains("code=5")) {
                        throw new IOException("目标 " + host + ":" + port + " 拒绝连接（该端口没开）", e);
                    }
                }
            }
            if (attempt == 0 && last != null && isRouteNotReady(last.getMessage())) {
                try {
                    Thread.sleep(1000);
                } catch (InterruptedException ignored) {
                }
                continue;
            }
            break;
        }
        if (last != null) throw last;
        return direct(host, port);
    }

    private static boolean isRouteNotReady(String msg) {
        if (msg == null) return false;
        return msg.contains("code=3") || msg.contains("code=4") || msg.contains("code=6")
                || msg.contains("未监听");
    }

    private Socket socksConnect(int socksPort, String host, int port) throws IOException {
        Socket s = new Socket();
        try {
            s.connect(new InetSocketAddress("127.0.0.1", socksPort), 5000);
        } catch (IOException e) {
            throw new IOException("本地 SOCKS5 " + socksPort + " 未监听（内核没起来或还在连）");
        }
        s.setSoTimeout(15000);
        InputStream in = s.getInputStream();
        OutputStream out = s.getOutputStream();
        out.write(new byte[]{5, 1, 0});
        out.flush();
        byte[] resp = new byte[2];
        readFully(in, resp);
        if (resp[0] != 5 || resp[1] != 0) throw new IOException("SOCKS5 协商失败");

        // 关键：IP 字面量必须用 ATYP=1/4 直接发地址。
        // 之前一律按域名(ATYP=3)发，内核会拿系统 DNS 去"解析" 192.168.x.x，
        // 安卓又没有 resolv.conf，于是被内核回 code=6 / 连接被拒。
        byte[] addr;
        int atyp;
        if (isIpv4(host)) {
            atyp = 1;
            addr = ipv4Bytes(host);
        } else if (host.contains(":") && !host.contains("/")) {
            java.net.InetAddress a = java.net.InetAddress.getByName(host);
            if (a instanceof java.net.Inet4Address) {
                atyp = 1;
                addr = a.getAddress();
            } else {
                atyp = 4;
                addr = a.getAddress();
            }
        } else {
            // 域名先在本机解析成 IPv4，避免内核再去读不存在的 resolv.conf
            try {
                java.net.InetAddress a = java.net.InetAddress.getByName(host);
                if (a instanceof java.net.Inet4Address) {
                    atyp = 1;
                    addr = a.getAddress();
                } else {
                    atyp = 4;
                    addr = a.getAddress();
                }
            } catch (Exception e) {
                atyp = 3;
                addr = host.getBytes(LATIN1);
            }
        }
        int addrLen = atyp == 1 ? 4 : (atyp == 4 ? 16 : (1 + addr.length));
        byte[] req = new byte[4 + addrLen + 2];
        req[0] = 5;
        req[1] = 1;
        req[2] = 0;
        req[3] = (byte) atyp;
        if (atyp == 3) {
            req[4] = (byte) addr.length;
            System.arraycopy(addr, 0, req, 5, addr.length);
        } else {
            System.arraycopy(addr, 0, req, 4, addr.length);
        }
        req[req.length - 2] = (byte) ((port >> 8) & 0xff);
        req[req.length - 1] = (byte) (port & 0xff);
        out.write(req);
        out.flush();
        byte[] r4 = new byte[4];
        readFully(in, r4);
        if (r4[1] != 0) {
            String why;
            switch (r4[1]) {
                case 2: why = "规则不允许"; break;
                case 3: why = "网络不可达（EasyTier 还没连上对方网络）"; break;
                case 4: why = "主机不可达（目标不在这个虚拟网络里）"; break;
                case 5: why = "对端拒绝连接（目标端口没开）"; break;
                case 6: why = "路由不通：组网可能还没连上对端节点，或对端没导出该网段"; break;
                case 7: why = "内核不支持该命令"; break;
                case 8: why = "地址类型不支持"; break;
                default: why = "未知原因";
            }
            throw new IOException("SOCKS5 " + host + ":" + port + " 失败，code=" + r4[1]
                    + "（" + why + "，端口 " + socksPort + "）");
        }
        int ratyp = r4[3];
        if (ratyp == 1) {
            readFully(in, new byte[4 + 2]);
        } else if (ratyp == 3) {
            int len = in.read();
            if (len < 0) throw new IOException("SOCKS5 响应截断");
            readFully(in, new byte[len + 2]);
        } else {
            readFully(in, new byte[16 + 2]);
        }
        s.setSoTimeout(0);
        return s;
    }

    private static boolean isIpv4(String h) {
        String[] p = h.split("\\.");
        if (p.length != 4) return false;
        for (String x : p) {
            try {
                int v = Integer.parseInt(x);
                if (v < 0 || v > 255) return false;
            } catch (Exception e) {
                return false;
            }
        }
        return true;
    }

    private static byte[] ipv4Bytes(String h) {
        String[] p = h.split("\\.");
        return new byte[]{(byte) Integer.parseInt(p[0]), (byte) Integer.parseInt(p[1]),
                (byte) Integer.parseInt(p[2]), (byte) Integer.parseInt(p[3])};
    }

    private Socket direct(String host, int port) throws IOException {
        Socket s = new Socket();
        s.connect(new InetSocketAddress(host, port), 8000);
        s.setSoTimeout(0);
        return s;
    }

    private static String[] splitHostPort(String hostport, int defaultPort) {
        int idx = hostport.lastIndexOf(':');
        if (idx > 0 && hostport.indexOf('/') < 0) {
            try {
                int p = Integer.parseInt(hostport.substring(idx + 1));
                return new String[]{hostport.substring(0, idx), String.valueOf(p)};
            } catch (NumberFormatException ignored) {
            }
        }
        return new String[]{hostport, String.valueOf(defaultPort)};
    }

    private static void readFully(InputStream in, byte[] buf) throws IOException {
        int off = 0;
        while (off < buf.length) {
            int n = in.read(buf, off, buf.length - off);
            if (n < 0) throw new IOException("连接提前关闭");
            off += n;
        }
    }

    /** 两个方向同时对拷，任一方向 EOF 即结束。 */
    private static void pumpBoth(Socket a, Socket b) throws IOException {
        pumpBoth(a, b, a.getInputStream(), b.getInputStream(), a.getOutputStream());
    }

    private static void pumpBoth(Socket a, Socket b, InputStream ain, InputStream bin, OutputStream aout) throws IOException {
        OutputStream bout = b.getOutputStream();
        Thread up = new Thread(() -> {
            try {
                pipe(ain, bout);
            } catch (IOException ignored) {
            }
            try {
                b.shutdownOutput();
            } catch (IOException ignored) {
            }
        });
        up.setDaemon(true);
        up.start();
        try {
            pipe(bin, aout);
        } catch (IOException ignored) {
        }
        aout.flush();
        try {
            a.shutdownOutput();
        } catch (IOException ignored) {
        }
        try {
            up.join(3000);
        } catch (InterruptedException ignored) {
        }
    }

    private static void pipe(InputStream in, OutputStream out) throws IOException {
        byte[] buf = new byte[16384];
        int n;
        while ((n = in.read(buf)) > 0) {
            out.write(buf, 0, n);
            out.flush();
        }
    }

    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        int c;
        while ((c = in.read()) >= 0) {
            if (c == '\n') {
                byte[] b = bos.toByteArray();
                int len = b.length;
                if (len > 0 && b[len - 1] == '\r') len--;
                return new String(b, 0, len, LATIN1);
            }
            bos.write(c);
            if (bos.size() > 16384) throw new IOException("请求头过长");
        }
        if (bos.size() == 0) return null;
        return new String(bos.toByteArray(), LATIN1);
    }

    private static void writeSimple(OutputStream out, int code, String text) throws IOException {
        String reason = code == 200 ? "OK" : code == 302 ? "Found" : code == 400 ? "Bad Request" : "Bad Gateway";
        byte[] body = ("<html><meta charset=\"utf-8\"><body style=\"font-family:sans-serif;padding:24px\">"
                + text + "</body></html>").getBytes(Charset.forName("UTF-8"));
        StringBuilder sb = new StringBuilder();
        sb.append("HTTP/1.1 ").append(code).append(' ').append(reason).append("\r\n");
        sb.append("Content-Type: text/html; charset=utf-8\r\n");
        sb.append("Content-Length: ").append(body.length).append("\r\n");
        sb.append("Connection: close\r\n\r\n");
        out.write(sb.toString().getBytes(LATIN1));
        out.write(body);
        out.flush();
    }

    static String helpPage(String ip) {
        return "<h2>Meeko 转发</h2>"
                + "<p>用法：在地址后面接「目标 IP:端口」，例如</p>"
                + "<p><code>http://" + ip + ":8666/192.168.3.3:80</code></p>"
                + "<p>手机也可以当作 HTTP 代理：在电脑的代理设置里填 <code>" + ip + ":8666</code>，"
                + "然后就能访问虚拟网络里的任意地址。</p>"
                + "<p>目标地址末尾会先跳到「带斜杠」的路径，属于正常现象。</p>";
    }

    private static void closeQuietly(Socket s) {
        if (s == null) return;
        try {
            s.close();
        } catch (IOException ignored) {
        }
    }
}
