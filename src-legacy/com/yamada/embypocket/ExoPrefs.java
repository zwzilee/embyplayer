package com.yamada.embypocket;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.File;

/**
 * Legacy build keeps the preference surface the settings page talks to, but there
 * is no ExoPlayer cache or decoder selection to configure: everything is played by
 * the platform MediaPlayer. Values are therefore stored and echoed back, never
 * applied to a player.
 */
public final class ExoPrefs {

    public static final String AUTO = "auto";
    public static final String HW = "hw";
    public static final String SW = "sw";

    private ExoPrefs() {
    }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("exo", Context.MODE_PRIVATE);
    }

    public static String videoDecoder(Context c) {
        return AUTO;
    }

    public static void setVideoDecoder(Context c, String value) {
        prefs(c).edit().putString("video_decoder", value).apply();
    }

    public static String audioDecoder(Context c) {
        return AUTO;
    }

    public static void setAudioDecoder(Context c, String value) {
        prefs(c).edit().putString("audio_decoder", value).apply();
    }

    public static String decoderLabel(String value) {
        if (HW.equals(value)) return "硬件优先";
        if (SW.equals(value)) return "软件优先";
        return "自动";
    }

    public static int bufferSecs(Context c) {
        return prefs(c).getInt("buffer_secs", 0);
    }

    public static void setBufferSecs(Context c, int value) {
        prefs(c).edit().putInt("buffer_secs", value).apply();
    }

    public static int bufferMb(Context c) {
        return prefs(c).getInt("buffer_mb", 0);
    }

    public static void setBufferMb(Context c, int value) {
        prefs(c).edit().putInt("buffer_mb", value).apply();
    }

    public static int diskGb(Context c) {
        return prefs(c).getInt("disk_gb", 0);
    }

    public static void setDiskGb(Context c, int value) {
        prefs(c).edit().putInt("disk_gb", value).apply();
    }

    public static File cacheDir(Context c) {
        File dir = new File(c.getCacheDir(), "exo");
        if (!dir.exists()) dir.mkdirs();
        return dir;
    }

    public static long diskBytes(Context c) {
        return 0L;
    }

    public static long cacheSize(Context c) {
        return 0L;
    }

    public static synchronized void clearCache(Context c) {
        // Nothing is cached by this build.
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
