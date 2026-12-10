package com.meeko.etproxy;

import android.content.Intent;
import android.net.VpnService;
import android.os.Build;
import android.os.ParcelFileDescriptor;

import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * 真正的 VPN：用系统的 VpnService 建一张 TUN 网卡，把要访问的内网网段导进来，
 * 再用内置的 tun2socks（libhev-socks5-tunnel）把包喂给 EasyTier 的本地 SOCKS5。
 *
 * 只接管「EasyTier 虚拟网段 + 网络组里填的子网」，不动手机正常上网，
 * 所以开着 VPN 也不影响刷视频/聊天。
 */
public class EtVpnService extends VpnService {

    public static final String ACTION_START = "com.meeko.etproxy.VPN_START";
    public static final String ACTION_STOP = "com.meeko.etproxy.VPN_STOP";
    public static final String EXTRA_ID = "profile_id";

    static {
        System.loadLibrary("hev-socks5-tunnel");
    }

    /* 由 libhev-socks5-tunnel 的 JNI_OnLoad 注册（-DPKGNAME=com/meeko/etproxy -DCLSNAME=EtVpnService） */
    private native boolean TProxyStartService(String configPath, int fd);

    private native boolean TProxyStopService();

    private native boolean TProxyIsRunning();

    private native long[] TProxyGetStats();

    private static volatile boolean running = false;
    private static volatile long runningId = 0;
    private static volatile String runningDesc = "";

    private ParcelFileDescriptor tun;
    private Thread starter;

    public static boolean isRunning() {
        return running;
    }

    public static long runningId() {
        return runningId;
    }

    public static String runningDesc() {
        return runningDesc;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? null : intent.getAction();
        if (ACTION_STOP.equals(action)) {
            shutdown("手动关闭");
            stopSelf();
            return START_NOT_STICKY;
        }
        if (ACTION_START.equals(action)) {
            final long id = intent.getLongExtra(EXTRA_ID, 0);
            // 建 TUN + 起 tun2socks 会阻塞，放后台线程，别卡主进程
            if (starter == null || !starter.isAlive()) {
                starter = new Thread(() -> startTunnel(id), "et-vpn-start");
                starter.setDaemon(true);
                starter.start();
            }
        }
        return START_NOT_STICKY;
    }

