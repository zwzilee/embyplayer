package com.yamada.embypocket;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor;
import androidx.media3.datasource.cache.SimpleCache;
import androidx.media3.database.StandaloneDatabaseProvider;

import java.io.File;

/**
 * ExoPlayer engine preferences: the load-control window and an optional on-disk media cache.
 *
 * The disk cache is a single SimpleCache per directory - opening the same directory twice throws,
 * so the instance is kept here and rebuilt only when the size limit actually changes.
 */
public final class ExoPrefs {

    public static final String AUTO = "auto";
    public static final String HW = "hw";
    public static final String SW = "sw";

    private static final String K_VIDEO = "exo_video_decoder";
    private static final String K_AUDIO = "exo_audio_decoder";
    private static final String K_SECS = "exo_buffer_secs";
    private static final String K_MB = "exo_buffer_mb";
    private static final String K_DISK_GB = "exo_disk_gb";

    private static SimpleCache cache;
    private static File cacheDir;
    private static long cacheMax;

    private ExoPrefs() {
    }

    private static SharedPreferences store(Context c) {
        return c.getSharedPreferences(PlayerActivity.PREFS, Context.MODE_PRIVATE);
    }

    /* ------------------------------------------------------------- decoders */

    /** "auto" | "hw" | "sw" for video tracks. */
    public static String videoDecoder(Context c) {
        return pick(store(c).getString(K_VIDEO, AUTO));
    }

    public static void setVideoDecoder(Context c, String value) {
        store(c).edit().putString(K_VIDEO, pick(value)).apply();
    }

    /** "auto" | "hw" | "sw" for audio tracks. */
    public static String audioDecoder(Context c) {
        return pick(store(c).getString(K_AUDIO, AUTO));
    }

    public static void setAudioDecoder(Context c, String value) {
        store(c).edit().putString(K_AUDIO, pick(value)).apply();
    }

    private static String pick(String value) {
        if (HW.equals(value) || SW.equals(value)) return value;
        return AUTO;
    }

    public static String decoderLabel(String value) {
        if (HW.equals(value)) return "硬件";
        if (SW.equals(value)) return "软件";
        return "自动";
    }

    /** Seconds of media the load control keeps ahead. 10 - 300, default 50. */
    public static int bufferSecs(Context c) {
        // 50 s is plenty for streaming: 300 s of read-ahead only delays the first frame.
        return clamp(store(c).getInt(K_SECS, 50), 10, 90);
    }

    public static void setBufferSecs(Context c, int value) {
        store(c).edit().putInt(K_SECS, clamp(value, 10, 90)).apply();
    }

    /** Target buffer size in MB; 0 leaves media3's own default in place. 0 - 2000. */
    public static int bufferMb(Context c) {
        return clamp(store(c).getInt(K_MB, 0), 0, 512);
    }

    public static void setBufferMb(Context c, int value) {
        store(c).edit().putInt(K_MB, clamp(value, 0, 512)).apply();
    }

    /** On-disk media cache in GB; 0 disables it. 0 - 20. */
    public static int diskGb(Context c) {
        // Default 2 GB: an offline-once cache is the point of this setting, and 0 silently
        // disabled both caching and the preload. Existing user choices are preserved.
        return clamp(store(c).getInt(K_DISK_GB, 2), 0, 20);
    }

    public static void setDiskGb(Context c, int value) {
        store(c).edit().putInt(K_DISK_GB, clamp(value, 0, 20)).apply();
    }

    /* --------------------------------------------------------------- cache */

    public static File cacheDir(Context c) {
        return new File(c.getCacheDir(), "exo-cache");
    }

    /** The shared SimpleCache for this process, sized by the current setting. */
    public static synchronized SimpleCache cache(Context c, long maxBytes) {
        File dir = cacheDir(c);
        if (cache != null && (maxBytes != cacheMax || !dir.equals(cacheDir))) {
            try {
                cache.release();
            } catch (Throwable ignored) {
            }
            cache = null;
        }
        if (cache == null) {
            try {
                // LRU evictor: when the limit is reached the least recently played content is
                // dropped first, so the folder behaves like flowing water instead of a landfill.
                cache = new SimpleCache(dir, new LeastRecentlyUsedCacheEvictor(maxBytes),
                        new StandaloneDatabaseProvider(c));
                cacheDir = dir;
                cacheMax = maxBytes;
            } catch (Throwable t) {
                cache = null;
            }
        }
        return cache;
    }

    public static long diskBytes(Context c) {
        return diskGb(c) * 1024L * 1024L * 1024L;
    }

    /** Bytes currently held on disk. */
    public static long cacheSize(Context c) {
        long live = liveSize();
        return live >= 0 ? live : sizeOf(cacheDir(c));
    }

    private static long liveSize() {
        SimpleCache active = cache;
        if (active == null) return -1;
        try {
            return active.getCacheSpace();
        } catch (Throwable t) {
            return -1;
        }
    }

    private static long sizeOf(File file) {
        if (file == null || !file.exists()) return 0;
        if (file.isFile()) return file.length();
        File[] children = file.listFiles();
        if (children == null) return 0;
        long total = 0;
        for (File child : children) total += sizeOf(child);
        return total;
    }

    /** Drops every cached span; the directory itself survives for the next playback. */
    public static synchronized void clearCache(Context c) {
        SimpleCache active = cache;
        if (active != null) {
            try {
                for (String key : new java.util.ArrayList<>(active.getKeys())) active.removeResource(key);
                return;
            } catch (Throwable ignored) {
            }
        }
        wipe(cacheDir(c));
    }

    private static void wipe(File file) {
        if (file == null || !file.exists()) return;
        if (file.isFile()) {
            //noinspection ResultOfMethodCallIgnored
            file.delete();
            return;
        }
        File[] children = file.listFiles();
        if (children != null) for (File child : children) wipe(child);
    }

    public static String formatSize(long bytes) {
        if (bytes < 1024) return bytes + " B";
        double kb = bytes / 1024d;
        if (kb < 1024) return String.format(java.util.Locale.US, "%.0f KB", kb);
        double mb = kb / 1024d;
        if (mb < 1024) return String.format(java.util.Locale.US, "%.1f MB", mb);
        return String.format(java.util.Locale.US, "%.1f GB", mb / 1024d);
    }

    private static int clamp(int value, int min, int max) {
        return value < min ? min : (value > max ? max : value);
    }
}
