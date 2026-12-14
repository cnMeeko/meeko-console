package com.meeko.etproxy;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.List;

/** 配置存储：网络组列表 + 全局设置（控制端口、自启、保活）。 */
public class Profiles {

    public static final String PREF = "meeko_profiles";
    public static final String KEY_LIST = "list";
    public static final String KEY_CTRL_PORT = "ctrl_port";
    public static final String KEY_AUTO_START = "auto_start";
    public static final String KEY_KEEP_ALIVE = "keep_alive";
    public static final String KEY_LAST_RUNNING = "last_running";
    public static final String KEY_LAST_FORWARD = "last_forward";

    public static final int DEFAULT_CTRL_PORT = 8666;
    // 基准端口必须 >= 1024：安卓普通应用绑不了特权端口，原来从 1080 起会被系统直接拒绝，
    // 结果内核的 SOCKS5 根本没起来，转发统统失败。
    private static final int BASE_SOCKS = 10800;
    private static final int BASE_RPC = 15888;

    /** 手动转发规则："本地端口|目标主机|目标端口"，固定不释放 */
    public static final String KEY_MANUAL = "manual_forwards";

    public static List<String> manualForwards(Context c) {
        String v = sp(c).getString(KEY_MANUAL, "");
        List<String> out = new ArrayList<>();
        if (v == null) return out;
        for (String line : v.split("\n")) {
            String t = line.trim();
            if (!t.isEmpty()) out.add(t);
        }
        return out;
    }

    public static void setManualForwards(Context c, List<String> list) {
        StringBuilder sb = new StringBuilder();
        for (String t : list) {
            if (t == null || t.trim().isEmpty()) continue;
            if (sb.length() > 0) sb.append('\n');
            sb.append(t.trim());
        }
        sp(c).edit().putString(KEY_MANUAL, sb.toString()).apply();
    }

    public static SharedPreferences sp(Context c) {
        return c.getSharedPreferences(PREF, Context.MODE_PRIVATE);
    }

    public static int ctrlPort(Context c) {
        return sp(c).getInt(KEY_CTRL_PORT, DEFAULT_CTRL_PORT);
    }

    public static void setCtrlPort(Context c, int port) {
        sp(c).edit().putInt(KEY_CTRL_PORT, port).apply();
    }

    public static boolean autoStart(Context c) {
        return sp(c).getBoolean(KEY_AUTO_START, true);
    }

    public static void setAutoStart(Context c, boolean v) {
        sp(c).edit().putBoolean(KEY_AUTO_START, v).apply();
    }

    public static boolean keepAlive(Context c) {
        return sp(c).getBoolean(KEY_KEEP_ALIVE, true);
    }

    /**
     * 启动后自动建 VPN：点「启动」即申请 VPN 授权、入网后自动建 TUN；停止 EasyTier 自动关 VPN。
     * 不再提供手动 VPN 开关，这里固定返回 true，旧版本写入的关闭偏好也被忽略。
     */
    public static boolean autoVpn(Context c) {
        return true;
    }

    public static void setAutoVpn(Context c, boolean v) {
        // 保留方法仅为兼容旧调用；VPN 现在纯自动，不再允许关闭
        sp(c).edit().putBoolean("auto_vpn", true).apply();
    }

    public static void setKeepAlive(Context c, boolean v) {
        sp(c).edit().putBoolean(KEY_KEEP_ALIVE, v).apply();
    }

    public static boolean lastRunning(Context c) {
        return sp(c).getBoolean(KEY_LAST_RUNNING, false);
    }

    public static boolean lastForward(Context c) {
        return sp(c).getBoolean(KEY_LAST_FORWARD, false);
    }

    public static void setLastForward(Context c, boolean v) {
        sp(c).edit().putBoolean(KEY_LAST_FORWARD, v).apply();
    }

    public static void setLastRunning(Context c, boolean v) {
        sp(c).edit().putBoolean(KEY_LAST_RUNNING, v).apply();
    }

    public static List<Profile> load(Context c) {
        List<Profile> list = Profile.fromJsonArray(sp(c).getString(KEY_LIST, ""));
        if (list.isEmpty()) {
            Profile p = migrateLegacy(c);
            if (p != null) {
                list.add(p);
                save(c, list);
            }
        }
        assignPorts(list);
        return list;
    }

    public static void save(Context c, List<Profile> list) {
        assignPorts(list);
        sp(c).edit().putString(KEY_LIST, Profile.toJsonArray(list)).apply();
    }

    public static Profile find(List<Profile> list, long id) {
        for (Profile p : list) if (p.id == id) return p;
        return null;
    }

    public static void upsert(Context c, Profile p) {
        List<Profile> list = load(c);
        boolean replaced = false;
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i).id == p.id) {
                list.set(i, p);
                replaced = true;
                break;
            }
        }
        if (!replaced) list.add(p);
        save(c, list);
    }

    public static void remove(Context c, long id) {
        List<Profile> list = load(c);
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i).id == id) {
                list.remove(i);
                break;
            }
        }
        save(c, list);
    }

    /** 每组分配互不冲突的 SOCKS5 / RPC 端口 */
    public static void assignPorts(List<Profile> list) {
        for (int i = 0; i < list.size(); i++) {
            Profile p = list.get(i);
            p.socksPort = BASE_SOCKS + i;
            p.rpcPort = BASE_RPC + i;
        }
    }

    public static List<Profile> enabled(Context c) {
        List<Profile> out = new ArrayList<>();
        for (Profile p : load(c)) if (p.enabled && p.isValid()) out.add(p);
        return out;
    }

    /** 把第一版单网络配置迁移成一组网络 */
    private static Profile migrateLegacy(Context c) {
        SharedPreferences old = c.getSharedPreferences("meeko", Context.MODE_PRIVATE);
        String net = old.getString("net", "");
        if (net == null || net.trim().isEmpty()) return null;
        Profile p = new Profile();
        p.id = 1L;
        p.displayName = net.trim();
        p.networkName = net.trim();
        p.secret = old.getString("secret", "");
        p.peers = old.getString("peer", "");
        p.enabled = true;
        return p;
    }
}
