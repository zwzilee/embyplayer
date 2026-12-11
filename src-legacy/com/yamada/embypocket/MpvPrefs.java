package com.yamada.embypocket;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * mpv engine preferences. Every value maps onto a real mpv option applied in
 * {@link com.yamada.embypocket.play.MpvBackend#configure()} before mpvInit() - mpv only reads
 * most of these at load time, so changing one here affects the next playback, not the current.
 */
public final class MpvPrefs {

    public static final String AUTO = "auto";
    public static final String HW_PLUS = "hw+";
    public static final String HW = "hw";
    public static final String SW = "sw";

    private static final String K_HWDEC = "mpv_hwdec";
    private static final String K_EXTRA = "mpv_extra";
    private static final String K_CACHE_MB = "mpv_cache_mb";
    private static final String K_CACHE_SECS = "mpv_cache_secs";
    private static final String K_DISK_GB = "mpv_disk_gb";

    private MpvPrefs() {
    }

    private static SharedPreferences store(Context c) {
        return c.getSharedPreferences(PlayerActivity.PREFS, Context.MODE_PRIVATE);
    }

    /* ------------------------------------------------------------- decode */

    public static String hwdec(Context c) {
        String v = store(c).getString(K_HWDEC, AUTO);
        return v == null || v.isEmpty() ? AUTO : v;
    }

    public static void setHwdec(Context c, String value) {
        store(c).edit().putString(K_HWDEC, value).apply();
    }

    public static String hwdecLabel(Context c) {
        String v = hwdec(c);
        if (HW_PLUS.equals(v)) return "HW+";
        if (HW.equals(v)) return "HW";
        if (SW.equals(v)) return "SW";
        return "Auto";
    }

    /** mpv "hwdec" value for a mode. Auto keeps the current try-both list. */
    public static String hwdecValue(String choice) {
        if (HW_PLUS.equals(choice)) return "mediacodec-copy";
        if (HW.equals(choice)) return "mediacodec";
        if (SW.equals(choice)) return "no";
        return "mediacodec,mediacodec-copy";
    }

    /* -------------------------------------------- gpu-next / HDR / Dolby Vision */

    private static final String K_GPUNEXT = "mpv_gpunext";
    private static final String K_HDR = "mpv_hdr";
    private static final String K_DV_CORRECT = "mpv_dv_correct";

    /**
     * gpu-next renderer (libplacebo).
     *
     * vo=gpu on Android maps to the OpenGL ES path, which cannot do HDR output and has no
     * Dolby Vision reshaping. gpu-next is the libplacebo-backed vo and is the only one that
     * can do either. It is a separate switch rather than implied by HDR because gpu-next
     * changes the render path for every file, and some older devices shader-compile slowly.
     */
    public static boolean gpuNext(Context c) {
        return store(c).getBoolean(K_GPUNEXT, false);
    }

    public static void setGpuNext(Context c, boolean on) {
        store(c).edit().putBoolean(K_GPUNEXT, on).apply();
    }

    /**
     * Request HDR output on the display (target-colorspace-hint).
     *
     * Has no effect unless gpu-next is the active vo - vo=gpu cannot tell Android to switch
     * to an HDR colorspace. Also needs Android 9+, where the platform API for it exists.
     */
    public static boolean hdrOutput(Context c) {
        return store(c).getBoolean(K_HDR, false) && gpuNext(c) && android.os.Build.VERSION.SDK_INT >= 28;
    }

    public static void setHdrOutput(Context c, boolean on) {
        store(c).edit().putBoolean(K_HDR, on).apply();
    }

    /** True when HDR is switched on but unusable, so the UI can say why instead of lying. */
    public static boolean hdrUnsupported(Context c) {
        return store(c).getBoolean(K_HDR, false)
                && (!gpuNext(c) || android.os.Build.VERSION.SDK_INT < 28);
    }

    /**
     * Dolby Vision colour correction.
     *
     * P5 (profile 5) files carry no usable fallback colours: without reshaping, everything
     * comes out green/purple. mpv can only reshape through libplacebo, so this implies
     * gpu-next. Hardware correction keeps MediaCodec doing the decode and lets libplacebo
     * reshape the frames; software correction decodes in ffmpeg instead, which is slower but
     * works on devices whose MediaCodec rejects DV streams outright.
     */
    public static String dvCorrection(Context c) {
        String v = store(c).getString(K_DV_CORRECT, "off");
        if ("hw".equals(v) || "sw".equals(v)) return v;
        return "off";
    }

    public static void setDvCorrection(Context c, String mode) {
        String v = "hw".equals(mode) || "sw".equals(mode) ? mode : "off";
        store(c).edit().putString(K_DV_CORRECT, v).apply();
    }

    public static boolean dvNeedsGpuNext(Context c) {
        return !"off".equals(dvCorrection(c));
    }

    /* ------------------------------------------- audio downmix / subtitle compat */

    private static final String K_STEREO = "mpv_force_stereo";
    private static final String K_LOWQ = "mpv_low_quality";
    private static final String K_SUB_SCALE = "mpv_sub_fit";

    /**
     * Downmix multichannel audio to stereo.
     *
     * Symptom this fixes: on a stereo-only output path some multichannel layouts come out
     * with whole channels missing (dialogue gone, only effects left), because the sink
     * picks a downmix matrix that drops the centre channel. Forcing stereo makes mpv use a
     * plain 2.0 downmix instead.
     */
    public static boolean forceStereo(Context c) {
        return store(c).getBoolean(K_STEREO, false);
    }

    public static void setForceStereo(Context c, boolean on) {
        store(c).edit().putBoolean(K_STEREO, on).apply();
    }

    /**
     * Cheap decoding: skip the loop filter on non-key frames and allow the fast decode
     * flags. Trades real picture quality for throughput - only worth it when the device
     * cannot keep up with a high-bitrate file.
     */
    public static boolean lowQuality(Context c) {
        return store(c).getBoolean(K_LOWQ, false);
    }

    public static void setLowQuality(Context c, boolean on) {
        store(c).edit().putBoolean(K_LOWQ, on).apply();
    }

    /**
     * Make graphical (ASS/SSA) subtitles follow the video's scaled geometry.
     *
     * Anime releases often carry a 1920x1080 ASS script over a cropped 1920x800 video, so
     * signs and karaoke land in the wrong place. Telling mpv to use the video's aspect data
     * for ASS rendering fixes the offsets.
     */
    public static boolean fitGraphicSubs(Context c) {
        return store(c).getBoolean(K_SUB_SCALE, false);
    }

    public static void setFitGraphicSubs(Context c, boolean on) {
        store(c).edit().putBoolean(K_SUB_SCALE, on).apply();
    }

    /* -------------------------------------------------------- extra lines */

    public static String extra(Context c) {
        String v = store(c).getString(K_EXTRA, "");
        return v == null ? "" : v;
    }

    public static void setExtra(Context c, String value) {
        store(c).edit().putString(K_EXTRA, value == null ? "" : value).apply();
    }

    /** True when the line is a plain "key=value" option we are willing to pass through. */
    public static boolean acceptOption(String line) {
        if (line == null) return false;
        String text = line.trim();
        if (text.isEmpty() || text.startsWith("#") || text.startsWith(";")) return false;
        int eq = text.indexOf('=');
        if (eq <= 0) return false;
        String key = text.substring(0, eq).trim().toLowerCase(java.util.Locale.US);
        if (key.startsWith("--")) key = key.substring(2);
        // Anything that can pull in another config or run a script is refused: a pasted
        // config file is not supposed to become remote code execution.
        for (String blocked : BLOCKED) {
            if (key.equals(blocked) || key.startsWith(blocked + "-")) return false;
        }
        return key.matches("[a-z0-9_\\-.]+");
    }

    private static final String[] BLOCKED = {
            "config", "include", "script", "load-scripts", "input-conf", "input-default-bindings",
            "watch-later-directory", "screenshot-directory", "log-file", "dump-stats"
    };

    public static String optionKey(String line) {
        String text = line.trim();
        int eq = text.indexOf('=');
        String key = text.substring(0, eq).trim();
        if (key.startsWith("--")) key = key.substring(2);
        return key.trim();
    }

    public static String optionValue(String line) {
        String text = line.trim();
        return text.substring(text.indexOf('=') + 1).trim();
    }

    /* -------------------------------------------------------------- cache */

    /** Buffered bytes; the floor is 100 MB, mpv starts re-reading sooner than that. */
    public static int cacheMb(Context c) {
        return clamp(store(c).getInt(K_CACHE_MB, 100), 100, 1000);
    }

    public static void setCacheMb(Context c, int value) {
        store(c).edit().putInt(K_CACHE_MB, clamp(value, 100, 1000)).apply();
    }

    /** Seconds of media kept ahead; never below 30, otherwise seeking stalls. */
    public static int cacheSecs(Context c) {
        return clamp(store(c).getInt(K_CACHE_SECS, 30), 30, 1000);
    }

    public static void setCacheSecs(Context c, int value) {
        store(c).edit().putInt(K_CACHE_SECS, clamp(value, 30, 1000)).apply();
    }

    public static int diskGb(Context c) {
        return clamp(store(c).getInt(K_DISK_GB, 0), 0, 20);
    }

    public static void setDiskGb(Context c, int value) {
        store(c).edit().putInt(K_DISK_GB, clamp(value, 0, 20)).apply();
    }

    /* -------------------------------------------------------------- cache files */

    /** The directory mpv writes its disk cache into (see MpvBackend.applyUserOptions). */
    public static java.io.File cacheDir(Context c) {
        // filesDir: the system can clear cacheDir at any time, which silently threw the
        // whole mpv disk cache away between launches.
        java.io.File dir = new java.io.File(c.getFilesDir(), "mpv-cache");
        if (!dir.exists()) {
            dir.mkdirs();
            java.io.File legacy = new java.io.File(c.getCacheDir(), "mpv-cache");
            java.io.File[] old = legacy.listFiles();
            if (old != null) for (java.io.File f : old) {
                try { if (!new java.io.File(dir, f.getName()).exists()) f.renameTo(new java.io.File(dir, f.getName())); }
                catch (Throwable ignored) {}
            }
        }
        return dir;
    }

    /** Total bytes currently held by the disk cache. */
    public static long cacheSize(Context c) {
        return sizeOf(cacheDir(c));
    }

    private static long sizeOf(java.io.File file) {
        if (file == null || !file.exists()) return 0;
        if (file.isFile()) return file.length();
        java.io.File[] children = file.listFiles();
        if (children == null) return 0;
        long total = 0;
        for (java.io.File child : children) total += sizeOf(child);
        return total;
    }

    /** Deletes every cached file; the directory itself stays so the next playback can reuse it. */
    public static void clearCache(Context c) {
        wipe(cacheDir(c));
    }

    private static void wipe(java.io.File file) {
        if (file == null || !file.exists()) return;
        if (file.isFile()) {
            //noinspection ResultOfMethodCallIgnored
            file.delete();
            return;
        }
        java.io.File[] children = file.listFiles();
        if (children != null) for (java.io.File child : children) wipe(child);
    }

    /** "0 B" / "12.4 MB" / "1.8 GB" for the settings readout. */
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
