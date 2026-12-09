import com.meeko.etproxy.LinkState;

/**
 * 「填错网址也显示正常连接」这条 bug 的回归用例：
 * 进程在跑但一个 peer 都没有时，界面文案必须是「未入网」，绝不能出现「已连上 / 已入网」。
 */
public class LinkStateTest {
    static int pass = 0;
    static int fail = 0;

    static void check(String name, boolean ok, String detail) {
        System.out.println((ok ? "PASS  " : "FAIL  ") + name + " -> " + detail);
        if (ok) pass++; else fail++;
    }

    public static void main(String[] args) {
        // 1. 进程活着、peers=0、没虚拟IP（= 节点地址填错/被墙）：必须是「未入网」
        String t = LinkState.cardText(true, false, LinkState.WAITING, "", 0);
        check("进程活着但没入网", t.equals("未入网 · 正在连节点…") && !t.contains("已连上"), t);

        // 2. 真的入网：显示虚拟 IP + 节点数
        String t2 = LinkState.cardText(true, true, LinkState.ONLINE, "10.144.144.9", 2);
        check("已入网显示IP与节点数", t2.equals("IP 10.144.144.9 · 2 个节点"), t2);

        // 3. 入网但只有自己（没别的节点）
        String t3 = LinkState.cardText(true, true, LinkState.ONLINE, "10.144.144.9", 0);
        check("只有自己没有其他节点", t3.equals("IP 10.144.144.9 · 暂无其他节点"), t3);

        // 4. 进程没了
        String t4 = LinkState.cardText(false, false, LinkState.STOPPED, "", 0);
        check("内核未运行", t4.equals("内核未运行"), t4);

        // 5. 内核启动失败
        String t5 = LinkState.cardText(false, false, LinkState.ERROR, "", 0);
        check("内核启动失败", t5.equals("内核启动失败"), t5);

        // 6. 阶段判定：刚启动 3 秒算 starting，20 秒还没入网算 waiting
        check("3 秒 = starting", LinkState.STARTING.equals(LinkState.phase(true, false, 3000)),
                LinkState.phase(true, false, 3000));
        check("20 秒 = waiting", LinkState.WAITING.equals(LinkState.phase(true, false, 20000)),
                LinkState.phase(true, false, 20000));
        check("入网 = online", LinkState.ONLINE.equals(LinkState.phase(true, true, 1000)),
                LinkState.phase(true, true, 1000));
        check("退出 = stopped", LinkState.STOPPED.equals(LinkState.phase(false, false, 99999)),
                LinkState.phase(false, false, 99999));

        System.out.println("\n结果: pass=" + pass + " fail=" + fail);
        if (fail > 0) System.exit(1);
    }
}