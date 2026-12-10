package com.yamada.embypocket;

import android.os.Handler;
import android.os.Looper;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Element;
import org.mozilla.javascript.BaseFunction;
import org.mozilla.javascript.Context;
import org.mozilla.javascript.NativeObject;
import org.mozilla.javascript.Scriptable;
import org.mozilla.javascript.ScriptableObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.HashMap;
import java.util.Map;

/**
 * 用 Rhino 跑采集模块，替它把网络和 DOM 补上。
 *
 * <p>模块就是一段 JS：读 {@code Widget.metadata} 拿标题，用 {@code Widget.http.get/post}
 * 抓页面，用 {@code $(html)} 走 jsoup 选择器。这里只负责"把它跑起来"，
 * 跑完回填 metadata；具体怎么取片源由模块自己决定。
 *
 * <p>JS 一定在后台线程跑，且带指令上限——模块写错一个死循环就能把 App 卡死。
 */
final class ModuleRunner {

    private static final String UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
          + "(KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36";
    private static final int TIMEOUT_MS = 15000;
    private static final int MAX_INSTRUCTIONS = 8_000_000;

    interface Callback {
        void done(ModuleStore.Item item, String error);
    }

    private ModuleRunner() {}

    /** 拉源码 → 执行 → 读回 metadata。结果一定回主线程。 */
    static void fetch(final android.content.Context ctx, final ModuleStore.Item item, final Callback cb) {
        new Thread(() -> {
            String error = null;
            try {
                if (item.url == null || item.url.trim().isEmpty()) throw new Exception("地址为空");
                String js = httpText(item.url.trim(), null);
                if (js == null || js.trim().isEmpty()) throw new Exception("模块内容为空");
                applyMetadata(execute(js, item.url.trim()), item);
                item.checkedAt = System.currentTimeMillis();
            } catch (Throwable t) {
                error = describe(t);
            }
            final String err = error;
            new Handler(Looper.getMainLooper()).post(() -> cb.done(item, err));
        }, "module-fetch").start();
    }

    private static String describe(Throwable t) {
        String m = t.getMessage();
        String s = t.getClass().getSimpleName();
        return m == null || m.isEmpty() ? s : s + ": " + m;
    }

    /** 执行一段模块 JS，返回 Widget.metadata 那个对象（可能为 null）。 */
    private static Scriptable execute(String source, String origin) {
        Context cx = Context.enter();
        cx.setOptimizationLevel(-1);          // Android 上没有 JIT 编译器，只能解释执行
        cx.setLanguageVersion(Context.VERSION_ES6);
        final int[] budget = {MAX_INSTRUCTIONS};
        try {
            Scriptable scope = cx.initStandardObjects();

            Scriptable widget = cx.newObject(scope);
            Scriptable metadata = cx.newObject(scope);
            ScriptableObject.putProperty(widget, "metadata", metadata);
            ScriptableObject.putProperty(widget, "http", httpApi(cx, scope));
            ScriptableObject.putProperty(widget, "origin", origin);
            // 模块常在顶层写 Widget.metadata = {...}，但也有一版把名字写成 WidgetMetadata。
            ScriptableObject.putProperty(scope, "Widget", widget);
            ScriptableObject.putProperty(scope, "WidgetMetadata", widget);
            ScriptableObject.putProperty(scope, "$", dollar(cx, scope));
            ScriptableObject.putProperty(scope, "console", console(cx, scope));

            cx.setInstructionObserverThreshold(50_000);
            cx.evaluateString(scope, source, "module", 1, null);

            Object meta = ScriptableObject.getProperty(widget, "metadata");
            return meta instanceof Scriptable ? (Scriptable) meta : null;
        } finally {
            Context.exit();
        }
    }

    private static void applyMetadata(Scriptable meta, ModuleStore.Item item) {
        if (meta == null) return;
        String title = firstString(meta, "title", "name", "moduleName");
        String version = firstString(meta, "version", "ver");
        String desc = firstString(meta, "description", "desc", "introduction");
        if (title != null && !title.isEmpty()) item.name = title;
        if (version != null) item.version = version;
        if (desc != null) item.description = desc;
    }

