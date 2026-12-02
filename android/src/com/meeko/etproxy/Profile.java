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

    public List<String> peerList() {
        List<String> out = new ArrayList<>();
        if (peers == null) return out;
        for (String raw : peers.split("[,，;；\\n\\s]+")) {
            String p = raw.trim();
            if (p.isEmpty()) continue;
            if (!p.contains("://")) p = "tcp://" + p;
            out.add(p);
        }
        return out;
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
