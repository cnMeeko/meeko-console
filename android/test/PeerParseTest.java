import com.meeko.etproxy.Profile;

/** 纯 JVM 侧的解析逻辑自测：不依赖安卓运行时，只验证「初始节点」怎么被校验和归一。 */
public class PeerParseTest {
    static int pass = 0;
    static int fail = 0;

    static void eq(String input, String expectPeers, String expectErrorPart) {
        Profile p = new Profile();
        p.peers = input;
        Profile.PeerParse r = Profile.parsePeers(input);
        String got = String.join("|", r.peers);
        boolean ok = got.equals(expectPeers);
        if (expectErrorPart != null) {
            boolean hasErr = false;
            for (String e : r.errors) if (e.contains(expectErrorPart)) hasErr = true;
            ok = ok && hasErr;
        } else {
            ok = ok && r.errors.isEmpty();
        }
        System.out.println((ok ? "PASS  " : "FAIL  ") + "[" + input + "] -> peers=" + got
                + " errors=" + r.errors);
        if (ok) pass++; else fail++;
        // peerList 必须和 parse 结果一致，界面提示也要跟着走
        if (!String.join("|", p.peerList()).equals(got)) {
            System.out.println("FAIL  peerList 不一致: " + p.peerList());
            fail++;
        }
    }

    public static void main(String[] args) {
        eq("node.example.com", "tcp://node.example.com:11010", null);
        eq("node.example.com:11010", "tcp://node.example.com:11010", null);
        eq("node.example.com 11010", "tcp://node.example.com:11010", null);
        eq("node.example.com 11010", "tcp://node.example.com:11010", null);
        eq("tcp://node.example.com", "tcp://node.example.com:11010", null);
        eq("1.2.3.4:11010,tcp://node.example.com:11010",
                "tcp://1.2.3.4:11010|tcp://node.example.com:11010", null);
        eq("node.example.com，11010", "tcp://node.example.com:11010", null);
        eq("udp://node.example.com:11010", "udp://node.example.com:11010", null);
        eq("ws://node.example.com:11011/et", "ws://node.example.com:11011/et", null);
        eq("[2001:db8::1]:11010", "tcp://[2001:db8::1]:11010", null);

        // 这些就是「填错网址」的典型，必须报错，不能悄悄放行
        eq("http://node.example.com:11010", "", "协议 http 不支持");
        eq("node.example.com:abc", "", "不是数字");
        eq("node.example.com:99999", "", "1-65535");
        eq("tcp://:11010", "", "缺少主机名");
        eq("node.example.com:11010:11010", "", "主机名不对");
        eq("ws://node.example.com", "", "ws/wss 要带端口");
        eq(":11010", "", "只有端口没有主机");

        System.out.println("\n结果: pass=" + pass + " fail=" + fail);
        if (fail > 0) System.exit(1);
    }
}