    private static String firstString(Scriptable s, String... keys) {
        for (String k : keys) {
            Object v = ScriptableObject.getProperty(s, k);
            if (v != null && v != Scriptable.NOT_FOUND) {
                String t = Context.toString(v);
                if (t != null && !t.isEmpty() && !"undefined".equals(t) && !"null".equals(t)) return t;
            }
        }
        return null;
    }

    /** Widget.http：同步请求，返回正文。 */
    private static Scriptable httpApi(final Context cx, final Scriptable scope) {
        Scriptable http = cx.newObject(scope);
        ScriptableObject.putProperty(http, "get", new BaseFunction() {
            @Override public Object call(Context c, Scriptable s, Scriptable thisObj, Object[] args) {
                if (args.length == 0) return "";
                String url = Context.toString(args[0]);
                Map<String, String> headers = headersOf(args, 1);
                try { return httpText(url, headers); } catch (Exception e) { return ""; }
            }
        });
        ScriptableObject.putProperty(http, "post", new BaseFunction() {
            @Override public Object call(Context c, Scriptable s, Scriptable thisObj, Object[] args) {
                if (args.length == 0) return "";
                String url = Context.toString(args[0]);
                String body = args.length > 1 ? Context.toString(args[1]) : "";
                Map<String, String> headers = headersOf(args, 2);
                try { return httpText(url, headers, body); } catch (Exception e) { return ""; }
            }
        });
        return http;
    }

    private static Map<String, String> headersOf(Object[] args, int index) {
        Map<String, String> out = new HashMap<>();
        if (args.length <= index) return out;
        Object h = args[index];
        if (!(h instanceof Scriptable)) return out;
        Scriptable sh = (Scriptable) h;
        for (Object id : sh.getIds()) {
            Object v = ScriptableObject.getProperty(sh, Context.toString(id));
            if (v != Scriptable.NOT_FOUND && v != null) out.put(Context.toString(id), Context.toString(v));
        }
        return out;
    }

    private static BaseFunction dollar(final Context cx, final Scriptable scope) {
        return new BaseFunction() {
            @Override public Object call(Context c, Scriptable s, Scriptable thisObj, Object[] args) {
                if (args.length == 0 || args[0] == null) return null;
                String html = Context.toString(args[0]);
                try { return Jsoup.parse(html); } catch (Exception e) { return null; }
            }
        };
    }

    private static Scriptable console(final Context cx, final Scriptable scope) {
        Scriptable console = cx.newObject(scope);
        BaseFunction log = new BaseFunction() {
            @Override public Object call(Context c, Scriptable s, Scriptable thisObj, Object[] args) {
                StringBuilder sb = new StringBuilder();
                for (Object a : args) { if (sb.length() > 0) sb.append(' '); sb.append(Context.toString(a)); }
                android.util.Log.d("bp-module", sb.toString());
                return null;
            }
        };
        ScriptableObject.putProperty(console, "log", log);
        ScriptableObject.putProperty(console, "warn", log);
        ScriptableObject.putProperty(console, "error", log);
        return console;
    }

    /** 抓一段文本（跟随重定向），失败抛异常。 */
    static String httpText(String url, Map<String, String> headers) throws Exception {
        return httpText(url, headers, null);
    }

    static String httpText(String url, Map<String, String> headers, String postBody) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setConnectTimeout(TIMEOUT_MS);
        conn.setReadTimeout(TIMEOUT_MS);
        conn.setInstanceFollowRedirects(true);
        conn.setRequestProperty("User-Agent", UA);
        conn.setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9");
        if (headers != null) for (Map.Entry<String, String> e : headers.entrySet()) conn.setRequestProperty(e.getKey(), e.getValue());
        if (postBody != null) {
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
            conn.getOutputStream().write(postBody.getBytes("UTF-8"));
        }
        try {
            int code = conn.getResponseCode();
            InputStream in = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
            if (in == null) throw new Exception("HTTP " + code);
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            byte[] tmp = new byte[8192];
            int n;
            while ((n = in.read(tmp)) > 0) buf.write(tmp, 0, n);
            in.close();
            return new String(buf.toByteArray(), "UTF-8");
        } finally {
            conn.disconnect();
        }
    }
}
