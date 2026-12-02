package com.meeko.etproxy;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * 一组 EasyTier 网络配置。一个 App 可以同时跑多组（每组一个内核实例）。
 * displayName 是给人看的外显名字，networkName/secret 才是真正接入 EasyTier 的参数。
 */
public class Profile {

    public long id;
    public String displayName = "";
    public String networkName = "";
    public String secret = "";
    /** 初始节点，多个用逗号/空格/换行分隔，可带 tcp:// udp:// ws:// wss:// quic:// */
    public String peers = "";
    /** 虚拟 IPv4，留空则由 EasyTier DHCP 分配 */
    public String ipv4 = "";
    /** 子网代理，如 192.168.1.0/24，可多个逗号分隔，留空关闭 */
    public String subnetProxy = "";
    /** 监听端口，0 表示不监听（仅主动出站） */
    public int listenPort = 11010;
    public int mtu = 0;
    public boolean multiThread = true;
    public boolean privateMode = false;
    public boolean latencyFirst = false;
    public boolean enableP2p = true;
    /** 出口节点，如 tcp://1.2.3.4:11010，多个逗号分隔，留空不使用出口 */
    public String exitNodes = "";
    /** 本机作为出口节点（把流量从本机转发出去） */
    public boolean enableExitNode = false;
    public boolean disableEncryption = false;
    public boolean p2pOnly = false;
    /** 是否参与运行时自动启动 */
    public boolean enabled = true;

    /** 本机 SOCKS5 端口与 RPC 端口，由 App 自动分配，保证多实例不冲突 */
    public int socksPort = 1080;
    public int rpcPort = 15888;

    public Profile() {
    }

    public Profile copy() {
        Profile p = new Profile();
        p.id = id;
        p.displayName = displayName;
        p.networkName = networkName;
        p.secret = secret;
        p.peers = peers;
        p.ipv4 = ipv4;
        p.subnetProxy = subnetProxy;
        p.listenPort = listenPort;
        p.mtu = mtu;
        p.multiThread = multiThread;
        p.privateMode = privateMode;
        p.latencyFirst = latencyFirst;
        p.enableP2p = enableP2p;
        p.exitNodes = exitNodes;
        p.enableExitNode = enableExitNode;
        p.disableEncryption = disableEncryption;
        p.p2pOnly = p2pOnly;
        p.enabled = enabled;
        p.socksPort = socksPort;
        p.rpcPort = rpcPort;
        return p;
    }

    public String title() {
        if (displayName != null && !displayName.trim().isEmpty()) return displayName.trim();
        if (networkName != null && !networkName.trim().isEmpty()) return networkName.trim();
        return "未命名网络";
    }

    public boolean isValid() {
        return networkName != null && !networkName.trim().isEmpty();
    }

    /**
     * 初始节点解析，容忍常见手写格式：
     * bm35.cn / bm35.cn:11010 / tcp://bm35.cn / tcp://bm35.cn:11010 / "bm35.cn 11010" / "bm35.cn,tcp://:11010"
     * 没写端口默认 11010；纯端口或 ":端口" 会补到上一个主机上，避免生成 tcp://:11010 这种空主机。
     */
    public List<String> peerList() {
        List<String> out = new ArrayList<>();
        if (peers == null) return out;
        String norm = peers.replace('，', ',').replace('；', ',').replace(';', ',');
        String[] tokens = norm.split("[,|\\s]+");
        String lastHost = null;
        for (String rawToken : tokens) {
            String token = rawToken.trim();
            if (token.isEmpty()) continue;

            // 纯端口：贴到上一个主机上
            if (token.matches("[0-9]{1,5}")) {
                if (lastHost != null) {
                    out.set(out.size() - 1, withPort(out.get(out.size() - 1), token));
                }
                continue;
            }
            // ":端口" 这种，贴到上一个主机上
            if (token.matches(":[0-9]{1,5}")) {
                if (lastHost != null) {
                    out.set(out.size() - 1, withPort(out.get(out.size() - 1), token.substring(1)));
                }
                continue;
            }

            String scheme = "tcp";
            String body = token;
            int idx = token.indexOf("://");
            if (idx > 0) {
                scheme = token.substring(0, idx).toLowerCase();
                if (!scheme.equals("tcp") && !scheme.equals("udp") && !scheme.equals("ws")
                        && !scheme.equals("wss") && !scheme.equals("quic") && !scheme.equals("wg")) {
                    scheme = "tcp";
                    body = token;
                } else {
                    body = token.substring(idx + 3);
                }
            }
            body = body.trim();
            if (body.isEmpty()) continue;
            if (body.startsWith(":")) {
                // tcp://:11010 这种，前面主机为空，只能丢弃
                continue;
            }
            boolean webSocket = scheme.equals("ws") || scheme.equals("wss");
            if (webSocket) {
                // ws/wss 走标准端口与路径，别乱补 11010
                String full0 = scheme + "://" + body;
                out.add(full0);
                lastHost = full0;
                continue;
            }
            int slash = body.indexOf('/');
            String authority = slash > 0 ? body.substring(0, slash) : body;
            String tail = slash > 0 ? body.substring(slash) : "";
            if (!authority.contains(":")) authority = authority + ":11010";
            String full = scheme + "://" + authority + tail;
            out.add(full);
            lastHost = full;
        }
        return out;
    }

