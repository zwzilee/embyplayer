package com.yamada.embypocket;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

/**
 * 手机扫码配置服务器：电视上起一个极小的 HTTP 服务，手机浏览器打开后填地址、账号、密码，
 * 提交回来直接交给页面去登录。
 *
 * <p>只用 {@code java.net}，不依赖任何 Web 框架；端口由系统分配（0），只处理三条路由：
 * {@code GET /} 表单、{@code POST /apply} 提交、其它一律 404。</p>
 */
final class SetupServer {

    interface Listener {
        /** 手机提交了表单。运行在后台线程，回调里不要直接碰 View。 */
        void onSubmitted(String address, String username, String password);

        /**
         * 手机页面上某个输入框刚被改过（实时同步）。运行在后台线程。
         *
         * @param key   {@code name} / {@code url} / {@code port} / {@code path} / {@code user} / {@code pass}
         * @param value 新值，可能为空串
         */
        default void onField(String key, String value) {
        }
    }

    private final Listener listener;
    private ServerSocket socket;
    private Thread acceptLoop;
    private volatile boolean running;
    private int port = -1;
    private volatile String lastError = "";

    SetupServer(Listener listener) {
        this.listener = listener;
    }

    int port() {
        return port;
    }

    String lastError() {
        return lastError;
    }

    /** @return 是否成功监听；失败时 {@link #lastError()} 有原因。 */
    boolean start() {
        if (running) return true;
        try {
            ServerSocket server = new ServerSocket(0);
            server.setReuseAddress(true);
            socket = server;
            port = server.getLocalPort();
            running = true;
            acceptLoop = new Thread(this::acceptForever, "setup-http");
            acceptLoop.setDaemon(true);
            acceptLoop.start();
            return true;
        } catch (IOException e) {
            lastError = e.getMessage() == null ? e.toString() : e.getMessage();
            port = -1;
            running = false;
            return false;
        }
    }

    void stop() {
        running = false;
        ServerSocket s = socket;
        socket = null;
        if (s != null) {
            try {
                s.close();
            } catch (IOException ignored) {
            }
        }
        Thread t = acceptLoop;
        acceptLoop = null;
        if (t != null) t.interrupt();
        port = -1;
    }

