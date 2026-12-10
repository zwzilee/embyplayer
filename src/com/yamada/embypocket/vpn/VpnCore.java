package com.yamada.embypocket.vpn;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Starts, stops and supervises the two native pieces the tunnel is made of.
 *
 * <p>Layout:
 * <pre>
 *   tun fd  ──(libhevtun.so)──►  127.0.0.1:socksPort  ──(libmihomo.so)──►  node
 * </pre>
 *
 * <p>Both binaries are shipped inside {@code lib/&lt;abi&gt;/lib*.so} because Android 10
 * only allows executing files out of the native library directory. They are
 * renamed to {@code lib*.so} so the packager extracts them there — the file name
 * is the only thing that changes, the ELF payload is the upstream executable.
 */
public final class VpnCore {

    private static final String TAG = "VpnCore";

    private static Process mihomo;
    private static Process tunnel;

    public static String exe(Context c, String libName) {
        ApplicationInfo ai = c.getApplicationInfo();
        File f = new File(ai.nativeLibraryDir, libName);
        return f.getAbsolutePath();
    }

    public static boolean hasBinaries(Context c) {
        return new File(exe(c, "libmihomo.so")).exists()
                && new File(exe(c, "libhevtun.so")).exists();
    }

    /** Bumped whenever the shipped default.yaml changes shape. */
    private static final String CFG_MARK = "# bp-config-ver: 2";

    /**
     * Extract the bundled default config the first time the page is opened.
     *
     * <p>The built-in config is also refreshed when its version marker does not
     * match: an older release could leave a rewritten file on disk, and a stale
     * one would otherwise survive every update. Imported subscriptions are left
     * alone — those belong to the user.
     */
    public static void ensureDefaultConfig(Context c) {
        File cfg = VpnPrefs.configFile(c);
        boolean builtin = VpnPrefs.subscription(c).isEmpty();
        if (builtin && !head(cfg, 512).contains(CFG_MARK)) {
            copyBuiltin(c, cfg);
            return;
        }
        if (cfg.exists() && cfg.length() > 0) return;
        copyBuiltin(c, cfg);
    }

    private static String head(File f, int max) {
        if (!f.exists()) return "";
        try (InputStream in = new java.io.FileInputStream(f)) {
            byte[] buf = new byte[Math.min(max, (int) Math.max(1, f.length()))];
            int n = in.read(buf);
            if (n <= 0) return "";
            return new String(buf, 0, n, StandardCharsets.UTF_8);
        } catch (Throwable t) {
            return "";
        }
    }