    private static String withPort(String full, String port) {
        int i = full.lastIndexOf(':');
        int slash = full.indexOf("://");
        if (i > slash + 2 && full.indexOf(']') < 0) return full.substring(0, i) + ":" + port;
        if (full.endsWith("]")) return full + ":" + port;
        return full + ":" + port;
    }

    /** 原始输入里有内容但解析不出可用节点时，给界面提示用 */
    public boolean peersInvalid() {
        return peers != null && !peers.trim().isEmpty() && peerList().isEmpty();
    }

    public List<String> subnetList() {
        List<String> out = new ArrayList<>();
        if (subnetProxy == null) return out;
        for (String raw : subnetProxy.split("[,，;；\\n\\s]+")) {
            String p = raw.trim();
            if (!p.isEmpty()) out.add(p);
        }
        return out;
    }

    public JSONObject toJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("id", id);
            o.put("displayName", displayName);
            o.put("networkName", networkName);
            o.put("secret", secret);
            o.put("peers", peers);
            o.put("ipv4", ipv4);
            o.put("subnetProxy", subnetProxy);
            o.put("listenPort", listenPort);
            o.put("mtu", mtu);
            o.put("multiThread", multiThread);
            o.put("privateMode", privateMode);
            o.put("latencyFirst", latencyFirst);
            o.put("enableP2p", enableP2p);
            o.put("exitNodes", exitNodes);
            o.put("enableExitNode", enableExitNode);
            o.put("disableEncryption", disableEncryption);
            o.put("p2pOnly", p2pOnly);
            o.put("enabled", enabled);
            o.put("socksPort", socksPort);
            o.put("rpcPort", rpcPort);
        } catch (Exception ignored) {
        }
        return o;
    }

    public static Profile fromJson(JSONObject o) {
        Profile p = new Profile();
        p.id = o.optLong("id", System.currentTimeMillis());
        p.displayName = o.optString("displayName", "");
        p.networkName = o.optString("networkName", "");
        p.secret = o.optString("secret", "");
        p.peers = o.optString("peers", "");
        p.ipv4 = o.optString("ipv4", "");
        p.subnetProxy = o.optString("subnetProxy", "");
        p.listenPort = o.optInt("listenPort", 11010);
        p.mtu = o.optInt("mtu", 0);
        p.multiThread = o.optBoolean("multiThread", true);
        p.privateMode = o.optBoolean("privateMode", false);
        p.latencyFirst = o.optBoolean("latencyFirst", false);
        p.enableP2p = o.optBoolean("enableP2p", true);
        p.exitNodes = o.optString("exitNodes", "");
        p.enableExitNode = o.optBoolean("enableExitNode", false);
        p.disableEncryption = o.optBoolean("disableEncryption", false);
        p.p2pOnly = o.optBoolean("p2pOnly", false);
        p.enabled = o.optBoolean("enabled", true);
        p.socksPort = o.optInt("socksPort", 1080);
        p.rpcPort = o.optInt("rpcPort", 15888);
        return p;
    }

    public static String toJsonArray(List<Profile> list) {
        JSONArray arr = new JSONArray();
        for (Profile p : list) arr.put(p.toJson());
        return arr.toString();
    }

    public static List<Profile> fromJsonArray(String json) {
        List<Profile> out = new ArrayList<>();
        if (json == null || json.trim().isEmpty()) return out;
        try {
            JSONArray arr = new JSONArray(json);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o != null) out.add(fromJson(o));
            }
        } catch (Exception ignored) {
        }
        return out;
    }
}
