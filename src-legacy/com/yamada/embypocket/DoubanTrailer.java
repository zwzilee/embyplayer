package com.yamada.embypocket;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.Locale;

/**
 * Trailer lookup by title, used when the server has no playable RemoteTrailers.
 *
 * Emby usually stores a YouTube watch page in RemoteTrailers, which ExoPlayer cannot open.
 * Douban, however, exposes real MP4 files per subject, so the fallback is: title -> subject id
 * -> trailer list -> first video file.
 *
 * Douban gates both the API and the video CDN on a Referer header, so every request (including
 * playback) must send {@code https://m.douban.com/}.
 */
final class DoubanTrailer {

    static final String REFERER = "https://m.douban.com/";
    private static final String UA =
            "Mozilla/5.0 (iPhone; CPU iPhone OS 17_0 like Mac OS X) AppleWebKit/605.1.15 "
                    + "(KHTML, like Gecko) Version/17.0 Mobile/15E148 Safari/604.1";

    private DoubanTrailer() {}

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("douban_trailer", Context.MODE_PRIVATE);
    }

    /** Titles differ per release; strip the noise that breaks the search. */
    private static String normalize(String title) {
        if (title == null) return "";
        String t = title.replaceAll("(?i)[Ss]\\d{1,2}\\s*[Ee]\\d{1,4}", " ")
                .replaceAll("第\\s*\\d+\\s*[季集话話]", " ")
                .replaceAll("[\\[【(（].*?[\\]】)）]", " ")
                .replaceAll("\\s+", " ").trim();
        return t;
    }

    /**
     * Returns a playable trailer URL for this title, or "" when nothing usable was found.
     * Blocking: call from a worker thread.
     */
    static String find(Context c, String title) { return find(c, title, 0); }

    /**
     * @param year 片源年份；>0 时优先挑豆瓣里同年的条目。
     *             同名但不同年（剧版 vs 电影版）是最常见的配错来源。
     */
    static String find(Context c, String title, int year) {
        String name = normalize(title);
        if (name.isEmpty()) return "";

        String cacheName = year > 0 ? name + "#" + year : name;
        String cached = prefs(c).getString("url|" + cacheName, "");
        long at = prefs(c).getLong("at|" + cacheName, 0);
        // Douban's video URLs carry a short-lived token, so keep them only briefly.
        if (!cached.isEmpty() && System.currentTimeMillis() - at < 30L * 60_000L) return cached;
        // A miss is cached briefly: re-asking for the same title on every swipe is what made
        // this feel slow, and hammering the endpoint gets us throttled (it answers [] then).
        long missAt = prefs(c).getLong("miss|" + name, 0);
        if (missAt > 0 && System.currentTimeMillis() - missAt < 10L * 60_000L) return "";

        /*
         * Douban's suggest endpoint is an exact-ish prefix match: "绝界的空" returns nothing
         * while "绝界" finds it. The candidates are therefore queried in parallel and the first
         * usable answer wins, which turns 6-8 sequential round trips into roughly one.
         */
        java.util.List<String> candidates = queries(name);
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(
                Math.min(4, Math.max(1, candidates.size())));
        java.util.concurrent.CompletionService<String> done =
                new java.util.concurrent.ExecutorCompletionService<>(pool);
        final Context app = c.getApplicationContext();
        for (final String query : candidates) {
            done.submit(() -> {
                String sid = subjectId(app, query, year);
                return sid.isEmpty() ? "" : firstVideo(sid);
            });
        }
        String found = "";
        try {
            for (int i = 0; i < candidates.size() && found.isEmpty(); i++) {
                java.util.concurrent.Future<String> f = done.take();
                String url = f.get();
                if (url != null && !url.isEmpty()) found = url;
            }
        } catch (Throwable ignored) {
            // fall through with whatever was found
        } finally {
            pool.shutdownNow();
        }

        if (found.isEmpty()) {
            prefs(c).edit().putLong("miss|" + name, System.currentTimeMillis()).apply();
            return "";
        }
        prefs(c).edit().putString("url|" + name, found)
                .putLong("at|" + name, System.currentTimeMillis())
                .remove("miss|" + name).apply();
        return found;
    }

    /** Full title first, then leading fragments down to three characters. */
    private static java.util.List<String> queries(String name) {
        java.util.LinkedHashSet<String> out = new java.util.LinkedHashSet<>();
        out.add(name);
        String bare = name.replaceAll("\\s+", "");
        out.add(bare);
        out.add(name.split("[\\s:：·\\-]")[0]);
        int[] leads = {6, 5, 4, 3};
        for (int n : leads) {
            if (bare.length() > n) out.add(bare.substring(0, n));
        }
        java.util.List<String> list = new java.util.ArrayList<>();
        for (String q : out) if (!q.trim().isEmpty()) list.add(q.trim());
        return list;
    }

    /** Title -> subject id. Cached for a week: a show does not change its Douban entry. */
    private static String subjectId(Context c, String name, int year) throws Exception {
        String key = "sid|" + name + (year > 0 ? "#" + year : "");
        String cached = prefs(c).getString(key, "");
        long at = prefs(c).getLong(key + "|at", 0);
        if (!cached.isEmpty() && System.currentTimeMillis() - at < 7L * 86_400_000L) return cached;

        String body = fetch("https://movie.douban.com/j/subject_suggest?q="
                + URLEncoder.encode(name, "UTF-8"), REFERER);
        if (body == null || body.trim().isEmpty()) return "";
        JSONArray list = new JSONArray(body);
        String best = "";
        String fallback = "";
        for (int i = 0; i < list.length(); i++) {
            JSONObject row = list.optJSONObject(i);
            if (row == null) continue;
            String type = row.optString("type", "");
            if ("celebrity".equals(type)) continue;
            String url = row.optString("url", "");
            // 条目名要和片名对得上：豆瓣 suggest 会返回同名的书、音乐、综艺，
            // 以前取第一条，很容易给一部剧配上前言不搭后语的预告片。
            String rowTitle = row.optString("title", row.optString("sub_title", ""));
            if (!nameMatches(rowTitle, name)) continue;
            // .../subject/38382368/?suggest=...
            int at2 = url.indexOf("subject/");
            if (at2 < 0) continue;
            String rest = url.substring(at2 + 8);
            int slash = rest.indexOf('/');
            if (slash <= 0) continue;
            String sid = rest.substring(0, slash);
            // 同名不同年：优先同年的条目（电影 2018 vs 剧集 2009）
            int rowYear = parseInt(row.optString("year", ""), 0);
            if (year > 0 && rowYear == year) { best = sid; break; }
            if (fallback.isEmpty()) fallback = sid;
        }
        if (best.isEmpty()) best = fallback;
        if (!best.isEmpty()) {
            prefs(c).edit().putString(key, best).putLong(key + "|at", System.currentTimeMillis()).apply();
        }
        return best;
    }

    private static int parseInt(String text, int fallback) {
        try { return Integer.parseInt(text.trim()); } catch (Throwable t) { return fallback; }
    }

    /** 条目名与片名比对：去标点后整串包含，或拉丁文至少一半词命中。 */
    private static boolean nameMatches(String candidate, String wanted) {
        String a = plain(candidate);
        String b = plain(wanted);
        if (a.isEmpty() || b.isEmpty()) return false;
        if (a.contains(b) || b.contains(a)) return true;
        if (b.matches(".*[\\u4e00-\\u9fff].*")) return false;
        String[] words = wanted.toLowerCase(Locale.ROOT).split("[^\\p{L}\\p{N}]+");
        int need = 0, hit = 0;
        for (String w : words) {
            if (w.length() < 3) continue;
            need++;
            if (a.contains(w)) hit++;
        }
        return need > 0 && hit * 2 >= need;
    }

    private static String plain(String text) {
        if (text == null) return "";
        return text.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]", "");
    }

    /** Subject id -> first trailer that is an actual video file rather than a page. */
    /**
     * 没有预告片时的兜底：从豆瓣同一个条目里挑「主题曲 / 片头曲 / MV」那条视频。
     * 中文剧集常常不挂预告，但会挂主题曲 MV，画面质感比 YouTube 二手搬运靠谱。
     */
    static String findTheme(Context c, String title, int year) {
        String name = normalize(title);
        if (name.isEmpty()) return "";
        String cacheKey = "theme|" + name + (year > 0 ? "#" + year : "");
        long at = prefs(c).getLong(cacheKey + "|at", 0);
        String cached = prefs(c).getString(cacheKey, "");
        if (!cached.isEmpty() && System.currentTimeMillis() - at < 30L * 60_000L) return cached;

        String sid = "";
        for (String query : queries(name)) {
            try {
                sid = subjectId(c, query, year);
            } catch (Throwable ignored) {
                sid = "";
            }
            if (!sid.isEmpty()) break;
        }
        if (sid.isEmpty()) return "";
        String url = "";
        try {
            url = themeVideo(sid);
        } catch (Throwable ignored) {
            url = "";
        }
        if (!url.isEmpty()) {
            prefs(c).edit().putString(cacheKey, url)
                    .putLong(cacheKey + "|at", System.currentTimeMillis()).apply();
        }
        return url;
    }

    /** 只认标题里带主题曲/片头曲/片尾曲/MV 的条目。 */
    private static String themeVideo(String subjectId) throws Exception {
        String body = fetch("https://m.douban.com/rexxar/api/v2/movie/" + subjectId
                + "/trailers?for_mobile=1", REFERER);
        if (body == null || body.trim().isEmpty()) return "";
        String alt = fetch("https://m.douban.com/rexxar/api/v2/tv/" + subjectId
                + "/trailers?for_mobile=1", REFERER);
        String best = themeFrom(body);
        if (best.isEmpty()) best = themeFrom(alt);
        return best;
    }

    private static String themeFrom(String body) {
        if (body == null || body.isEmpty()) return "";
        try {
            JSONArray trailers = new JSONObject(body).optJSONArray("trailers");
            if (trailers == null) return "";
            String best = "";
            int bestScore = Integer.MIN_VALUE;
            for (int i = 0; i < trailers.length(); i++) {
                JSONObject row = trailers.optJSONObject(i);
                if (row == null) continue;
                String name = row.optString("title", "");
                boolean theme = name.contains("主题曲") || name.contains("片头曲")
                        || name.contains("片尾曲") || name.contains("MV")
                        || name.contains("插曲") || name.contains("OP")
                        || name.contains("ED");
                if (!theme) continue;
                String video = row.optString("video_url", "");
                if (video.isEmpty()) video = row.optString("url", "");
                String lower = video.toLowerCase(Locale.ROOT);
                if (!(lower.contains(".mp4") || lower.contains(".m3u8") || lower.contains(".m4v"))) continue;
                int score = 10 - i;
                if (name.contains("片头曲") || name.contains("主题曲")) score += 4;
                if (score > bestScore) { bestScore = score; best = video; }
            }
            return best;
        } catch (Throwable t) {
            return "";
        }
    }

    private static String firstVideo(String subjectId) throws Exception {
        String body = fetch("https://m.douban.com/rexxar/api/v2/movie/" + subjectId
                + "/trailers?for_mobile=1", REFERER);
        if (body == null || body.trim().isEmpty()) return "";
        JSONObject json = new JSONObject(body);
        JSONArray trailers = json.optJSONArray("trailers");
        if (trailers == null) return "";
        // 豆瓣一个条目下会同时挂「预告片 / 花絮 / MV / 特辑 / 片段」，原来取第一条，
        // 经常拿到花絮或主题曲 MV。这里按标题挑，真正的预告片优先。
        String best = "";
        int bestScore = Integer.MIN_VALUE;
        for (int i = 0; i < trailers.length(); i++) {
            JSONObject row = trailers.optJSONObject(i);
            if (row == null) continue;
            String video = row.optString("video_url", "");
            if (video.isEmpty()) video = row.optString("url", "");
            String lower = video.toLowerCase(Locale.ROOT);
            if (!(lower.contains(".mp4") || lower.contains(".m3u8") || lower.contains(".m4v"))) continue;
            String name = row.optString("title", "");
            String runtime = row.optString("runtime", "");
            int score = 20 - i;                       // 靠前的略优
            if (name.contains("预告")) score += 10;    // 明确是预告片
            if (name.contains("终极") || name.contains("正式")) score += 2;
            if (name.contains("特辑") || name.contains("花絮") || name.contains("幕后")
                    || name.contains("访谈") || name.contains("发布会")) score -= 15;
            if (name.contains("MV") || name.contains("主题曲") || name.contains("插曲")
                    || name.contains("片尾曲")) score -= 12;
            if (name.contains("片段")) score -= 8;
            score += runtimeScore(runtime);
            if (score > bestScore) { bestScore = score; best = video; }
        }
        return bestScore >= 0 ? best : "";
    }

    /** 预告片一般在 20 秒到 4 分钟之间；太短是花的、太长是花絮/正片。 */
    private static int runtimeScore(String runtime) {
        if (runtime == null || runtime.isEmpty()) return 0;
        try {
            int seconds = 0;
            for (String part : runtime.split(":")) seconds = seconds * 60 + Integer.parseInt(part.trim());
            if (seconds >= 20 && seconds <= 240) return 6;
            if (seconds > 240 && seconds <= 360) return -2;
            if (seconds < 20) return -6;
            return -4;
        } catch (Throwable t) {
            return 0;
        }
    }

    private static String fetch(String url, String referer) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setConnectTimeout(8000);
        conn.setReadTimeout(10000);
        conn.setRequestProperty("User-Agent", UA);
        conn.setRequestProperty("Referer", referer);
        conn.setRequestProperty("Accept", "application/json");
        try {
            InputStream in = conn.getInputStream();
            ByteArrayOutputStream out = new ByteArrayOutputStream(16384);
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            in.close();
            return new String(out.toByteArray(), "UTF-8");
        } finally {
            conn.disconnect();
        }
    }
}
