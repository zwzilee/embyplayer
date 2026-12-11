package com.yamada.embypocket;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Locale;

/**
 * One place that decides which trailer belongs to an item: a direct file from the server first,
 * then the server's YouTube link, then a YouTube search, then Douban.
 *
 * Shared by the home carousel and the detail page so both surface the same clip for the same
 * show instead of drifting apart.
 */
final class TrailerPick {

    private TrailerPick() {}

    private static final String PREFS = "player_prefs";
    private static final String KEY_STRICT_CJK = "trailer_strict_cjk";

    /** 严格模式（默认开）：中文片找不到豆瓣预告时不再退回 YouTube，避免二手搬运。 */
    static boolean strictCjk(Context c) {
        android.content.Context ctx = c == null ? PocketApp.ctx() : c;
        if (ctx == null) return true;
        return ctx.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE)
                .getBoolean(KEY_STRICT_CJK, true);
    }

    static void setStrictCjk(Context c, boolean on) {
        android.content.Context ctx = c == null ? PocketApp.ctx() : c;
        if (ctx == null) return;
        ctx.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE)
                .edit().putBoolean(KEY_STRICT_CJK, on).apply();
    }

    /** 上一次成功解析的来源，给详情页 / 日志显示，方便判断到底用了哪一路。 */
    static volatile String lastSource = "";

    /** 取 URL 的 host；相对路径 / 解析失败返回空串。 */
    static String hostOf(String url) {
        if (url == null || url.isEmpty()) return "";
        String value = url.trim();
        if (!value.contains("://")) return "";
        try {
            java.net.URL u = new java.net.URL(value);
            String host = u.getHost();
            return host == null ? "" : host.toLowerCase(Locale.ROOT);
        } catch (Throwable t) {
            return "";
        }
    }

    private static int parseInt(String text, int fallback) {
        try { return Integer.parseInt(text.trim()); } catch (Throwable t) { return fallback; }
    }

    /** Blocking: call from a worker thread. Returns "" when nothing was found. */
    static String resolve(Server server, String itemId, String title) {
        String direct = "";
        String youtube = "";
        int year = 0;
        String ownHost = hostOf(EmbyApi.base(server));
        if (server != null && itemId != null && !itemId.isEmpty()) {
            try {
                JSONObject result = EmbyApi.itemDetail(server, itemId);
                JSONObject json = result == null ? null : result.optJSONObject("json");
                if (json != null) year = parseInt(json.optString("ProductionYear", ""), 0);
                JSONArray list = json == null ? null : json.optJSONArray("RemoteTrailers");
                for (int i = 0; list != null && i < list.length(); i++) {
                    JSONObject row = list.optJSONObject(i);
                    String candidate = row == null || row.isNull("Url") ? "" : row.optString("Url", "");
                    // 服务器元数据里的预告片同样不可信。之前只校验「有名字但不匹配」的情况，
                    // 名字为空、或只写「Trailer / 预告片」的条目照样会播出去，结果放到别的片子。
                    // 现在统一要求：名字必须存在且对得上片名，否则整条跳过，退回自己搜。
                    String trailerName = row == null ? "" : row.optString("Name", "");
                    if (title.isEmpty() || trailerName.isEmpty()
                            || !YouTubeTrailer.namesMatch(trailerName, "", title)) {
                        continue;
                    }
                    String lower = candidate.toLowerCase(Locale.ROOT);
                    boolean isFile = lower.contains(".mp4") || lower.contains(".m3u8")
                            || lower.contains(".m4v") || lower.contains(".webm")
                            || lower.contains(".mkv") || lower.contains(".mov")
                            || lower.contains("/videos/") || lower.contains("format=mp4")
                            || lower.contains("/trailer") || lower.contains("/trailers/");
                    // 只信任**自家服务器**上的文件。Emby 的 RemoteTrailers 里常被填上
                    // 第三方 CDN 的 mp4（优酷转载那种），标题对、内容却是别的片子。
                    String candidateHost = hostOf(candidate);
                    boolean ours = candidateHost.isEmpty() || candidateHost.equalsIgnoreCase(ownHost)
                            || candidateHost.endsWith("." + ownHost);
                    if (isFile && ours) {
                        direct = candidate;
                        break;
                    }
                    // YouTube 链接没有可信的名字时不敢直接用：宁可退回自己搜（会校验标题），
                    // 也别把一部不相干的片子当预告片播出来。
                    if (youtube.isEmpty()
                            && (lower.contains("youtube.com") || lower.contains("youtu.be"))
                            && !trailerName.isEmpty()) {
                        youtube = candidate;
                    }
                }
            } catch (Throwable ignored) {
                // fall through to the network lookups below
            }
        }
        if (!direct.isEmpty()) { lastSource = "服务器直链"; return direct; }
        if (!youtube.isEmpty()) { lastSource = "服务器 YouTube"; return youtube; }

        Context context = PocketApp.ctx();
        if (context == null) return "";
        String name = title == null ? "" : title;
        // 顺序按语种分：中文片子优先豆瓣（每个条目有自己的官方预告，比 YouTube 二手转载可靠），
        // 外语片子优先 YouTube 搜索。两边都失败再退回另一路。
        boolean cjk = name.matches(".*[\\u4e00-\\u9fff].*");
        if (!name.isEmpty() && cjk) {
            String found = DoubanTrailer.find(context, name, year);
            if (!found.isEmpty()) { lastSource = "豆瓣"; return found; }
            // 豆瓣没预告：退一步用同一个条目下的主题曲 / 片头曲 MV。
            // 中文剧集常常压根不挂预告，但基本都会挂主题曲，画面总比 YouTube 搬运靠谱。
            String theme = DoubanTrailer.findTheme(context, name, year);
            if (!theme.isEmpty()) { lastSource = "豆瓣主题曲"; return theme; }
            // 豆瓣也没有主题曲 → 搜「片名 片头曲」，用户明确要这个兜底。
            String themeYt = YouTubeTrailer.findTheme(context, name, year);
            if (!themeYt.isEmpty()) { lastSource = "片头曲（YouTube）"; return themeYt; }
            // 最后一道：严格模式下就此收手，不再拿普通搜索结果凑数。
            if (strictCjk(context)) { lastSource = ""; return ""; }
        }
        if (!name.isEmpty()) {
            String found = YouTubeTrailer.find(context, name, year);
            if (!found.isEmpty()) { lastSource = "YouTube 搜索"; return found; }
        }
        if (!name.isEmpty() && !cjk) {
            String found = DoubanTrailer.find(context, name, year);
            if (!found.isEmpty()) { lastSource = "豆瓣"; return found; }
        }
        lastSource = "";
        return "";
    }
}
