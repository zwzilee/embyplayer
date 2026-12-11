package com.yamada.embypocket;

import android.content.Context;
import android.content.SharedPreferences;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;

/** Independent, immediately persisted danmaku preferences. Never touches server credentials. */
public final class DanmakuPrefs {
    public static final String DEFAULT_API = "https://api.dandanplay.net";
    private DanmakuPrefs() {}
    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences("danmaku", Context.MODE_PRIVATE);
    }
    public static boolean enabled(Context context) {
        return prefs(context).getBoolean("enabled", true);
    }
    /** A canonical root or /api/v2 base; stale invalid values safely fall back to the default. */
    public static String api(Context context) {
        try { return normalize(prefs(context).getString("api", DEFAULT_API)); }
        catch (IllegalArgumentException invalid) { return DEFAULT_API; }
    }
    /** 0 unchanged, 1 simplified Chinese, 2 traditional Chinese. */
    public static int conversion(Context context) {
        int value = prefs(context).getInt("conversion", 0);
        return value >= 0 && value <= 2 ? value : 0;
    }
    public static void setEnabled(Context context, boolean enabled) {
        prefs(context).edit().putBoolean("enabled", enabled).apply();
    }
    public static void setApi(Context context, String api) {
        String value = normalize(api); // Validate before touching the previously saved URL.
        prefs(context).edit().putString("api", value).apply();
    }
    /** API editor atomically saves its URL and optional identity in the same private file. */
    public static void setApiIdentity(Context context, String api, String appId, String appSecret) {
        String value = normalize(api);
        prefs(context).edit().putString("api", value)
                .putString("app_id", appId == null ? "" : appId.trim())
                .putString("app_secret", appSecret == null ? "" : appSecret).apply();
    }
    public static void setConversion(Context context, int conversion) {
        if (conversion < 0 || conversion > 2) throw new IllegalArgumentException("繁简转换仅支持 0、1、2");
        prefs(context).edit().putInt("conversion", conversion).apply();
    }
    /** Keep the chosen episode so the next play of the same episode skips the search. */
    public static boolean remember(Context context) {
        return prefs(context).getBoolean("remember", true);
    }
    public static void setRemember(Context context, boolean remember) {
        prefs(context).edit().putBoolean("remember", remember).apply();
    }
    /** Maximum remembered episodes; the oldest lines are dropped first. */
    private static final int MEMO_LIMIT = 400;
    /** "\t" separated source#series#season#episode key -> memo line for one episode. */
    private static String memoKey(String source, String series, int season, int episode) {
        return safe(source) + "#" + safe(series) + "#" + Math.max(0, season) + "#" + Math.max(0, episode);
    }
    private static String safe(String value) {
        return value == null ? "" : value.replace('=', ' ').replace('\t', ' ').replace('\n', ' ').trim();
    }
    /** Remembered episode id and label for this exact source/series/season/episode, else null. */
    public static String[] memo(Context context, String source, String series, int season, int episode) {
        if (!remember(context) || series == null || series.isEmpty() || episode <= 0) return null;
        String key = memoKey(source, series, season, episode);
        for (String line : prefs(context).getString("memo", "").split("\n")) {
            int split = line.indexOf('=');
            if (split <= 0 || !line.substring(0, split).equals(key)) continue;
            String rest = line.substring(split + 1);
            int tab = rest.indexOf('\t');
            String id = tab < 0 ? rest : rest.substring(0, tab);
            try {
                if (Long.parseLong(id) <= 0) return null;
                return new String[]{id, tab < 0 ? "" : rest.substring(tab + 1)};
            } catch (NumberFormatException invalid) {
                return null;
            }
        }
        return null;
    }
    /** Adds or replaces one remembered episode; a no-op when remembering is switched off. */
    public static void setMemo(Context context, String source, String series, int season, int episode, long id, String label) {
        if (!remember(context) || series == null || series.isEmpty() || episode <= 0 || id <= 0) return;
        String key = memoKey(source, series, season, episode);
        StringBuilder kept = new StringBuilder();
        int lines = 0;
        for (String line : prefs(context).getString("memo", "").split("\n")) {
            int split = line.indexOf('=');
            if (split <= 0) continue;
            if (line.substring(0, split).equals(key)) continue;
            if (lines >= MEMO_LIMIT - 1) break;
            kept.append(line).append('\n');
            lines++;
        }
        kept.append(key).append('=').append(id).append('\t').append(safe(label));
        prefs(context).edit().putString("memo", kept.toString()).apply();
    }
    /** Removes one remembered episode, used when the mirror no longer serves it. */
    public static void dropMemo(Context context, String source, String series, int season, int episode) {
        String key = memoKey(source, series, season, episode);
        StringBuilder kept = new StringBuilder();
        boolean removed = false;
        for (String line : prefs(context).getString("memo", "").split("\n")) {
            int split = line.indexOf('=');
            if (split <= 0) continue;
            if (line.substring(0, split).equals(key)) { removed = true; continue; }
            kept.append(line).append('\n');
        }
        if (removed) prefs(context).edit().putString("memo", kept.toString()).apply();
    }
    public static int memoCount(Context context) {
        int count = 0;
        for (String line : prefs(context).getString("memo", "").split("\n"))
            if (line.indexOf('=') > 0) count++;
        return count;
    }
    public static void clearMemo(Context context) {
        prefs(context).edit().remove("memo").apply();
    }

    /* --- appearance: lane cap, glyph scale, leading, opacity, scroll speed ---
     * Every value is an integer with a hard band, so a stale or hand-edited preference can never
     * push a negative text size or a zero-length scroll into the renderer. */

    /** 0 keeps the automatic lane count; 1..8 caps it. */
    public static int maxLines(Context context) {
        return band(prefs(context).getInt("lines", 0), 0, 8);
    }
    public static void setMaxLines(Context context, int lines) {
        prefs(context).edit().putInt("lines", band(lines, 0, 8)).apply();
    }
    /** Percent of the tuned 19dp glyph size. */
    public static int scale(Context context) {
        return band(prefs(context).getInt("scale", 100), 50, 150);
    }
    public static void setScale(Context context, int percent) {
        prefs(context).edit().putInt("scale", band(percent, 50, 150)).apply();
    }
    /** Extra dp between lanes on top of the glyph height. */
    public static int spacing(Context context) {
        return band(prefs(context).getInt("spacing", 7), 0, 24);
    }
    public static void setSpacing(Context context, int dp) {
        prefs(context).edit().putInt("spacing", band(dp, 0, 24)).apply();
    }
    /** Percent opacity of both the outline and the fill. */
    public static int alpha(Context context) {
        return band(prefs(context).getInt("alpha", 100), 20, 100);
    }
    public static void setAlpha(Context context, int percent) {
        prefs(context).edit().putInt("alpha", band(percent, 20, 100)).apply();
    }
    /** Percent of the tuned scroll speed; 100 is the default crossing time. */
    public static int speed(Context context) {
        return band(prefs(context).getInt("speed", 100), 50, 200);
    }
    public static void setSpeed(Context context, int percent) {
        prefs(context).edit().putInt("speed", band(percent, 50, 200)).apply();
    }
    private static int band(int value, int low, int high) {
        return value < low ? low : (value > high ? high : value);
    }
    private static String normalize(String input) {
        String value = input == null ? "" : input.trim();
        if (value.isEmpty()) return DEFAULT_API;
        String error = "请输入 dandanplay 兼容的 http/https 根地址或 /api/v2 地址，不能包含账号、查询参数或片段";
        try {
            URI uri = new URI(value);
            String scheme = uri.getScheme();
            if (scheme == null || !("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))
                    || uri.isOpaque() || uri.getHost() == null || uri.getRawUserInfo() != null
                    || uri.getRawQuery() != null || uri.getRawFragment() != null
                    || uri.getPort() == 0 || uri.getPort() > 65535) throw new IllegalArgumentException(error);
            String path = uri.getRawPath();
            if (path == null) path = "";
            if (!(path.isEmpty() || "/".equals(path) || "/api/v2".equals(path) || "/api/v2/".equals(path)))
                throw new IllegalArgumentException(error);
            // Reject dangling ':' as well as all unparsed/ambiguous authorities.
            String host = uri.getHost().toLowerCase(Locale.ROOT);
            String authority = host + (uri.getPort() < 0 ? "" : ":" + uri.getPort());
            if (!authority.equalsIgnoreCase(uri.getRawAuthority())) throw new IllegalArgumentException(error);
            return scheme.toLowerCase(Locale.ROOT) + "://" + authority
                    + (path.startsWith("/api/v2") ? "/api/v2" : "");
        } catch (URISyntaxException invalid) {
            throw new IllegalArgumentException(error, invalid);
        }
    }
}
