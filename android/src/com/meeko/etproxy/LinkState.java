package com.meeko.etproxy;

/**
 * 联网状态的判定规则（纯逻辑，不依赖安卓 API，便于在 JVM 上直接跑用例）。
 *
 * 关键点：**进程在跑 ≠ 已经入网**。
 * 以前的 bug 就是把「内核进程起来了」当成「已连接」，于是节点地址填错时界面还是绿的，
 * 用户以为连上了，实际什么也转发不出去。这里把两种情况彻底分开。
 */
public final class LinkState {
    public static final String STOPPED = "stopped";
    public static final String STARTING = "starting";
    public static final String WAITING = "waiting";
    public static final String ONLINE = "online";
    public static final String ERROR = "error";

    private LinkState() {
    }

    /** 阶段：只有真的拿到 peer 或虚拟 IP 才算 online */
    public static String phase(boolean processAlive, boolean online, long lifeMs) {
        if (!processAlive) return STOPPED;
        if (online) return ONLINE;
        return lifeMs > 8000 ? WAITING : STARTING;
    }

    /** 卡片第二行文案：没入网就不许出现「已连上」 */
    public static String cardText(boolean processAlive, boolean online, String phase,
                                 String virtualIp, int peers) {
        if (!processAlive) {
            return ERROR.equals(phase) ? "内核启动失败" : "内核未运行";
        }
        if (online) {
            String ip = virtualIp == null ? "" : virtualIp;
            String head = ip.isEmpty() ? "已入网" : "IP " + ip;
            return head + " · " + (peers > 0 ? peers + " 个节点" : "暂无其他节点");
        }
        return "未入网 · 正在连节点…";
    }
}