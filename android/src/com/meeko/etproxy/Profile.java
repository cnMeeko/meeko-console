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
    /** 访问路由：本机要访问的对端内网网段，只加进 VPN 路由表，不向网络导出 */
    public String routes = "";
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
    // Android 普通应用绑定不了 1024 以下的端口（1080 会被系统拒绝），所以基准端口放到 10800
    public int socksPort = 10800;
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
        p.routes = routes;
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

    /** 初始节点解析结果：peers 是能交给内核的地址，errors 是逐个问题的中文说明 */
    public static class PeerParse {
        public final List<String> peers = new ArrayList<>();
        public final List<String> errors = new ArrayList<>();
    }

    private static final List<String> PEER_SCHEMES =
            java.util.Arrays.asList("tcp", "udp", "ws", "wss", "quic", "wg");

    /**
     * 严格解析初始节点，容忍常见手写格式，但不再把明显写错的东西丢给内核：
     * 节点地址 / 节点地址:11010 / tcp://节点地址:11010 / udp://1.2.3.4:11010 / "节点地址 11010"。
     * 写错（协议不支持、主机名乱填、端口越界）会进 errors，界面直接告诉用户哪一段不对，
     * 而不是让内核默默连不上、界面还显示「已连接」。
     */
    public static PeerParse parsePeers(String raw) {
        PeerParse res = new PeerParse();
        if (raw == null) return res;
        String norm = raw.replace('，', ',').replace('；', ',').replace(';', ',')
                .replace('；', ',').replace('\n', ',').replace('\r', ',').replace('\t', ',')
                .replace('、', ',').replace(' ', ',');
        for (String rawToken : norm.split(",")) {
            String token = rawToken.trim();
            if (token.isEmpty()) continue;

            // 纯端口：贴到上一个主机上，例如 "节点地址 11010"
            if (token.matches("[0-9]{1,5}")) {
                if (res.peers.isEmpty()) res.errors.add("「" + token + "」只有端口没有主机，例如 节点地址:11010");
                else res.peers.set(res.peers.size() - 1, withPort(res.peers.get(res.peers.size() - 1), token));
                continue;
            }
            // ":端口" 这种，也贴到上一个主机上
            if (token.matches(":[0-9]{1,5}")) {
                if (res.peers.isEmpty()) res.errors.add("「" + token + "」只有端口没有主机，例如 节点地址:11010");
                else res.peers.set(res.peers.size() - 1, withPort(res.peers.get(res.peers.size() - 1), token.substring(1)));
                continue;
            }

            String scheme = "tcp";
            String body = token;
            int idx = token.indexOf("://");
            if (idx > 0) {
                scheme = token.substring(0, idx).toLowerCase(java.util.Locale.ROOT);
                body = token.substring(idx + 3).trim();
                if (!PEER_SCHEMES.contains(scheme)) {
                    res.errors.add("「" + token + "」协议 " + scheme + " 不支持，只能写 tcp:// udp:// ws:// wss:// quic:// wg://");
                    continue;
                }
            } else if (token.contains("://")) {
                res.errors.add("「" + token + "」地址格式不对，例如 节点地址:11010");
                continue;
            }
            if (body.isEmpty()) {
                res.errors.add("「" + token + "」缺少主机名，例如 节点地址:11010");
                continue;
            }

            String authority = body;
            String path = "";
            int slash = body.indexOf('/');
            if (slash >= 0) {
                authority = body.substring(0, slash);
                path = body.substring(slash);
            }

            String host;
            String portStr;
            if (authority.startsWith("[")) {                 // [IPv6]:端口
                int end = authority.indexOf(']');
                if (end < 0) {
                    res.errors.add("「" + token + "」IPv6 要写成 [地址]:端口");
                    continue;
                }
                host = authority.substring(1, end);
                String rest = authority.substring(end + 1);
                portStr = rest.startsWith(":") ? rest.substring(1) : "";
            } else {
                int c = authority.lastIndexOf(':');
                if (c >= 0) {
                    host = authority.substring(0, c);
                    portStr = authority.substring(c + 1);
                } else {
                    host = authority;
                    portStr = "";
                }
            }
            host = host.trim();
            if (host.isEmpty()) {
                res.errors.add("「" + token + "」缺少主机名，例如 节点地址:11010");
                continue;
            }
            if (!isValidHost(host)) {
                res.errors.add("「" + token + "」主机名不对，只能包含字母、数字、点、下划线和横线");
                continue;
            }
            int port;
            if (portStr.isEmpty()) {
                if ("ws".equals(scheme) || "wss".equals(scheme)) {
                    res.errors.add("「" + token + "」ws/wss 要带端口，例如 ws://节点地址:11011");
                    continue;
                }
                port = 11010;
            } else {
                try {
                    port = Integer.parseInt(portStr);
                } catch (NumberFormatException e) {
                    res.errors.add("「" + token + "」端口 " + portStr + " 不是数字");
                    continue;
                }
                if (port < 1 || port > 65535) {
                    res.errors.add("「" + token + "」端口要在 1-65535 之间");
                    continue;
                }
            }
            res.peers.add(scheme + "://" + (host.contains(":") ? "[" + host + "]" : host)
                    + ":" + port + path);
        }
        return res;
    }

    /** 主机名 / IPv4 / IPv6 的合法字符检查 */
    private static boolean isValidHost(String host) {
        if (host.indexOf(' ') >= 0 || host.indexOf('/') >= 0 || host.indexOf('\\') >= 0) return false;
        if (host.contains(":")) return host.matches("[0-9A-Fa-f:.]+");
        return host.matches("[A-Za-z0-9_]([A-Za-z0-9._-]*[A-Za-z0-9_])?");
    }

    /** 初始节点：只返回能用的地址；写错的那几段见 parsePeers().errors */
    public List<String> peerList() {
        return parsePeers(peers).peers;
    }

    /** 初始节点里第一段写错的说明，全部正确时返回 null */
    public String peerProblem() {
        PeerParse res = parsePeers(peers);
        return res.errors.isEmpty() ? null : res.errors.get(0);
    }

    private static String withPort(String full, String port) {
        int slash = full.indexOf("://");
        int i = full.lastIndexOf(':');
        if (i > slash + 2 && full.indexOf(']') < 0) return full.substring(0, i) + ":" + port;
        if (full.endsWith("]")) return full + ":" + port;
        return full + ":" + port;
    }

    /** 原始输入里有内容但解析不出可用节点时，给界面提示用 */
    public boolean peersInvalid() {
        return peers != null && !peers.trim().isEmpty() && peerList().isEmpty();
    }

    public List<String> subnetList() {
        return splitCidr(subnetProxy);
    }

    /** 本机要访问的对端内网网段（只进 VPN 路由表） */
    public List<String> routeList() {
        return splitCidr(routes);
    }

    public static List<String> splitCidr(String rawAll) {
        List<String> out = new ArrayList<>();
        if (rawAll == null) return out;
        for (String raw : rawAll.split("[,，;；\\n\\s]+")) {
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
            o.put("routes", routes);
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
        p.routes = o.optString("routes", "");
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
        p.socksPort = o.optInt("socksPort", 10800);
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