    /** 电视在局域网里的 IPv4 地址，找不到时退化成 127.0.0.1。 */
    static String lanAddress() {
        String fallback = "";
        try {
            for (NetworkInterface nif : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!nif.isUp() || nif.isLoopback()) continue;
                for (InetAddress addr : Collections.list(nif.getInetAddresses())) {
                    if (!(addr instanceof Inet4Address) || addr.isLoopbackAddress()) continue;
                    String host = addr.getHostAddress();
                    if (host == null || host.isEmpty()) continue;
                    if (host.startsWith("192.168.") || host.startsWith("10.") || isPrivate172(host)) {
                        return host;
                    }
                    if (fallback.isEmpty()) fallback = host;
                }
            }
        } catch (Exception ignored) {
        }
        return fallback.isEmpty() ? "127.0.0.1" : fallback;
    }

    private static boolean isPrivate172(String host) {
        if (!host.startsWith("172.")) return false;
        int dot = host.indexOf('.', 4);
        if (dot < 0) return false;
        try {
            int second = Integer.parseInt(host.substring(4, dot));
            return second >= 16 && second <= 31;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    /** 手机要打开的地址。 */
    String address() {
        return "http://" + lanAddress() + ":" + Math.max(port, 0) + "/";
    }

    private void acceptForever() {
        while (running) {
            ServerSocket s = socket;
            if (s == null) break;
            try {
                Socket client = s.accept();
                Thread worker = new Thread(() -> handle(client), "setup-http-client");
                worker.setDaemon(true);
                worker.start();
            } catch (IOException e) {
                if (!running) break;
            }
        }
    }

    private void handle(Socket client) {
        try (Socket c = client) {
            c.setSoTimeout(8000);
            InputStream in = new BufferedInputStream(c.getInputStream());
            String requestLine = readLine(in);
            if (requestLine == null || requestLine.isEmpty()) return;

            int contentLength = 0;
            String header;
            while ((header = readLine(in)) != null && !header.isEmpty()) {
                int colon = header.indexOf(':');
                if (colon <= 0) continue;
                if (header.substring(0, colon).trim().equalsIgnoreCase("content-length")) {
                    try {
                        contentLength = Integer.parseInt(header.substring(colon + 1).trim());
                    } catch (NumberFormatException ignored) {
                        contentLength = 0;
                    }
                }
            }

            String[] parts = requestLine.split(" ");
            String method = parts.length > 0 ? parts[0] : "GET";
            String target = parts.length > 1 ? parts[1] : "/";
            int q = target.indexOf('?');
            String path = q >= 0 ? target.substring(0, q) : target;
            String query = q >= 0 ? target.substring(q + 1) : "";

            if ("GET".equals(method) && ("/".equals(path) || "/index.html".equals(path))) {
                respond(c, 200, pageForm(address()), "text/html; charset=utf-8");
                return;
            }
            if ("GET".equals(method) && "/favicon.ico".equals(path)) {
                respond(c, 204, "", "text/plain");
                return;
            }
            if ("GET".equals(method) && "/field".equals(path)) {
                Map<String, String> single = parseForm(query);
                String key = trim(single.get("k"));
                String value = single.get("v") == null ? "" : single.get("v");
                if (!key.isEmpty()) listener.onField(key, value);
                respond(c, 204, "", "text/plain");
                return;
            }
            if ("POST".equals(method) && "/apply".equals(path)) {
                byte[] body = new byte[Math.max(0, Math.min(contentLength, 64 * 1024))];
                int read = 0;
                while (read < body.length) {
                    int n = in.read(body, read, body.length - read);
                    if (n < 0) break;
                    read += n;
                }
                Map<String, String> form = parseForm(new String(body, 0, read, StandardCharsets.UTF_8));
                String address = trim(form.get("url"));
                String user = trim(form.get("user"));
                String pass = form.get("pass") == null ? "" : form.get("pass");
                if (address.isEmpty()) {
                    respond(c, 200, pageResult(false, "没填服务器地址", ""), "text/html; charset=utf-8");
                    return;
                }
                listener.onSubmitted(address, user, pass);
                respond(c, 200, pageResult(true, "已发送到电视", address), "text/html; charset=utf-8");
                return;
            }
            respond(c, 404, "<!doctype html><meta charset=utf-8><p>404", "text/html; charset=utf-8");
        } catch (Exception ignored) {
            // 手机中途关页面会打断 socket，这里不需要做任何事
        }
    }

    private static String trim(String v) {
        return v == null ? "" : v.trim();
    }

    private static Map<String, String> parseForm(String body) {
        Map<String, String> out = new HashMap<>();
        if (body == null || body.isEmpty()) return out;
        for (String pair : body.split("&")) {
            int eq = pair.indexOf('=');
            if (eq <= 0) continue;
            try {
                String key = URLDecoder.decode(pair.substring(0, eq), "UTF-8");
                String value = URLDecoder.decode(pair.substring(eq + 1), "UTF-8");
                out.put(key, value);
            } catch (Exception ignored) {
            }
        }
        return out;
    }

    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream(96);
        int c;
        while ((c = in.read()) != -1) {
            if (c == '\n') break;
            if (c != '\r') buf.write(c);
            if (buf.size() > 4096) break;
        }
        if (c == -1 && buf.size() == 0) return null;
        return new String(buf.toByteArray(), StandardCharsets.UTF_8);
    }

    private static void respond(Socket c, int code, String body, String contentType) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        String head = "HTTP/1.1 " + code + " " + (code == 200 ? "OK" : code == 204 ? "No Content" : "Not Found") + "\r\n"
                + "Content-Type: " + contentType + "\r\n"
                + "Content-Length: " + bytes.length + "\r\n"
                + "Cache-Control: no-store\r\n"
                + "Connection: close\r\n\r\n";
        OutputStream out = c.getOutputStream();
        out.write(head.getBytes(StandardCharsets.UTF_8));
        if (code != 204) out.write(bytes);
        out.flush();
    }

    private static final String STYLE = ""
            + "*{box-sizing:border-box}"
            + "body{margin:0;padding:24px 18px 40px;background:#0e1013;color:#f2f4f7;"
            + "font:16px/1.5 -apple-system,BlinkMacSystemFont,'Segoe UI','PingFang SC','Microsoft YaHei',sans-serif}"
            + ".card{max-width:420px;margin:0 auto;background:#171a1f;border:1px solid #262b33;border-radius:18px;padding:22px}"
            + "h1{font-size:20px;margin:0 0 4px}p.sub{margin:0 0 18px;color:#9ba3ae;font-size:14px}"
            + "label{display:block;margin:14px 0 6px;font-size:13px;color:#9ba3ae}"
            + "input{width:100%;padding:13px 14px;font-size:16px;color:#f2f4f7;background:#0f1216;"
            + "border:1px solid #2b313a;border-radius:12px;outline:none}"
            + "input:focus{border-color:#e8b04b}"
            + "button{width:100%;margin-top:22px;padding:15px;font-size:17px;font-weight:600;color:#111;"
            + "background:#e8b04b;border:0;border-radius:12px}"
            + ".row{display:flex;gap:10px}.row>div{flex:1;min-width:0}"
            + ".tip{margin-top:14px;font-size:12px;color:#6b737e}"
            + ".ok{color:#5ad19a}.bad{color:#ff7a7a}";

    static String pageForm(String address) {
        return "<!doctype html><html lang=zh-CN><meta charset=utf-8>"
                + "<meta name=viewport content='width=device-width,initial-scale=1'>"
                + "<title>连接电视</title><style>" + STYLE + "</style>"
                + "<div class=card><h1>连接电视</h1>"
                + "<p class=sub>边填边同步到电视，填完点发送，电视会自动登录并保存。</p>"
                + "<form method=post action=/apply>"
                + "<label>服务器地址</label>"
                + "<input name=url data-k=url required autocomplete=off autocapitalize=off spellcheck=false "
                + "placeholder='http://192.168.1.10:8096 或 域名/路径'>"
                + "<div class=row>"
                + "<div><label>端口</label><input name=port data-k=port inputmode=numeric placeholder='可空'></div>"
                + "<div><label>路径</label><input name=path data-k=path placeholder='可空'></div>"
                + "</div>"
                + "<label>用户名</label>"
                + "<input name=user data-k=user autocomplete=username placeholder='账号（没有密码时可留空）'>"
                + "<label>密码</label>"
                + "<input name=pass data-k=pass type=password autocomplete=current-password placeholder='可为空'>"
                + "<label>名称（可选）</label>"
                + "<input name=name data-k=name placeholder='电视上显示的名字'>"
                + "<button type=submit>发送到电视</button></form>"
                + "<p class=tip>电视上这页的地址：" + escape(address) + "<br>手机要连同一个 Wi-Fi。</p>"
                + "<script>"
                + "var t={};document.querySelectorAll('input[data-k]').forEach(function(el){"
                + "el.addEventListener('input',function(){var k=el.dataset.k,v=el.value;"
                + "clearTimeout(t[k]);t[k]=setTimeout(function(){"
                + "fetch('/field?k='+k+'&v='+encodeURIComponent(v),{cache:'no-store'}).catch(function(){});"
                + "},220);});});"
                + "</script>"
                + "</div></html>";
    }

    static String pageResult(boolean ok, String status, String address) {
        return "<!doctype html><html lang=zh-CN><meta charset=utf-8>"
                + "<meta name=viewport content='width=device-width,initial-scale=1'>"
                + "<title>已发送</title><style>" + STYLE + "</style>"
                + "<div class=card><h1 class=" + (ok ? "ok" : "bad") + ">" + status + "</h1>"
                + "<p class=sub>" + (address.isEmpty() ? "" : escape(address)) + "</p>"
                + "<p class=tip>电视上会显示登录结果。这个页面可以关掉了。</p></div></html>";
    }

    private static String escape(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }
}