    private void startTunnel(long id) {
        if (running) {
            ProxyService.addLog("[VPN] 已经在运行了，" + runningDesc);
            return;
        }
        Profile p = Profiles.find(Profiles.load(this), id);
        if (p == null) {
            ProxyService.addLog("[VPN] 找不到这组网络配置，开不起来");
            return;
        }
        ProxyService.NetState st = null;
        for (ProxyService.NetState s : ProxyService.states()) {
            if (s.id == p.id) {
                st = s;
                break;
            }
        }
        if (st == null || !st.alive) {
            ProxyService.addLog("[VPN] 内核没在跑，先点「启动」再开 VPN");
            return;
        }
        String ip = st.virtualIp == null ? "" : st.virtualIp.trim();
        if (ip.isEmpty() || !ip.contains(".")) {
            ProxyService.addLog("[VPN] 还没拿到虚拟 IP（没入网），等这组显示「已入网」再开 VPN");
            return;
        }
        if (st.peers <= 0) {
            ProxyService.addLog("[VPN] 还没有连上任何节点，VPN 起来也没用，先等入网");
            return;
        }

        int mtu = p.mtu > 0 ? p.mtu : 1400;
        if (mtu < 1280) mtu = 1280;
        Builder b = new Builder();
        b.setSession("Meeko EasyTier");
        b.setMtu(mtu);
        try {
            b.addAddress(ip, 32);
        } catch (Exception e) {
            ProxyService.addLog("[VPN] 虚拟 IP 不合法：" + ip);
            return;
        }

        // 1) EasyTier 虚拟网段（默认 10.144.144.0/24，按实际虚拟 IP 推）
        String[] seg = ip.split("\\.");
        String vnet = seg[0] + "." + seg[1] + "." + seg[2] + ".0";
        List<String> routes = new ArrayList<>();
        routes.add(vnet + "/24");

        // 2) 网络组里填的子网代理网段（比如 192.168.1.0/24）
        for (String cidr : p.subnetList()) {
            String c = ProxyService.normalizeCidr(cidr);
            if (c.contains("/")) routes.add(c);
        }
        // 3) 「访问路由」：只想访问对端内网、不对外声明自己代理这些网段时填这里
        for (String cidr : p.routeList()) {
            String c = ProxyService.normalizeCidr(cidr);
            if (c.contains("/")) routes.add(c);
        }
        for (String r : routes) {
            int slash = r.indexOf('/');
            try {
                String addr = r.substring(0, slash);
                int prefix = Integer.parseInt(r.substring(slash + 1));
                b.addRoute(addr, prefix);
            } catch (Exception e) {
                ProxyService.addLog("[VPN] 路由 " + r + " 写错了，跳过");
            }
        }

        if (Build.VERSION.SDK_INT >= 29) {
            try {
                b.setMetered(false);
            } catch (Exception ignored) {
            }
        }

        ParcelFileDescriptor pfd;
        try {
            pfd = b.establish();
        } catch (Exception e) {
            ProxyService.addLog("[VPN] 建 TUN 失败：" + e);
            return;
        }
        if (pfd == null) {
            ProxyService.addLog("[VPN] 系统拒绝了 VPN（没授权或被别的 VPN 占用）");
            return;
        }

        String cfg = buildConfig(p.socksPort, mtu);
        File f = new File(getFilesDir(), "hev-socks5-tunnel.yml");
        try {
            FileOutputStream out = new FileOutputStream(f);
            out.write(cfg.getBytes("UTF-8"));
            out.close();
        } catch (Exception e) {
            ProxyService.addLog("[VPN] 写配置文件失败：" + e);
            closeQuietly(pfd);
            return;
        }

        boolean ok;
        try {
            ok = TProxyStartService(f.getAbsolutePath(), pfd.getFd());
        } catch (Throwable t) {
            ProxyService.addLog("[VPN] tun2socks 起不来：" + t);
            closeQuietly(pfd);
            return;
        }
        if (!ok) {
            ProxyService.addLog("[VPN] tun2socks 拒绝启动（多半是 SOCKS5 端口没监听）");
            closeQuietly(pfd);
            return;
        }

        tun = pfd;
        running = true;
        runningId = p.id;
        runningDesc = p.title() + " · " + ip + " · 路由 " + String.join(",", routes)
                + " · SOCKS5 " + p.socksPort;
        ProxyService.addLog("[VPN] 已开启：" + runningDesc);
    }

    private String buildConfig(int socksPort, int mtu) {
        File log = new File(getFilesDir(), "hev-socks5-tunnel.log");
        return "tunnel:\n"
                + "  name: tun0\n"
                + "  mtu: " + mtu + "\n"
                + "  icmp: 'reply'\n"
                + "socks5:\n"
                + "  port: " + socksPort + "\n"
                + "  address: 127.0.0.1\n"
                + "  udp: 'udp'\n"
                + "misc:\n"
                + "  log-level: warn\n"
                + "  log-file: '" + log.getAbsolutePath() + "'\n";
    }

    private void shutdown(String why) {
        if (!running && tun == null) return;
        try {
            TProxyStopService();
        } catch (Throwable ignored) {
        }
        closeQuietly(tun);
        tun = null;
        running = false;
        runningId = 0;
        runningDesc = "";
        ProxyService.addLog("[VPN] 已关闭（" + why + "）");
    }

    private void closeQuietly(ParcelFileDescriptor p) {
        if (p == null) return;
        try {
            p.close();
        } catch (Exception ignored) {
        }
    }

    /** 系统里被别的 VPN 顶掉或用户撤销授权时会走这里 */
    @Override
    public void onRevoke() {
        shutdown("被系统或其它 VPN 接管");
        stopSelf();
        super.onRevoke();
    }

    @Override
    public void onDestroy() {
        shutdown("服务被销毁");
        super.onDestroy();
    }
}