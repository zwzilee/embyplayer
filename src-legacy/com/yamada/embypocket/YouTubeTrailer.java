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
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Last-resort trailer lookup: search YouTube by title and keep the best-looking result.
 *
 * The app cannot stream a YouTube file directly (the page only exposes signature-protected
 * URLs), but the hero carousel plays YouTube inside a WebView, which does work. So a video id
 * is all we need here.
 *
 * The search results page carries everything in {@code ytInitialData}; it is parsed rather than
 * scraped from markup so the layout can change without breaking the lookup.
 */
final class YouTubeTrailer {

    private static final String UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) "
                    + "Chrome/124.0.0.0 Safari/537.36";

    private YouTubeTrailer() {}

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("yt_trailer", Context.MODE_PRIVATE);
    }

    /** Returns a watch URL for the best match, or "" when the search came back empty. */
    static String find(Context c, String title) { return find(c, title, 0); }

    /** @param year 片源年份；老片（2015 前）必须出现官方信号才认，避免二手搬运。 */
    static String find(Context c, String title, int year) {
        String name = clean(title);
        if (name.isEmpty()) return "";

        String cached = prefs(c).getString("id|v3|" + name, "");
        long at = prefs(c).getLong("at|v3|" + name, 0);
        // A video id does not expire; only the negative result is worth retrying soon.
        if (!cached.isEmpty()) return "https://www.youtube.com/watch?v=" + cached;
        long miss = prefs(c).getLong("miss|v3|" + name, 0);
        if (miss > 0 && System.currentTimeMillis() - miss < 30L * 60_000L) return "";

        String id = "";
        // "预告片" is what the search box in the browser example used; the English word works
        // for imported shows, so both are tried before giving up.
        for (String query : new String[]{
                name + " 官方预告片", name + " 正式预告", name + " official trailer",
                name + " 预告片", name + " trailer"}) {
            id = search(c, query, name, year);
            if (!id.isEmpty()) break;
        }
        if (id.isEmpty()) {
            prefs(c).edit().putLong("miss|v3|" + name, System.currentTimeMillis()).apply();
            return "";
        }
        prefs(c).edit().putString("id|v3|" + name, id)
                .putLong("at|v3|" + name, System.currentTimeMillis())
                .remove("miss|v3|" + name).apply();
        return "https://www.youtube.com/watch?v=" + id;
    }

    /**
     * 没有预告片时的兜底：搜「片名 片头曲 / 主题曲 / OP」，挑一条像样的 MV。
     * 保留搬运号过滤，但允许非官方频道——主题曲的官方源本来就少。
     */
    static String findTheme(Context c, String title, int year) {
        String name = clean(title);
        if (name.isEmpty()) return "";
        String cacheKey = "theme|v1|" + name;
        String cached = prefs(c).getString(cacheKey, "");
        if (!cached.isEmpty()) return "https://www.youtube.com/watch?v=" + cached;
        String id = "";
        for (String query : new String[]{name + " 片头曲", name + " 主题曲", name + " OP",
                name + " 片尾曲", name + " 主题歌"}) {
            id = searchMusic(c, query, name);
            if (!id.isEmpty()) break;
        }
        if (id.isEmpty()) return "";
        prefs(c).edit().putString(cacheKey, id).apply();
        return "https://www.youtube.com/watch?v=" + id;
    }

    private static String searchMusic(Context c, String query, String title) {
        try {
            String url = "https://www.youtube.com/results?search_query="
                    + URLEncoder.encode(query, "UTF-8") + "&hl=zh&gl=CN";
            String html = fetch(url);
            if (html.isEmpty()) return "";
            int start = html.indexOf("ytInitialData");
            if (start < 0) return "";
            int open = html.indexOf('{', start);
            int end = html.indexOf(";</script>", open);
            if (open < 0 || end < 0) return "";
            JSONObject data = new JSONObject(html.substring(open, end));
            List<String[]> found = new ArrayList<>();
            collect(data, found);
            if (found.isEmpty()) return "";

            String best = "";
            int bestScore = Integer.MIN_VALUE;
            for (int i = 0; i < found.size() && i < 20; i++) {
                String id = found.get(i)[0];
                String name = found.get(i)[1];
                String length = found.get(i)[2];
                String channel = found.get(i).length > 3 ? found.get(i)[3] : "";
                String lower = name.toLowerCase(Locale.ROOT);
                String chan = channel.toLowerCase(Locale.ROOT);
                if (isCommentary(lower) || isCommentary(chan)) continue;
                if (isAggregator(chan) || isAggregator(lower)) continue;
                // 必须是音乐类：标题里出现片头曲/主题曲/OP/ED/MV 等
                boolean music = lower.contains("片头曲") || lower.contains("片头")
                        || lower.contains("主题曲") || lower.contains("主题歌")
                        || lower.contains("片尾曲") || lower.contains("op")
                        || lower.contains("mv") || lower.contains("ed");
                if (!music) continue;
                if (!namesMatch(name, channel, title)) continue;
                int score = 10 - i;
                if (lower.contains("片头曲") || lower.contains("主题曲")) score += 3;
                score += lengthScore(length);
                if (score > bestScore) { bestScore = score; best = id; }
            }
            return bestScore >= MIN_CONFIDENCE - 4 ? best : "";
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static String clean(String title) {
        if (title == null) return "";
        return title.replaceAll("(?i)[Ss]\\d{1,2}\\s*[Ee]\\d{1,4}", " ")
                .replaceAll("第\\s*\\d+\\s*[季集话話]", " ")
                .replaceAll("[\\[【(（].*?[\\]】)）]", " ")
                .replaceAll("\\s+", " ").trim();
    }

    private static String search(Context c, String query, String title, int year) {
        try {
            String url = "https://www.youtube.com/results?search_query="
                    + URLEncoder.encode(query, "UTF-8") + "&hl=zh&gl=CN";
            String html = fetch(url);
            if (html.isEmpty()) return "";

            int start = html.indexOf("ytInitialData");
            if (start < 0) return "";
            int open = html.indexOf('{', start);
            int end = html.indexOf(";</script>", open);
            if (open < 0 || end < 0) return "";
            JSONObject data = new JSONObject(html.substring(open, end));

            List<String[]> found = new ArrayList<>();
            collect(data, found);
            if (found.isEmpty()) return "";

            String best = "";
            int bestScore = MIN_CONFIDENCE - 1;
            for (int i = 0; i < found.size() && i < 20; i++) {
                String id = found.get(i)[0];
                String name = found.get(i)[1];
                String length = found.get(i)[2];
                String channel = found.get(i).length > 3 ? found.get(i)[3] : "";
                String lower = name.toLowerCase(Locale.ROOT);
                String chan = channel.toLowerCase(Locale.ROOT);

                // Hard rejects first: a commentary or a reaction is never a trailer, no matter
                // how early it shows up in the results.
                if (isCommentary(lower) || isCommentary(chan)) continue;
                // And a trailer has to say so, otherwise it is probably an episode or a clip.
                if (!isTrailerWord(lower)) continue;

                // 片名必须真的出现在视频标题或频道名里。以前只要有一个词重合就算，
                // 结果经常把同名但不同的片子、甚至同名的其他综艺当成预告片。
                if (!namesMatch(name, channel, title)) continue;

                // 搬运号、剪辑号、合集号一律不认：它们的标题里常挂着正确的片名，
                // 内容却是另一部片子的预告（带优酷/爱奇艺水印那种）。
                if (isAggregator(chan) || isAggregator(lower)) continue;

                boolean official = lower.contains("官方") || lower.contains("official")
                        || lower.contains("正式") || chan.contains("官方")
                        || chan.contains("official") || isStudioChannel(chan);
                // 老片子（2015 年前）在网上几乎没有正版预告，能搜到的多是二次搬运，
                // 没有官方信号就不放，宁可没预告也别播错的。
                if (year > 0 && year < 2015 && !official) continue;

                int score = -i;                       // prefer earlier results
                score += 5;
                if (lower.contains("teaser") || lower.contains("先导")) score -= 1;
                if (official) score += 5;
                if (isStudioChannel(chan)) score += 3;
                if (norm(name).startsWith(norm(title))) score += 3;   // 标题以片名开头
                if (!lower.contains(norm(title).isEmpty() ? "" : title.toLowerCase(Locale.ROOT))) score -= 1;
                score += lengthScore(length);
                if (score > bestScore && score >= MIN_CONFIDENCE) {
                    bestScore = score;
                    best = id;
                }
            }
            return best;
        } catch (Throwable ignored) {
            return "";
        }
    }

    /** Words that mark commentary, reviews, reactions, edits and recaps. */
    /** 二次搬运 / 剪辑 / 合集频道，标题对但内容不可信。 */
    private static boolean isAggregator(String text) {
        if (text == null || text.isEmpty()) return false;
        for (String word : new String[]{"剪辑", "搬运", "合集", "影视大全", "影视精选", "片花集",
                "compilation", "mix", "edits", "clips"}) {
            if (text.contains(word)) return true;
        }
        return false;
    }

    private static boolean isCommentary(String text) {
        if (text == null || text.isEmpty()) return false;
        for (String word : new String[]{
                "解说", "影评", "盘点", "混剪", "反应", "reaction", "review", "analysis",
                "解析", "拆解", "详解", "速看", "一口气", "看完", "回顾", "吐槽", "排名",
                "top10", "top 10", "剪辑", "amv", "mmd", "二创", "抢先看", "剧情",
                "彩蛋", "细节", "科普", "讲解", "测评", "观后感", "spoiler", "ending explained",
                "花絮", "幕后", "制作特辑", "采访", "专访", "首映", "直播", "主题曲", "片尾曲",
                "片头曲", "插曲", "ost", "mv", "官方片段", "片段", "抢先", "bts", "behind the scenes",
                "interview", "recap", "预告骗"}) {
            if (text.contains(word)) return true;
        }
        return false;
    }

    /** A trailer is minutes long; hour-long podcasts and 10-second clips are wrong. */
    private static int lengthScore(String length) {
        if (length == null || length.isEmpty()) return 0;
        String[] parts = length.split(":");
        try {
            int seconds = 0;
            for (String p : parts) seconds = seconds * 60 + Integer.parseInt(p.trim());
            if (seconds >= 45 && seconds <= 240) return 4;
            if (seconds > 240 && seconds <= 420) return 1;
            if (seconds < 20) return -5;
            return -2;
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /** 低于这个分就不认：宁可没有预告片，也别播错一个。 */
    private static final int MIN_CONFIDENCE = 9;

    /** 去掉空格与标点，用于 CJK 片名的整串包含判断。 */
    private static String norm(String text) {
        if (text == null) return "";
        return text.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]", "");
    }

    /** 只有明确的「预告」措辞才算，避免把正片片段当预告。 */
    private static boolean isTrailerWord(String lower) {
        return lower.contains("trailer") || lower.contains("teaser")
                || lower.contains("预告") || lower.contains("預告")
                || lower.contains("予告") || lower.contains("正式版")
                || lower.matches(".*\\bpv\\b.*");
    }

    private static boolean isStudioChannel(String chan) {
        for (String key : new String[]{"腾讯", "tencent", "netflix", "apple", "disney", "hbo",
                "爱奇艺", "iqiyi", "优酷", "youku", "bilibili", "哔哩哔哩", "crunchyroll",
                "prime video", "amazon", "mgtv", "芒果", "cctv", "wowow", "mappa",
                "ufotable", "东映", "toei", "sunrise", "pixar", "marvel"}) {
            if (chan.contains(key)) return true;
        }
        return false;
    }

    /**
     * 片名匹配：CJK 整串出现即可；拉丁文要求至少一半的词（长度 >=3）出现，
     * 且标题里不能出现「另一季」这种明显不同的季号。
     */
    static boolean namesMatch(String videoTitle, String channel, String wanted) {
        String want = norm(wanted);
        if (want.isEmpty()) return false;
        String haystack = norm(videoTitle) + "|" + norm(channel);
        boolean cjk = want.matches(".*[\\u4e00-\\u9fff].*");
        if (cjk) {
            if (!haystack.contains(want)) return false;
        } else {
            String[] words = wanted.toLowerCase(Locale.ROOT).split("[^\\p{L}\\p{N}]+");
            int need = 0, hit = 0;
            for (String w : words) {
                if (w.length() < 3) continue;
                need++;
                if (haystack.contains(w)) hit++;
            }
            if (need == 0) {
                if (!haystack.contains(want)) return false;
            } else if (hit * 2 < need) {
                return false;
            }
        }
        // 季号冲突：片名里写的第 N 季，视频却明确写着第 M 季（M != N）→ 不是同一部
        int wantedSeason = seasonOf(wanted);
        int videoSeason = seasonOf(videoTitle);
        return wantedSeason <= 0 || videoSeason <= 0 || wantedSeason == videoSeason;
    }

    /** 从文字里抽「第 N 季 / Season N / S N」；没有就返回 -1。 */
    private static int seasonOf(String text) {
        if (text == null || text.isEmpty()) return -1;
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("第\\s*(\\d{1,2})\\s*季|season\\s*(\\d{1,2})|\\bS(\\d{1,2})\\b",
                        java.util.regex.Pattern.CASE_INSENSITIVE)
                .matcher(text);
        if (m.find()) {
            for (int g = 1; g <= 3; g++) {
                String v = m.group(g);
                if (v != null && !v.isEmpty()) {
                    try { return Integer.parseInt(v); } catch (NumberFormatException ignored) {}
                }
            }
        }
        return -1;
    }

    private static void collect(Object node, List<String[]> out) {
        if (node instanceof JSONObject) {
            JSONObject obj = (JSONObject) node;
            JSONObject video = obj.optJSONObject("videoRenderer");
            if (video != null) {
                String id = video.optString("videoId", "");
                if (!id.isEmpty()) {
                    String name = runsText(video.optJSONObject("title"));
                    String length = video.optJSONObject("lengthText") == null ? ""
                            : video.optJSONObject("lengthText").optString("simpleText", "");
                    String channel = runsText(video.optJSONObject("ownerText"));
                    if (channel.isEmpty()) channel = runsText(video.optJSONObject("longBylineText"));
                    out.add(new String[]{id, name, length, channel});
                }
            }
            java.util.Iterator<String> keys = obj.keys();
            while (keys.hasNext()) {
                collect(obj.opt(keys.next()), out);
            }
        } else if (node instanceof JSONArray) {
            JSONArray arr = (JSONArray) node;
            for (int i = 0; i < arr.length(); i++) collect(arr.opt(i), out);
        }
    }

    private static String runsText(JSONObject node) {
        if (node == null) return "";
        JSONArray runs = node.optJSONArray("runs");
        if (runs == null) return node.optString("simpleText", "");
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < runs.length(); i++) {
            JSONObject run = runs.optJSONObject(i);
            if (run != null) b.append(run.optString("text", ""));
        }
        return b.toString();
    }

    private static String fetch(String url) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setConnectTimeout(8000);
            conn.setReadTimeout(12000);
            conn.setRequestProperty("User-Agent", UA);
            conn.setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8");
            InputStream in = conn.getInputStream();
            ByteArrayOutputStream out = new ByteArrayOutputStream(65536);
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            in.close();
            return new String(out.toByteArray(), "UTF-8");
        } catch (Throwable t) {
            return "";
        } finally {
            if (conn != null) conn.disconnect();
        }
    }
}
