package com.yamada.embypocket;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;

/**
 * 对外声明的客户端身份（User-Agent + X-Emby-Authorization 的 Client / Device / Version）。
 *
 * 有些私服只放行白名单里的播放器，所以允许在设置里切预设或填自定义 UA。
 * 真机型号与系统版本会填进 UA 的括号里（`Hills/1.11.0 (PKG110; 35)`），
 * 服务器面板上看到的「登录设备」也就是这台机器的型号，和官方客户端一致。
 */
public final class PlaybackUa {

    /** 预设客户端名 + 版本；UA 模板里的 %s 分别是型号和系统版本。 */
    static final String[] NAMES = {"默认 BP", "Hills", "SenPlayer", "CapyPlayer", "自定义"};
    static final String[] CLIENTS = {"BaiPiaoPlayer", "Hills", "SenPlayer", "CapyPlayer", "BaiPiaoPlayer"};
    static final String[] VERSIONS = {"1.0.0", "1.11.0", "1.0.0", "1.1.9", "1.0.0"};
    /** 每个预设的 UA 模板；{d} = 设备型号（不带系统版本）。 */
    private static final String[] TEMPLATES = {
            "BaiPiaoPlayer/1.0.0 ({d})",
            "Hills/1.11.0 ({d})",
            "SenPlayer/1.0.0 ({d})",
            "CapyPlayer/1.1.9 ({d})",
            ""
    };

    private static final String PREFS = "playback_ua";
    private static final String KEY_CHOICE = "choice";
    private static final String KEY_CUSTOM = "custom";

    private PlaybackUa() {}

    /** 设备型号：真机返回 PKG110 这类代号，没有时退回 "Android"。 */
    public static String deviceModel() {
        String model = Build.MODEL == null ? "" : Build.MODEL.trim();
        if (model.isEmpty() || "unknown".equalsIgnoreCase(model)) return "Android";
        return model;
    }

    /** 系统版本号，例如 35（Android 15）。 */
    public static int sdkInt() {
        return Build.VERSION.SDK_INT;
    }

    private static SharedPreferences prefs(Context c) {
        Context ctx = c == null ? PocketApp.ctx() : c;
        if (ctx == null) return null;
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public static int selected(Context c) {
        SharedPreferences p = prefs(c);
        int v = p == null ? 0 : p.getInt(KEY_CHOICE, 0);
        return Math.max(0, Math.min(NAMES.length - 1, v));
    }

    public static String custom(Context c) {
        SharedPreferences p = prefs(c);
        return p == null ? "" : p.getString(KEY_CUSTOM, "");
    }

    /** 把模板里的 {d} 换成真机型号（{s} 保留兼容，不再默认写入）。 */
    private static String fill(String template) {
        return template.replace("{d}", deviceModel()).replace("{s}", "");
    }

    /** 当前真正发给服务器的 UA。 */
    public static String value(Context c) {
        int i = selected(c);
        if (i == NAMES.length - 1) {
            String custom = custom(c).trim();
            if (custom.isEmpty()) return fill(TEMPLATES[0]);
            // 自定义里也支持 {d} 占位符，例如 "X/1.0 ({d})"
            return fill(custom);
        }
        return fill(TEMPLATES[i]);
    }

    public static String current() {
        Context c = PocketApp.ctx();
        return c == null ? fill(TEMPLATES[0]) : value(c);
    }

    /** Client 名：自定义时取 UA 第一段（`Hills/1.11.0 (...)` → `Hills`）。 */
    static String client() { return clientFor(PocketApp.ctx()); }

    static String clientFor(Context c) {
        int i = selected(c);
        if (i != NAMES.length - 1) return CLIENTS[i];
        String v = value(c);
        int cut = v.length();
        for (int k = 0; k < v.length(); k++) {
            char ch = v.charAt(k);
            if (ch == '/' || ch == ' ' || ch == '(') { cut = k; break; }
        }
        String token = v.substring(0, cut).trim();
        return token.isEmpty() ? "BaiPiaoPlayer" : token;
    }

    /** 设备字段：用真实型号，服务器后台「登录设备」显示的就是它。 */
    static String device() { return deviceModel(); }

    static String deviceFor(Context c) { return deviceModel(); }

    static String version() {
        int i = selected(PocketApp.ctx());
        if (i != NAMES.length - 1) return VERSIONS[i];
        String v = value(PocketApp.ctx());
        int slash = v.indexOf('/');
        if (slash < 0) return "1.0.0";
        int end = slash + 1;
        while (end < v.length() && (Character.isDigit(v.charAt(end)) || v.charAt(end) == '.')) end++;
        String ver = v.substring(slash + 1, end);
        return ver.isEmpty() ? "1.0.0" : ver;
    }

    public static void set(Context c, int index) {
        SharedPreferences p = prefs(c);
        if (p == null) return;
        p.edit().putInt(KEY_CHOICE, Math.max(0, Math.min(NAMES.length - 1, index))).apply();
    }

    public static void setCustom(Context c, String ua) {
        SharedPreferences p = prefs(c);
        if (p == null) return;
        p.edit().putInt(KEY_CHOICE, NAMES.length - 1)
                .putString(KEY_CUSTOM, ua == null ? "" : ua.trim()).apply();
    }

    /** 设置页副标题用：`CapyPlayer 1.1.9 · PKG110`。 */
    static String summary(Context c) {
        String ua = value(c);
        return (clientFor(c) + " " + version() + " · " + deviceModel()).trim()
                + (ua.isEmpty() ? "" : "");
    }

    static String label(Context c) {
        int i = selected(c);
        if (i == NAMES.length - 1) {
            String custom = custom(c).trim();
            return custom.isEmpty() ? "自定义（未填）" : clientFor(c) + " " + version();
        }
        return NAMES[i];
    }
}
