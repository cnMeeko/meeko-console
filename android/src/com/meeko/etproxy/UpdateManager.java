package com.meeko.etproxy;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.Socket;
import java.net.URL;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 应用内 OTA：查 GitHub Releases -> 下载 APK -> 交给系统安装器。
 * 访问不通时可以填 HTTP / SOCKS 代理；没填时还会自动试一下本机 EasyTier 转发端口（走虚拟网络出去）。
 */
public class UpdateManager {

    public static final String KEY_PROXY = "update_proxy";
    public static final String KEY_AUTO = "update_auto";
    public static final String KEY_LAST_CHECK = "update_last_check";
    public static final String REPO = "cnMeeko/meeko-console";
    public static final String TAG_PREFIX = "android-v";
    public static final String KEY_MIRROR = "update_mirror";
    /** 更新源：0=自动依次尝试，1=直连，2..=固定某个加速站 */
    public static final String[] MIRROR_NAMES = {"自动", "直连", "gh-proxy.com", "ghfast.top", "ghproxy.net"};
    public static final String[] MIRROR_PREFIX = {
            "", "", "https://gh-proxy.com/", "https://ghfast.top/", "https://ghproxy.net/"
    };

    public static class Info {
        public String version = "";
        public String tag = "";
        public String apkUrl = "";
        public String sumsUrl = "";
        public long apkSize = 0;
        public String notes = "";
    }

    public interface Callback {
        void onResult(Info info, String error);
    }

    public interface Progress {
        void onProgress(long done, long total);
    }

    public static SharedPreferences sp(Context c) {
        return c.getSharedPreferences(Profiles.PREF, Context.MODE_PRIVATE);
    }

    public static String proxySetting(Context c) {
        return sp(c).getString(KEY_PROXY, "");
    }

    public static void setProxySetting(Context c, String v) {
        sp(c).edit().putString(KEY_PROXY, v == null ? "" : v.trim()).apply();
    }

    public static boolean autoCheck(Context c) {
        return sp(c).getBoolean(KEY_AUTO, true);
    }

    public static void setAutoCheck(Context c, boolean v) {
        sp(c).edit().putBoolean(KEY_AUTO, v).apply();
    }

    public static String currentVersion(Context c) {
        try {
            return c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "?";
        }
    }

    /** 异步检查；回调在主线程 */
    public static void check(Context ctx, Callback cb) {
        final Context app = ctx.getApplicationContext();
        new Thread(() -> {
            Info info = null;
            String err = null;
            try {
                info = fetchLatest(app);
            } catch (Exception e) {
                err = e.getMessage() == null ? e.toString() : e.getMessage();
            }
            sp(app).edit().putLong(KEY_LAST_CHECK, System.currentTimeMillis()).apply();
            final Info fi = info;
            final String fe = err;
            new Handler(Looper.getMainLooper()).post(() -> cb.onResult(fi, fe));
        }, "ota-check").start();
    }

