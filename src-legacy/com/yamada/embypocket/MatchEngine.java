package com.yamada.embypocket;

import java.util.*;
import java.util.regex.*;
import org.json.*;

/**
 * Cross-server duplicate / version matching.
 *
 * For one "source" item (found on server A), ask every other configured server
 * for candidate matches by title and year, score them, and surface the alternate
 * versions so the UI can render a compare panel ("this server has 4K, that one
 * only 1080p").
 *
 * The original app does the same thing; scoring keys we use:
 *   +40 exact normalised title,  +25 title containment
 *   +25 same production year,   +10 year within 1
 *   +15 same episode index (series), +10 same season
 *   +20 resolution bucket match, +8  bitrate/quality rank proximity
 */
public final class MatchEngine {

    public static final MatchEngine I = new MatchEngine();

    public static final class Candidate {
        public String serverId = "";
        public String serverName = "";
        public String itemId = "";
        public String name = "";
        public int year = 0;
        public int score = 0;
        public int season = -1;
        public int episode = -1;
        public String resolution = "";
        public String container = "";
        public long bitrate = 0;
        public long size = 0;
        public String type = "";
        public JSONObject raw = new JSONObject();

        public JSONObject toJson() {
            JSONObject o = new JSONObject();
            try {
                o.put("server_id", serverId);
                o.put("server_name", serverName);
                o.put("item_id", itemId);
                o.put("name", name);
                o.put("year", year);
                o.put("score", score);
                o.put("season", season);
                o.put("episode", episode);
                o.put("resolution", resolution);
                o.put("container", container);
                o.put("bitrate", bitrate);
                o.put("size", size);
                o.put("type", type);
                o.put("raw", raw);
            } catch (Exception ignored) {}
            return o;
        }
    }

    private static final Pattern YEAR = Pattern.compile("\\((\\d{4})\\)|\\b((?:19|20)\\d{2})\\b");
    private static final Pattern SXXEXX = Pattern.compile("[Ss](\\d{1,2})[ ._-]?[Ee](\\d{1,3})");
    private static final Pattern RES = Pattern.compile("(\\d{3,4})[pPiI]|([48])[kK]|2160|1080|720|480");

    /** Normalise: lowercase, strip punctuation/brackets, collapse spaces. */
    public static String norm(String s) {
        if (s == null) return "";
        String t = s.toLowerCase(Locale.US);
        t = t.replaceAll("[\\[\\](){}【】（）《》「」『』]", " ");
        t = t.replaceAll("[^a-z0-9\\u4e00-\\u9fff ]", " ");
        t = t.replaceAll("\\s+", " ").trim();
        // strip release noise, repeat because removing one token can expose another
        for (int i = 0; i < 4; i++) {
            String before = t;
            t = scrubNoise(t);
            if (t.equals(before)) break;
        }
        return t.trim();
    }

    private static final String[] NOISE = {
            "bluray", "blu ray", "web dl", "webrip", "web", "hdtv", "remux", "hevc", "x265", "x264",
            "h264", "h265", "aac", "ac3", "eac3", "dts", "dts hd", "truehd", "atmos", "proper",
            "repack", "extended", "unrated", "remastered", "internal", "10bit", "8bit", "hdr",
            "hdr10", "dv", "dolby vision", "2160p", "1440p", "1080p", "1080i", "720p", "576p",
            "480p", "2160", "1080", "720", "480", "4k", "8k", "uhd", "hd", "sd", "sdr", "yify",
            "rarbg", "ntb", "flux", "cmrg", "分成", "国语", "粤语", "双音轨", "中字", "简繁",
            "字幕", "官方", "正片"
    };

    /** Remove any noise token anywhere (word-boundary aware) rather than only whole-word hits. */
    private static String scrubNoise(String t) {
        for (String w : NOISE) {
            if (t.equals(w)) return "";
            t = t.replace(" " + w + " ", " ");
            if (t.startsWith(w + " ")) t = t.substring(w.length() + 1);
            if (t.endsWith(" " + w)) t = t.substring(0, t.length() - w.length() - 1);
        }
        return t.trim();
    }

    public static int yearOf(String name, int fallback) {
        if (name == null) return fallback;
        Matcher m = YEAR.matcher(name);
        while (m.find()) {
            for (int i = 1; i <= m.groupCount(); i++) {
                String g = m.group(i);
                if (g == null) continue;
                try {
                    int y = Integer.parseInt(g);
                    if (y >= 1880 && y <= 2100) return y;
                } catch (Exception ignored) {}
            }
        }
        return fallback;
    }

