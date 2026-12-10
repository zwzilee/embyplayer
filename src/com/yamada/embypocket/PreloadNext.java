package com.yamada.embypocket;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import androidx.media3.datasource.DataSpec;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.datasource.cache.CacheDataSource;
import androidx.media3.datasource.cache.CacheWriter;
import androidx.media3.datasource.cache.SimpleCache;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.Map;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Next-episode preload.
 *
 * The bytes are written into the SAME SimpleCache playback reads from, under a cache key that
 * ignores the volatile play-session parameters the server regenerates on every resolve. That
 * is what makes a preloaded episode actually be found when it is opened.
 */
public final class PreloadNext {
    /** Cached length cap, four minutes. */
    public static final long MAX_MS = 4L * 60_000L;
    private static final long FALLBACK_BPS = 4_000_000L;
    /** Below this much cached data the episode is not considered ready. */
    private static final long MIN_USEFUL_BYTES = 2L * 1024 * 1024;

    private static final ExecutorService POOL = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "preload-next");
        t.setDaemon(true);
        return t;
    });
    private static final AtomicBoolean BUSY = new AtomicBoolean(false);
    private static volatile CacheWriter RUNNING;
    private static volatile String CURRENT_KEY = "";

    private PreloadNext() {}

    private static android.content.SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("player_prefs", Context.MODE_PRIVATE);
    }

    /* ---------------------------------------------------------------- settings */

    /* Per-core settings: EXO and MPV prefetch very differently, so each keeps its own values. */

    private static String key(String core, String base) {
        return base + "_" + (core == null || core.isEmpty() ? "exo" : core);
    }

    public static boolean enabled(Context c) { return enabled(c, "exo"); }

    public static boolean enabled(Context c, String core) {
        SharedPreferences p = prefs(c);
        String k = key(core, "preload_next");
        return p.contains(k) ? p.getBoolean(k, true) : p.getBoolean("preload_next", true);
    }

    public static void setEnabled(Context c, String core, boolean on) {
        prefs(c).edit().putBoolean(key(core, "preload_next"), on).apply();
    }

    public static int startPercent(Context c, String core) {
        SharedPreferences p = prefs(c);
        String k = key(core, "preload_start");
        return clampPercent(p.contains(k) ? p.getInt(k, 90) : p.getInt("preload_start", 90));
    }

    public static void setStartPercent(Context c, String core, int value) {
        prefs(c).edit().putInt(key(core, "preload_start"), clampPercent(value)).apply();
    }

    public static long maxMs(Context c, String core) {
        SharedPreferences p = prefs(c);
        String k = key(core, "preload_ms");
        long v = p.contains(k) ? p.getLong(k, MAX_MS) : p.getLong("preload_ms", MAX_MS);
        return Math.min(MAX_MS, Math.max(30_000L, v));
    }

    public static void setMaxMs(Context c, String core, long ms) {
        prefs(c).edit().putLong(key(core, "preload_ms"),
                Math.min(MAX_MS, Math.max(30_000L, ms))).apply();
    }

    private static int clampPercent(int v) { return Math.min(100, Math.max(50, v)); }

    private static boolean legacyEnabled(Context c) { return prefs(c).getBoolean("preload_next", true); }
    public static void setEnabled(Context c, boolean on) { prefs(c).edit().putBoolean("preload_next", on).apply(); }

    /** Percent of the runtime at which preloading starts, clamped to 80–100. */
    public static int startPercent(Context c) {
        return Math.max(80, Math.min(100, prefs(c).getInt("preload_start", 90)));
    }
    public static void setStartPercent(Context c, int percent) {
        prefs(c).edit().putInt("preload_start", Math.max(80, Math.min(100, percent))).apply();
    }

    /** How much of the next episode to cache. Capped at four minutes. */
    public static long maxMs(Context c) {
        return Math.min(MAX_MS, Math.max(30_000L, prefs(c).getLong("preload_ms", MAX_MS)));
    }
    public static void setMaxMs(Context c, long ms) {
        prefs(c).edit().putLong("preload_ms", Math.min(MAX_MS, Math.max(30_000L, ms))).apply();
    }

    public static long preloadDurationUs(Context c) { return maxMs(c) * 1000L; }

    public static long preloadDurationUs(Context c, String core) { return maxMs(c, core) * 1000L; }

    public static String label(Context c, String core) {
        if (!enabled(c, core)) return "关";
        return startPercent(c, core) + "% 起 · 缓存 " + (maxMs(c, core) / 60_000L) + " 分钟";
    }

    public static String label(Context c) {
        if (!enabled(c)) return "关";
        return startPercent(c) + "% 起 · 缓存 " + (maxMs(c) / 60_000L) + " 分钟";
    }

    /**
     * Cache identity of a stream, stable across re-resolutions: drops the api_key /
     * PlaySessionId the server regenerates, keeps everything that identifies the media.
     */
    public static String cacheKey(String url) {
        if (url == null || url.isEmpty()) return "";
        String path = url, query = "";
        int q = url.indexOf('?');
        if (q >= 0) { path = url.substring(0, q); query = url.substring(q + 1); }
        StringBuilder keep = new StringBuilder();
        for (String part : query.split("&")) {
            if (part.isEmpty()) continue;
            String lower = part.toLowerCase(Locale.ROOT);
            if (lower.startsWith("api_key") || lower.startsWith("token")
                    || lower.startsWith("playsessionid") || lower.startsWith("x-emby-token")
                    || lower.startsWith("x-emby-device-id")) continue;
            if (keep.length() > 0) keep.append('&');
            keep.append(part);
        }
        return path + (keep.length() > 0 ? "?" + keep : "");
    }

    /* ---------------------------------------------------------------- worker */

    public interface Cb { void done(boolean ok, long bytes, String note); }

    static boolean isBusy() { return BUSY.get(); }

    /** Resolves the next episode and caches its head. Safe to call repeatedly. */
    public static void start(Context context, Server server, String itemId, Cb cb) {
        startForCore(context, server, itemId, "exo", cb);
    }

    /** @param core "exo" or "mpv": the two prefetch through completely different paths. */
    public static void startForCore(Context context, Server server, String itemId, String core, Cb cb) {
        if (itemId == null || itemId.isEmpty() || !enabled(context, core)) return;
        if (!BUSY.compareAndSet(false, true)) return;
        final Context app = context.getApplicationContext();
        final long budgetMs = maxMs(app, core);
        POOL.execute(() -> {
            boolean ok = false;
            long written = 0;
            String note = "";
            try {
                if (ExoPrefs.diskBytes(app) <= 0) {
                    note = "磁盘缓存已关闭";
                } else {
                    Playback.Target target = Playback.resolve(server, itemId, "");
                    if (target == null || target.url == null || target.url.isEmpty()) {
                        note = "解析不到下一集地址";
                    } else {
                        String key = cacheKey(target.url);
                        long budget = budgetBytes(server, target, budgetMs);
                        written = fetch(app, server, target.url, key, budget);
                        // Trust the cache, not the writer: a partial write can still be a hit.
                        long cached = ExoPrefs.cache(app, ExoPrefs.diskBytes(app))
                                .getCachedBytes(key, 0, Math.min(MIN_USEFUL_BYTES, budget));
                        ok = cached >= Math.min(MIN_USEFUL_BYTES, budget);
                        if (ok) CURRENT_KEY = key;
                        else note = written > 0 ? "预载数据过少" : "预载没有写入数据";
                    }
                }
            } catch (Throwable error) {
                note = "预载失败：" + error.getClass().getSimpleName();
            } finally {
                BUSY.set(false);
                RUNNING = null;
            }
            if (cb != null) {
                final boolean result = ok; final long bytes = written; final String why = note;
                new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> cb.done(result, bytes, why));
            }
        });
    }

    /** True when this exact stream already has useful bytes in the cache. */
    public static boolean cached(Context c, String url) {
        if (url == null || url.isEmpty()) return false;
        try {
            long disk = ExoPrefs.diskBytes(c);
            if (disk <= 0) return false;
            SimpleCache cache = ExoPrefs.cache(c, disk);
            if (cache == null) return false;
            String key = cacheKey(url);
            long cached = cache.getCachedBytes(key, 0, MIN_USEFUL_BYTES);
            return cached >= MIN_USEFUL_BYTES;
        } catch (Throwable ignored) {
            return false;
        }
    }

    static void cancel() {
        CacheWriter writer = RUNNING;
        RUNNING = null;
        if (writer != null) {
            try { writer.cancel(); } catch (Throwable ignored) {}
        }
    }

    /** CacheWriter stops by itself at the requested byte budget. */
    private static long fetch(Context c, Server server, String url, String key, long budget) {
        SimpleCache cache = ExoPrefs.cache(c, ExoPrefs.diskBytes(c));
        if (cache == null) return 0;
        DefaultHttpDataSource.Factory http = new DefaultHttpDataSource.Factory()
                .setConnectTimeoutMs(12000)
                .setReadTimeoutMs(20000);
        try {
            Map<String, String> headers = EmbyApi.headers(server, false);
            if (headers != null && !headers.isEmpty()) http.setDefaultRequestProperties(headers);
        } catch (Throwable ignored) {}
        http.setUserAgent(PlaybackUa.current());
        CacheDataSource source = new CacheDataSource(cache, http.createDataSource());
        final long[] written = {0L};
        DataSpec spec = new DataSpec(Uri.parse(url), 0, budget, key);
        CacheWriter writer = new CacheWriter(source, spec, null,
                (requestLength, bytesCached, newBytesCached) -> written[0] = bytesCached);
        RUNNING = writer;
        try {
            writer.cache();
        } catch (Throwable ignored) {
            // Cancelled or ran out of range: whatever landed in the cache still counts.
        } finally {
            RUNNING = null;
        }
        return written[0];
    }

    /** budgets the head of the stream from the server-reported bitrate. */
    private static long budgetBytes(Server server, Playback.Target target, long ms) {
        long bps = 0;
        try {
            JSONObject info = EmbyApi.playbackInfo(server,
                    target.itemId == null ? "" : target.itemId, target.mediaSourceId, 0);
            JSONObject json = info == null ? null : info.optJSONObject("json");
            JSONArray sources = json == null ? null : json.optJSONArray("MediaSources");
            if (sources != null && sources.length() > 0) {
                JSONObject source = sources.optJSONObject(0);
                bps = source == null ? 0 : source.optLong("Bitrate", 0);
            }
        } catch (Throwable ignored) {}
        if (bps <= 0) bps = FALLBACK_BPS;
        long effective = Math.min(ms, MAX_MS);
        return Math.max(MIN_USEFUL_BYTES, bps / 8L * (effective / 1000L));
    }

    /* -------------------------------------------------- head file (mpv path) */

    /** A downloaded head of a stream plus the metadata needed to serve it through the proxy. */
    static final class Head {
        final File file; final long length; final long total;
        Head(File f, long len, long total) { this.file = f; this.length = len; this.total = total; }
    }

    private static File headFile(Context c, String url) {
        return new File(dir(c), md5(url) + ".part");
    }

    private static File headMeta(Context c, String url) {
        return new File(dir(c), md5(url) + ".json");
    }

    /** Downloads the head of {@code url} to disk so the proxy can serve it before the network. */
    static long downloadHead(Context c, Server server, String url, long budgetMs) {
        File target = headFile(c, url);
        File meta = headMeta(c, url);
        File tmp = new File(target.getPath() + ".tmp");
        long written = 0, total = -1;
        java.net.HttpURLConnection conn = null;
        java.io.InputStream in = null;
        try (java.io.FileOutputStream out = new java.io.FileOutputStream(tmp)) {
            conn = (java.net.HttpURLConnection) new java.net.URL(url).openConnection();
            conn.setConnectTimeout(12000);
            conn.setReadTimeout(20000);
            try {
                Map<String, String> headers = EmbyApi.headers(server, false);
                if (headers != null) for (Map.Entry<String, String> e : headers.entrySet()) {
                    if (e.getKey() != null && e.getValue() != null) conn.setRequestProperty(e.getKey(), e.getValue());
                }
            } catch (Throwable ignored) {}
            conn.setRequestProperty("User-Agent", PlaybackUa.current());
            long limit = Math.max(MIN_USEFUL_BYTES, FALLBACK_BPS / 8L * (Math.min(budgetMs, MAX_MS) / 1000L));
            conn.setRequestProperty("Range", "bytes=0-" + (limit - 1));
            conn.connect();
            if (conn.getResponseCode() / 100 != 2) return 0;
            String cr = conn.getHeaderField("Content-Range");
            if (cr != null) { int slash = cr.lastIndexOf('/'); if (slash > 0) try { total = Long.parseLong(cr.substring(slash + 1).trim()); } catch (Throwable ignored2) {} }
            if (total < 0) total = conn.getContentLength() + 0L;
            in = conn.getInputStream();
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                written += n;
                if (written >= limit) break;
            }
            out.flush();
        } catch (Throwable ignored) {
            try { tmp.delete(); } catch (Throwable ignored2) {}
            return 0;
        } finally {
            try { if (in != null) in.close(); } catch (Throwable ignored) {}
            if (conn != null) try { conn.disconnect(); } catch (Throwable ignored) {}
        }
        if (written <= 0) { try { tmp.delete(); } catch (Throwable ignored) {} return 0; }
        try { target.delete(); if (!tmp.renameTo(target)) { tmp.delete(); return 0; } } catch (Throwable ignored) {}
        try {
            org.json.JSONObject j = new org.json.JSONObject();
            j.put("at", System.currentTimeMillis()).put("length", written).put("total", total);
            java.io.FileOutputStream os = new java.io.FileOutputStream(meta);
            os.write(j.toString().getBytes("UTF-8")); os.close();
        } catch (Throwable ignored) {}
        return written;
    }

    /** The downloaded head for this exact stream, if it is still fresh. */
    static Head find(Context c, String url) {
        if (url == null || url.isEmpty()) return null;
        File f = headFile(c, url), m = headMeta(c, url);
        if (!f.isFile() || f.length() <= 0 || !m.isFile()) return null;
        try {
            org.json.JSONObject j = new org.json.JSONObject(readAll(m));
            long at = j.optLong("at", 0), total = j.optLong("total", -1);
            if (at <= 0 || System.currentTimeMillis() - at > 3L * 3600_000L) return null;
            return new Head(f, f.length(), total);
        } catch (Throwable ignored) { return null; }
    }

    private static String readAll(File f) throws java.io.IOException {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        java.io.FileInputStream in = new java.io.FileInputStream(f);
        byte[] buf = new byte[4096]; int n;
        try { while ((n = in.read(buf)) > 0) out.write(buf, 0, n); } finally { in.close(); }
        return new String(out.toByteArray(), "UTF-8");
    }

    private static String md5(String value) {
        try {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("MD5");
            byte[] d = md.digest(value.getBytes("UTF-8"));
            StringBuilder b = new StringBuilder();
            for (byte x : d) b.append(String.format(Locale.US, "%02x", x));
            return b.toString();
        } catch (Throwable t) { return Integer.toHexString(value.hashCode()); }
    }

    /* ---------------------------------------------------------------- legacy */

    private static File dir(Context c) {
        File d = new File(c.getFilesDir(), "preload");
        if (!d.isDirectory() && !d.mkdirs()) return d;
        return d;
    }

    /** Older builds kept separate blobs next to the cache; they are unused now. */
    public static void clearAll(Context c) {
        File[] files = dir(c).listFiles();
        if (files != null) for (File f : files) f.delete();
    }

    public static void evict(Context c) { clearAll(c); }

    public static String formatSize(long bytes) {
        if (bytes <= 0) return "0 MB";
        double mb = bytes / 1048576.0;
        return mb >= 1024 ? String.format(Locale.US, "%.1f GB", mb / 1024)
                : String.format(Locale.US, "%.0f MB", mb);
    }
}