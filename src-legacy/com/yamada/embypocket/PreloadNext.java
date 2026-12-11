package com.yamada.embypocket;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.File;

/**
 * Legacy build has no player-side prefetcher (MediaPlayer cannot queue a second
 * item). The preference rows stay visible so settings keep their shape, but
 * nothing is ever downloaded ahead.
 */
public final class PreloadNext {

    public static final long MAX_MS = 4L * 60_000L;

    private PreloadNext() {
    }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("preload", Context.MODE_PRIVATE);
    }

    public static boolean enabled(Context c) {
        return false;
    }

    public static boolean enabled(Context c, String core) {
        return false;
    }

    public static void setEnabled(Context c, String core, boolean on) {
        // no-op
    }

    public static void setEnabled(Context c, boolean on) {
        prefs(c).edit().putBoolean("preload_next", on).apply();
    }

    public static int startPercent(Context c, String core) {
        return 90;
    }

    public static int startPercent(Context c) {
        return 90;
    }

    public static void setStartPercent(Context c, String core, int value) {
        // no-op
    }

    public static void setStartPercent(Context c, int percent) {
        // no-op
    }

    public static long maxMs(Context c, String core) {
        return 0L;
    }

    public static long maxMs(Context c) {
        return 0L;
    }

    public static void setMaxMs(Context c, String core, long ms) {
        // no-op
    }

    public static void setMaxMs(Context c, long ms) {
        // no-op
    }

    public static long preloadDurationUs(Context c) {
        return 0L;
    }

    public static long preloadDurationUs(Context c, String core) {
        return 0L;
    }

    public static String label(Context c, String core) {
        return "不支持";
    }

    public static String label(Context c) {
        return "不支持";
    }

    public static String cacheKey(String url) {
        return "";
    }

    public interface Cb {
        void done(boolean ok, long bytes, String note);
    }

    static boolean isBusy() {
        return false;
    }

    public static void start(Context context, Server server, String itemId, Cb cb) {
        cb.done(false, 0, "这一版不支持预加载");
    }

    public static void startForCore(Context context, Server server, String itemId,
                                    String core, Cb cb) {
        cb.done(false, 0, "这一版不支持预加载");
    }

    public static boolean cached(Context c, String url) {
        return false;
    }

    static void cancel() {
    }

    static final class Head {
        File file;
        long length;
        long total;
    }

    static long downloadHead(Context c, Server server, String url, long budgetMs) {
        return 0L;
    }

    static Head find(Context c, String url) {
        return null;
    }

    public static void clearAll(Context c) {
    }

    public static void evict(Context c) {
        clearAll(c);
    }

    public static String formatSize(long bytes) {
        if (bytes < 1024) return bytes + " B";
        double kb = bytes / 1024.0;
        if (kb < 1024) return String.format(java.util.Locale.US, "%.1f KB", kb);
        double mb = kb / 1024.0;
        if (mb < 1024) return String.format(java.util.Locale.US, "%.1f MB", mb);
        return String.format(java.util.Locale.US, "%.2f GB", mb / 1024.0);
    }
}