    private static Info fetchLatest(Context c) throws Exception {
        String api = "https://api.github.com/repos/" + REPO + "/releases?per_page=20";
        String body = readAll(open(api, c));
        JSONArray arr = new JSONArray(body);
        String cur = currentVersion(c);
        Info best = null;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject rel = arr.optJSONObject(i);
            if (rel == null) continue;
            String tag = rel.optString("tag_name", "");
            if (!tag.startsWith(TAG_PREFIX)) continue;
            String ver = tag.substring(TAG_PREFIX.length());
            if (compare(ver, cur) <= 0) continue;
            if (best != null && compare(ver, best.version) <= 0) continue;
            Info info = new Info();
            info.version = ver;
            info.tag = tag;
            info.notes = rel.optString("body", "");
            JSONArray assets = rel.optJSONArray("assets");
            if (assets != null) {
                for (int k = 0; k < assets.length(); k++) {
                    JSONObject a = assets.optJSONObject(k);
                    if (a == null) continue;
                    String name = a.optString("name", "");
                    String url = a.optString("browser_download_url", "");
                    if (name.endsWith(".apk")) {
                        info.apkUrl = url;
                        info.apkSize = a.optLong("size", 0);
                    } else if (name.endsWith(".txt")) {
                        info.sumsUrl = url;
                    }
                }
            }
            if (!info.apkUrl.isEmpty()) best = info;
        }
        return best;
    }

    /** 下载到 cache/updates，成功返回文件 */
    public static File download(Context ctx, Info info, Progress p) throws Exception {
        Context app = ctx.getApplicationContext();
        File dir = new File(app.getCacheDir(), "updates");
        if (!dir.exists() && !dir.mkdirs()) throw new Exception("无法创建更新目录");
        File out = new File(dir, "meeko-etproxy_" + info.version + ".apk");
        HttpURLConnection conn = open(info.apkUrl, app);
        long total = 0;
        try {
            total = Long.parseLong(conn.getHeaderField("Content-Length"));
        } catch (Exception ignored) {
        }
        if (total <= 0) total = info.apkSize;
        InputStream in = conn.getInputStream();
        FileOutputStream fos = new FileOutputStream(out);
        byte[] buf = new byte[8192];
        long done = 0;
        int r;
        while ((r = in.read(buf)) > 0) {
            fos.write(buf, 0, r);
            done += r;
            if (p != null) p.onProgress(done, total);
        }
        fos.flush();
        fos.close();
        in.close();
        conn.disconnect();

        if (info.apkSize > 0 && out.length() != info.apkSize) {
            out.delete();
            throw new Exception("下载不完整（" + out.length() + "/" + info.apkSize + "）");
        }
        if (!info.sumsUrl.isEmpty()) {
            try {
                String sums = readAll(open(info.sumsUrl, app));
                String want = null;
                for (String line : sums.split("\n")) {
                    if (line.contains("meeko-etproxy_" + info.version + ".apk")) {
                        want = line.trim().split("\\s+")[0].toLowerCase(Locale.ROOT);
                        break;
                    }
                }
                if (want != null && !want.equals(sha256(out))) {
                    out.delete();
                    throw new Exception("校验失败，文件可能被截断");
                }
            } catch (Exception e) {
                if (!out.exists()) throw e;
            }
        }
        return out;
    }

    /** 拉起系统安装器 */
    public static void install(Context ctx, File apk) {
        Context app = ctx.getApplicationContext();
        if (Build.VERSION.SDK_INT >= 26 && !app.getPackageManager().canRequestPackageInstalls()) {
            try {
                Intent i = new Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + app.getPackageName()));
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                app.startActivity(i);
                Ui.toast(app, "请先允许「安装未知应用」，返回后再点安装");
            } catch (Exception e) {
                Ui.toast(app, "请在系统设置里允许安装未知应用");
            }
            return;
        }
        try {
            Uri uri = Uri.parse("content://" + ApkProvider.AUTHORITY + "/" + apk.getName());
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setDataAndType(uri, "application/vnd.android.package-archive");
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            app.startActivity(i);
        } catch (Exception e) {
            Ui.toast(app, "无法拉起安装器: " + e.getMessage());
        }
    }

    // ---------- 更新源 ----------

    public static int mirrorIndex(Context c) {
        int i = sp(c).getInt(KEY_MIRROR, 0);
        return (i < 0 || i >= MIRROR_NAMES.length) ? 0 : i;
    }

    public static void setMirrorIndex(Context c, int i) {
        sp(c).edit().putInt(KEY_MIRROR, i).apply();
    }

    public static String mirrorLabel(Context c) {
        return MIRROR_NAMES[mirrorIndex(c)];
    }

    /**
     * 更新通道顺序：海外直连优先；国内则直连排最后，镜像按 TCP 连接延迟从快到慢排，
     * 下载时先试最快的那条，不通再依次降级。
     */
    private static List<String> mirrors(Context c) {
        int i = mirrorIndex(c);
        List<String> base = new ArrayList<>();
        if (i == 0) {
            base.add("");
            base.add("https://gh-proxy.com/");
            base.add("https://ghfast.top/");
            base.add("https://ghproxy.net/");
        } else {
            base.add(MIRROR_PREFIX[i]);
        }
        if (!isDomestic(c)) return base;

        List<String> mirrorList = new ArrayList<>();
        String direct = "";
        for (String m : base) {
            if (m.isEmpty()) direct = m;
            else mirrorList.add(m);
        }
        java.util.Collections.sort(mirrorList, (a, b) -> Long.compare(pingMs(mirrorHost(a)), pingMs(mirrorHost(b))));
        List<String> out = new ArrayList<>(mirrorList);
        out.add(direct);
        return out;
    }

    private static volatile Boolean domesticCache = null;

    /** 是否国内 IP：先查地理位置；取不到时按「直连 GitHub 不通即国内」兜底。 */
    private static boolean isDomestic(Context c) {
        if (domesticCache != null) return domesticCache;
        boolean dom;
        try {
            HttpURLConnection g = (HttpURLConnection) new URL("https://ipinfo.io/country").openConnection(Proxy.NO_PROXY);
            g.setConnectTimeout(2000);
            g.setReadTimeout(2000);
            String country = readAll(g).trim();
            dom = "CN".equalsIgnoreCase(country);
        } catch (Exception e) {
            dom = pingMs("github.com") > 5_000_000L;
        }
        domesticCache = dom;
        return dom;
    }

    /** 测 TCP 443 连接耗时（毫秒）；失败返回一个很大的值，排到最后。 */
    private static long pingMs(String host) {
        if (host == null || host.isEmpty()) return 0;
        long t0 = System.currentTimeMillis();
        Socket s = new Socket();
        try {
            s.connect(InetSocketAddress.createUnresolved(host, 443), 1500);
            return System.currentTimeMillis() - t0;
        } catch (Exception e) {
            return 9_999_999L;
        } finally {
            try {
                s.close();
            } catch (Exception ignored) {
            }
        }
    }

    private static String mirrorHost(String prefix) {
        if (prefix == null || prefix.isEmpty()) return "";
        String h = prefix;
        int i = h.indexOf("://");
        if (i >= 0) h = h.substring(i + 3);
        int slash = h.indexOf('/');
        if (slash >= 0) h = h.substring(0, slash);
        return h;
    }

    // ---------- 网络：直连 -> 用户代理 -> 本机转发端口 ----------

    private static HttpURLConnection open(String url, Context c) throws Exception {
        Exception last = null;
        for (String m : mirrors(c)) {
            String target = m + url;
            last = null;
            for (Proxy p : proxies(c)) {
            HttpURLConnection conn = null;
            try {
                conn = (HttpURLConnection) new URL(target).openConnection(p);
                conn.setConnectTimeout(5000);
                conn.setReadTimeout(12000);
                conn.setInstanceFollowRedirects(true);
                conn.setRequestProperty("User-Agent", "MeekoOTA/1.0 Android");
                conn.setRequestProperty("Accept", "application/vnd.github+json");
                int code = conn.getResponseCode();
                if (code >= 200 && code < 400) return conn;
                last = new Exception("HTTP " + code + "（" + (m.isEmpty() ? "GitHub" : m) + " / " + proxyName(p) + "）");
                conn.disconnect();
            } catch (Exception e) {
                last = e;
                if (conn != null) conn.disconnect();
            }
            }
            if (last != null) continue;
        }
        throw new Exception("网络不通：" + (last == null ? "未知错误" : last.getMessage())
                + "（可在设置里填更新代理，或开着转发走 EasyTier 网络）");
    }

    private static String proxyName(Proxy p) {
        if (p == null || p == Proxy.NO_PROXY) return "直连";
        if (p.address() instanceof InetSocketAddress) {
            InetSocketAddress a = (InetSocketAddress) p.address();
            return (p.type() == Proxy.Type.SOCKS ? "socks " : "http ") + a.getHostString() + ":" + a.getPort();
        }
        return "代理";
    }

    private static List<Proxy> proxies(Context c) {
        List<Proxy> out = new ArrayList<>();
        out.add(Proxy.NO_PROXY);
        Proxy manual = parseProxy(proxySetting(c));
        if (manual != null) out.add(manual);
        if (ProxyService.isRunning()) {
            // 直连和手填代理都不通时，借用本机转发端口，走 EasyTier 虚拟网络出去
            int port = Profiles.ctrlPort(c);
            out.add(new Proxy(Proxy.Type.HTTP, InetSocketAddress.createUnresolved("127.0.0.1", port)));
        }
        return out;
    }

    public static Proxy parseProxy(String s) {
        if (s == null) return null;
        s = s.trim();
        if (s.isEmpty()) return null;
        try {
            Proxy.Type type = Proxy.Type.HTTP;
            if (s.toLowerCase(Locale.ROOT).startsWith("socks")) type = Proxy.Type.SOCKS;
            s = s.replaceAll("^[A-Za-z0-9]+://", "");
            int idx = s.lastIndexOf(':');
            if (idx <= 0) return null;
            String host = s.substring(0, idx);
            int port = Integer.parseInt(s.substring(idx + 1));
            if (port <= 0 || port > 65535) return null;
            return new Proxy(type, InetSocketAddress.createUnresolved(host, port));
        } catch (Exception e) {
            return null;
        }
    }

    private static String readAll(HttpURLConnection conn) throws Exception {
        InputStream in = conn.getInputStream();
        java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int r;
        while ((r = in.read(buf)) > 0) bos.write(buf, 0, r);
        in.close();
        conn.disconnect();
        return new String(bos.toByteArray(), "UTF-8");
    }

    private static String sha256(File f) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        InputStream in = new java.io.FileInputStream(f);
        byte[] buf = new byte[8192];
        int r;
        while ((r = in.read(buf)) > 0) md.update(buf, 0, r);
        in.close();
        StringBuilder sb = new StringBuilder();
        for (byte b : md.digest()) sb.append(String.format("%02x", b));
        return sb.toString();
    }

    /** 版本号逐段比较，1.10.0 > 1.9.9 */
    public static int compare(String a, String b) {
        String[] x = a.replaceAll("[^0-9.]", "").split("\\.");
        String[] y = b.replaceAll("[^0-9.]", "").split("\\.");
        for (int i = 0; i < Math.max(x.length, y.length); i++) {
            int xi = i < x.length && !x[i].isEmpty() ? Integer.parseInt(x[i]) : 0;
            int yi = i < y.length && !y[i].isEmpty() ? Integer.parseInt(y[i]) : 0;
            if (xi != yi) return xi > yi ? 1 : -1;
        }
        return 0;
    }
}