    private static void copyBuiltin(Context c, File cfg) {
        try (InputStream in = c.getAssets().open("vpn/default.yaml");
             OutputStream out = new FileOutputStream(cfg)) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        } catch (Throwable t) {
            Log.w(TAG, "assets/vpn/default.yaml missing, writing inline default", t);
            write(cfg, inlineDefault(VpnPrefs.socksPort(c), VpnPrefs.apiPort(c)));
        }
    }

    private static String inlineDefault(int socks, int api) {
        return "mixed-port: " + socks + "\n"
                + "allow-lan: false\n"
                + "bind-address: 127.0.0.1\n"
                + "mode: rule\n"
                + "log-level: warning\n"
                + "external-controller: 127.0.0.1:" + api + "\n"
                + "tun:\n  enable: false\n"
                + "dns:\n  enable: true\n  listen: 127.0.0.1:1053\n  enhanced-mode: fake-ip\n"
                + "  fake-ip-range: 198.18.0.1/16\n  nameserver:\n    - 223.5.5.5\n    - 119.29.29.29\n"
                + "proxies: []\n"
                + "proxy-groups:\n  - name: PROXY\n    type: select\n    proxies:\n      - DIRECT\n"
                + "rules:\n  - MATCH,PROXY\n";
    }

    private static void write(File f, String text) {
        try (OutputStream out = new FileOutputStream(f)) {
            out.write(text.getBytes(StandardCharsets.UTF_8));
        } catch (IOException ignored) {}
    }

    /** Pull a Clash/Mihomo subscription and store it as the live config. */
    public static boolean fetchSubscription(Context c, String url) throws IOException {
        if (url == null || url.trim().isEmpty()) throw new IOException("订阅地址为空");
        HttpURLConnection conn = (HttpURLConnection) new URL(url.trim()).openConnection();
        conn.setConnectTimeout(15000);
        conn.setReadTimeout(30000);
        conn.setRequestProperty("User-Agent", "clash.meta");
        int code = conn.getResponseCode();
        if (code != 200) throw new IOException("HTTP " + code);
        File tmp = new File(VpnPrefs.dir(c), "sub.tmp");
        try (InputStream in = conn.getInputStream(); OutputStream out = new FileOutputStream(tmp)) {
            byte[] buf = new byte[16384];
            int n;
            long total = 0;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                total += n;
                if (total > 8L * 1024 * 1024) throw new IOException("订阅过大");
            }
        }
        File dst = VpnPrefs.configFile(c);
        if (!tmp.renameTo(dst)) {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
            throw new IOException("写入配置失败");
        }
        VpnPrefs.lastUpdate(c, System.currentTimeMillis());
        return true;
    }

    /** Overlay the runtime ports onto whatever the subscription declared. */
    private static void patchPorts(File cfg, int socks, int api) {
        try {
            List<String> lines = new ArrayList<>();
            java.io.BufferedReader r = new java.io.BufferedReader(
                    new java.io.InputStreamReader(new java.io.FileInputStream(cfg), StandardCharsets.UTF_8));
            String ln;
            boolean sawMixed = false;
            while ((ln = r.readLine()) != null) {
                String t = ln.trim();
                // Only top-level keys are ours. A proxy entry carries its own
                // indented `port:` line, and trimming first used to swallow those
                // too — the nodes then parsed as port-less and mihomo died with
                // "proxy 0: '' has unset fields: port".
                boolean top = t.equals(ln);
                if (top && (t.startsWith("mixed-port:") || t.startsWith("port:") || t.startsWith("socks-port:"))) {
                    if (!sawMixed) {
                        lines.add("mixed-port: " + socks);
                        sawMixed = true;
                    }
                    continue;
                }
                if (top && t.startsWith("external-controller:")) {
                    lines.add("external-controller: 127.0.0.1:" + api);
                    continue;
                }
                if (top && (t.startsWith("allow-lan:") || t.startsWith("bind-address:"))) continue;
                lines.add(ln);
            }
            r.close();
            if (!sawMixed) lines.add(0, "mixed-port: " + socks);
            lines.add("allow-lan: false");
            lines.add("bind-address: 127.0.0.1");
            write(cfg, String.join("\n", lines) + "\n");
        } catch (Throwable t) {
            Log.w(TAG, "patchPorts failed", t);
        }
    }

    public static synchronized void startMihomo(Context c, int socksPort, int apiPort) throws IOException {
        stopMihomo();
        VpnCore.ensureDefaultConfig(c);
        File cfg = VpnPrefs.configFile(c);
        patchPorts(cfg, socksPort, apiPort);
        File home = VpnPrefs.dir(c);
        List<String> cmd = new ArrayList<>();
        cmd.add(exe(c, "libmihomo.so"));
        cmd.add("-d");
        cmd.add(home.getAbsolutePath());
        cmd.add("-f");
        cmd.add(cfg.getAbsolutePath());
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.directory(home);
        pb.redirectErrorStream(true);
        // Truncate rather than append: the tail is what surfaces in the failure
        // message, so a stale log from the previous run would hide the real cause.
        pb.redirectOutput(ProcessBuilder.Redirect.to(VpnPrefs.logFile(c)));
        mihomo = pb.start();
        Log.i(TAG, "mihomo pid=" + pid(mihomo));
    }

    public static synchronized void stopMihomo() {
        if (mihomo != null) {
            try { mihomo.destroy(); } catch (Throwable ignored) {}
            mihomo = null;
        }
    }

    /**
     * Hand the tun descriptor to the userspace stack.
     *
     * <p>{@code exec 9<&<fd>} duplicates the descriptor to a fixed number inside the
     * shell, which clears O_CLOEXEC (dup2 semantics), and the following {@code exec}
     * replaces the shell in place — so the tunnel process keeps the tun on fd 9 and
     * nothing else survives from the shell.
     *
     * <p>The caller is responsible for passing a descriptor that exec will not close:
     * the one VpnService returns is tagged O_CLOEXEC, so {@code VpnServiceTv} passes a
     * {@code dup()} of it instead.
     */
    public static synchronized void startTunnel(Context c, int tunFd, int socksPort) throws IOException {
        stopTunnel();
        // tun2socks takes the descriptor as a number and wraps it as-is: no shell,
        // no /proc reopen (which an untrusted_app is denied outright), and no
        // dependency on the descriptor being small enough for a redirection.
        // The copy made by VpnServiceTv already lost O_CLOEXEC, so it stays valid
        // across exec.
        List<String> cmd = new ArrayList<>();
        cmd.add(exe(c, "libtun2socks.so"));
        cmd.add("--device");
        cmd.add("fd://" + tunFd);
        cmd.add("--proxy");
        cmd.add("socks5://127.0.0.1:" + socksPort);
        cmd.add("--loglevel");
        cmd.add("warn");
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.directory(VpnPrefs.dir(c));
        pb.redirectInput(ProcessBuilder.Redirect.INHERIT);
        pb.redirectErrorStream(true);
        pb.redirectOutput(ProcessBuilder.Redirect.appendTo(VpnPrefs.logFile(c)));
        tunnel = pb.start();
        try { Thread.sleep(400); } catch (InterruptedException ignored) {}
        if (!tunnel.isAlive()) {
            throw new IOException("隧道进程立即退出：" + lastError(c));
        }
        Log.i(TAG, "tunnel pid=" + pid(tunnel) + " fd=" + tunFd);
    }

    public static synchronized void stopTunnel() {
        if (tunnel != null) {
            try { tunnel.destroy(); } catch (Throwable ignored) {}
            tunnel = null;
        }
    }

    public static synchronized void stopAll() {
        stopTunnel();
        stopMihomo();
    }

    /** Wait until the socks port answers; the core needs a moment to bind. */
    public static boolean waitPort(int port, long timeoutMs) {
        long end = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < end) {
            try (Socket s = new Socket()) {
                s.connect(new InetSocketAddress("127.0.0.1", port), 350);
                return true;
            } catch (Throwable ignored) {}
            try { Thread.sleep(180); } catch (InterruptedException e) { return false; }
        }
        return false;
    }

    public static boolean running() {
        return mihomo != null && mihomo.isAlive();
    }

    /**
     * Tell mihomo to switch mode through its REST API (rule / global / direct).
     * Plain HttpURLConnection keeps this free of an OkHttp dependency.
     */
    public static void setMode(final int apiPort, final String mode) {
        new Thread(() -> {
            HttpURLConnection conn = null;
            try {
                conn = (HttpURLConnection) new URL("http://127.0.0.1:" + apiPort + "/configs")
                        .openConnection();
                conn.setRequestMethod("PATCH");
                conn.setDoOutput(true);
                conn.setConnectTimeout(2500);
                conn.setReadTimeout(2500);
                conn.setRequestProperty("Content-Type", "application/json");
                byte[] body = ("{\"mode\":\"" + mode + "\"}").getBytes(StandardCharsets.UTF_8);
                conn.setFixedLengthStreamingMode(body.length);
                try (OutputStream out = conn.getOutputStream()) {
                    out.write(body);
                }
                conn.getResponseCode();
            } catch (Throwable ignored) {
            } finally {
                if (conn != null) conn.disconnect();
            }
        }, "vpn-mode").start();
    }

    private static String pid(Process p) {
        try {
            java.lang.reflect.Field f = p.getClass().getDeclaredField("pid");
            f.setAccessible(true);
            return String.valueOf(f.getInt(p));
        } catch (Throwable t) {
            return "?";
        }
    }

    /** Best-effort tail of the core log for the diagnostics row. */
    public static String tail(Context c, int lines) {
        File f = VpnPrefs.logFile(c);
        if (!f.exists()) return "";
        try (java.io.RandomAccessFile raf = new java.io.RandomAccessFile(f, "r")) {
            long len = raf.length();
            int take = (int) Math.min(len, 6000);
            raf.seek(len - take);
            byte[] buf = new byte[take];
            raf.readFully(buf);
            String[] all = new String(buf, StandardCharsets.UTF_8).split("\n");
            StringBuilder sb = new StringBuilder();
            int from = Math.max(0, all.length - lines);
            for (int i = from; i < all.length; i++) sb.append(all[i]).append('\n');
            return sb.toString();
        } catch (Throwable t) {
            return "";
        }
    }

    /** One-line digest of the last few core log lines, for failure messages. */
    public static String lastError(Context c) {
        String t = tail(c, 4).trim().replace('\n', ' ').replace('\r', ' ');
        if (t.isEmpty()) return "内核没有输出任何日志";
        if (t.length() > 300) t = t.substring(t.length() - 300);
        return t;
    }

    /** Kill any leftover process from a previous process death. */
    public static void reap() {
        stopAll();
    }

    private VpnCore() {}
}