    public static int[] seOf(String name) {
        if (name == null) return new int[]{-1, -1};
        Matcher m = SXXEXX.matcher(name);
        if (m.find()) {
            try { return new int[]{Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2))}; }
            catch (Exception ignored) {}
        }
        return new int[]{-1, -1};
    }

    public static String resolutionOf(String name) {
        if (name == null) return "";
        Matcher m = RES.matcher(name);
        while (m.find()) {
            String g1 = m.group(1), g2 = m.group(2);
            if (g1 != null) return g1 + "p";
            if (g2 != null) return (g2.equals("4") ? "2160p" : "4320p");
        }
        return "";
    }

    /** Rank a resolution string for comparison. */
    public static int resRank(String res) {
        if (res == null) return 0;
        String r = res.toLowerCase(Locale.US).replace("p", "").replace("i", "");
        if (r.equals("2160") || r.equals("4k")) return 2160;
        if (r.equals("4320") || r.equals("8k")) return 4320;
        try { return Integer.parseInt(r); } catch (Exception e) { return 0; }
    }

    /**
     * Search every other server for the given item and return scored candidates,
     * best first. Runs the queries in parallel.
     */
    public List<Candidate> resolve(Store store, Server source, JSONObject item) {
        List<Candidate> out = Collections.synchronizedList(new ArrayList<>());
        if (item == null) return out;

        final String rawName = item.optString("Name", "");
        final int year = Util.integer(item, "ProductionYear", yearOf(rawName, 0));
        final String type = item.optString("Type", "Movie");
        int[] se = seOf(rawName);
        // Series episodes carry their own IndexNumber/ParentIndexNumber.
        final int season = Util.integer(item, "ParentIndexNumber", se[0]);
        final int episode = Util.integer(item, "IndexNumber", se[1]);
        final String seriesName = item.optString("SeriesName", "");
        final String key = norm(type.equals("Episode") && !seriesName.isEmpty() ? seriesName : rawName);

        if (key.isEmpty()) return out;

        final List<Server> targets = new ArrayList<>();
        for (Server s : store.servers()) {
            if (Vault.hidden(s)) continue;
            if (s.id.equals(source.id)) continue;
            if (!s.signedIn() && s.userId == null) continue;
            targets.add(s);
        }
        if (targets.isEmpty()) return out;

        final String searchTerm = type.equals("Episode") && !seriesName.isEmpty() ? seriesName : rawName;
        final List<Thread> threads = new ArrayList<>();
        for (Server t : targets) {
            Thread th = new Thread(() -> {
                try {
                    String types = type.equals("Episode") ? "Episode" : (type.isEmpty() ? "Movie" : type);
                    JSONObject r = EmbyApi.items(t, null, types, 40, 0, "SortName", searchTerm, null);
                    if (!r.optBoolean("ok")) return;
                    JSONArray items = r.optJSONObject("json") == null ? null : r.optJSONObject("json").optJSONArray("Items");
                    if (items == null) return;
                    for (int i = 0; i < items.length(); i++) {
                        JSONObject cand = items.optJSONObject(i);
                        if (cand == null) continue;
                        Candidate c = score(source, t, item, cand, key, year, season, episode, type);
                        if (c.score >= 45) out.add(c);
                    }
                } catch (Exception ignored) {}
            }, "match-" + t.id);
            th.setDaemon(true);
            threads.add(th);
            th.start();
        }
        for (Thread th : threads) {
            try { th.join(12000); } catch (Exception ignored) {}
        }
        List<Candidate> sorted = new ArrayList<>(out);
        Collections.sort(sorted, (a, b) -> Integer.compare(b.score, a.score));
        if (sorted.size() > 24) sorted = sorted.subList(0, 24);
        return sorted;
    }

    private Candidate score(Server source, Server target, JSONObject src, JSONObject cand,
                            String key, int year, int season, int episode, String type) {
        Candidate c = new Candidate();
        c.serverId = target.id;
        c.serverName = target.label();
        c.raw = cand;
        c.itemId = cand.optString("Id", "");
        c.name = cand.optString("Name", "");
        c.type = cand.optString("Type", "");
        c.year = Util.integer(cand, "ProductionYear", yearOf(c.name, 0));
        c.season = Util.integer(cand, "ParentIndexNumber", seOf(c.name)[0]);
        c.episode = Util.integer(cand, "IndexNumber", seOf(c.name)[1]);
        c.resolution = resolutionOf(c.name);

        String ck = norm(c.name);
        if (type.equals("Episode")) {
            String sn = cand.optString("SeriesName", "");
            if (!sn.isEmpty()) ck = norm(sn);
        }

        int score = 0;
        if (!ck.isEmpty() && ck.equals(key)) score += 40;
        else if (!ck.isEmpty() && (ck.contains(key) || key.contains(ck))) score += 25;
        else score += 2;

        if (year > 0 && c.year == year) score += 25;
        else if (year > 0 && c.year > 0 && Math.abs(c.year - year) == 1) score += 10;

        if (season >= 0 && c.season == season) score += 10;
        if (episode >= 0 && c.episode == episode) score += 15;

        // Media metadata: pull from MediaSources when present.
        JSONArray ms = cand.optJSONArray("MediaSources");
        if (ms != null && ms.length() > 0) {
            JSONObject m0 = ms.optJSONObject(0);
            if (m0 != null) {
                c.container = m0.optString("Container", "");
                c.bitrate = m0.optLong("Bitrate", 0);
                c.size = m0.optLong("Size", 0);
                String mr = "";
                JSONArray streams = m0.optJSONArray("MediaStreams");
                if (streams != null) {
                    for (int i = 0; i < streams.length(); i++) {
                        JSONObject st = streams.optJSONObject(i);
                        if (st == null) continue;
                        if ("Video".equals(st.optString("Type"))) {
                            String h = st.optString("Height", "");
                            if (!h.isEmpty()) { try { mr = Integer.parseInt(h) + "p"; } catch (Exception ignored) {} }
                            if (st.optLong("BitRate", 0) > c.bitrate) c.bitrate = st.optLong("BitRate", 0);
                        }
                    }
                }
                if (!mr.isEmpty()) c.resolution = mr;
            }
        }
        String srcRes = resolutionOf(src.optString("Name", ""));
        if (!srcRes.isEmpty() && !c.resolution.isEmpty() && srcRes.equals(c.resolution)) score += 20;

        c.score = score;
        return c;
    }
}
