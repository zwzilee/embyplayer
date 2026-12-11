package com.yamada.embypocket.play;

import com.yamada.embypocket.PlaybackUa;
import com.yamada.embypocket.MpvPrefs;

import android.content.Context;
import android.graphics.Bitmap;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.ViewGroup;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import is.xyz.mpv.MPVLib;

/**
 * libmpv backend, JNI-embedded (libmpv + libplayer.so from mpv-android, all arm64-v8a).
 *
 * No external player app is launched: MPVLib.INSTANCE.create(ctx) boots libmpv in-process
 * and we render straight into a SurfaceView via vo=gpu / gpu-context=android.
 */
public class MpvBackend extends PlaybackBackend implements MPVLib.EventObserver, SurfaceHolder.Callback {

    private static final String TAG = "MpvBackend";

    private final Context ctx;
    private final SurfaceView surface;
    private final MPVLib mpv = MPVLib.INSTANCE;

    /** The vo chosen at configure(), re-asserted on every surface change. */
    private String activeVo = "gpu";
    private volatile boolean created;
    private volatile boolean fileLoaded;
    private volatile boolean fileStarted;
    private volatile boolean networkInput;
    private String videoLayout = "fit";
    private boolean surfaceReady;
    private boolean attached;
    private String pendingUrl;
    private Map<String, String> pendingHeaders;
    private long pendingStartMs;
    private boolean pendingPlay;

    private double lastPosSec = -1;
    private long lastPosAt;
    private boolean ended;
    private boolean subtitleEnabled = true;
    private boolean styledTextSubtitles;
    private boolean overlayTextActive;

    /** Track lists, index == order reported to PlayerActivity. */
    private final List<Track> videoTracks = new ArrayList<>();
    private final List<Track> audioTracks = new ArrayList<>();
    private final List<Track> subTracks = new ArrayList<>();
    private final Map<String, Object> props = new ConcurrentHashMap<>();

    private static final class Track {
        final int id;
        final String name;
        final String lang;
        Track(int id, String name, String lang) {
            this.id = id;
            this.name = name == null ? "" : name;
            this.lang = lang == null ? "" : lang;
        }
    }

    public MpvBackend(Context ctx, ViewGroup container, Listener listener) {
        super(container, listener);
        this.ctx = ctx.getApplicationContext();
        this.surface = new SurfaceView(ctx);
        this.surface.setLayoutParams(new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        this.surface.getHolder().addCallback(this);
        container.addView(this.surface, 0);

        MPVLib.addObserver(this);
        created = true;
        try {
            mpv.create(ctx.getApplicationContext());
            configure();
        } catch (Throwable t) {
            created = false;
            ui.post(() -> listener.onError("libmpv 初始化失败: " + t));
        }
    }

    private void configure() {
        // Order matters: everything below must be set BEFORE init(). mpv-android does
        // not touch "vo" here — it attaches the surface first and only then enables
        // the gpu vo, otherwise the vout tries to spin up with no window.
        opt("gpu-context", "android");
        opt("gpu-debug", "no");

        /*
         * Render pipeline selection.
         *
         * vo=gpu on Android is the OpenGL ES renderer: no HDR output, no Dolby Vision
         * reshaping, no libplacebo. vo=gpu-next is the libplacebo one and is required for
         * both HDR and DV, so either of those switches upgrades the vo on its own rather
         * than silently doing nothing.
         */
        boolean gpuNext = MpvPrefs.gpuNext(ctx) || MpvPrefs.hdrOutput(ctx)
                || MpvPrefs.dvNeedsGpuNext(ctx);
        activeVo = gpuNext ? "gpu-next" : "gpu";
        if (gpuNext) {
            opt("vo", "gpu-next");
            // libplacebo on Android goes through GLES; do not pin the old opengl-es flag.
            opt("gpu-api", "opengl");
        } else {
            opt("vo", "gpu");
            opt("opengl-es", "yes");
        }

        opt("hwdec", MpvPrefs.hwdecValue(MpvPrefs.hwdec(ctx)));
        opt("hwdec-codecs", "h264,hevc,mpeg4,mpeg2video,vp8,vp9,av1");
        // AFTER the user's decode mode on purpose: Dolby Vision correction has to override
        // hwdec (hw copy for hardware reshape, plain software where MediaCodec refuses DV),
        // and running it first meant the line above silently put hwdec back.
        mpv_dv_and_hdr(ctx);
        /*
         * Decode speed vs. picture quality.
         *
         * The cheap path was previously always on, which quietly degraded every file even
         * when the device had headroom. It is a real trade (skipping the loop filter on
         * non-key frames is visible on gradients), so it is a switch: on for devices that
         * stutter on high-bitrate 4K, off otherwise.
         */
        if (MpvPrefs.lowQuality(ctx)) {
            opt("vd-lavc-fast", "yes");
            opt("vd-lavc-skiploopfilter", "nonkey");
        } else {
            opt("vd-lavc-fast", "no");
            opt("vd-lavc-skiploopfilter", "none");
        }
        stereo_and_subs(ctx);
        opt("audio-set-media-role", "yes");
        opt("audio-exclusive", "no");
        opt("ao", "audiotrack,opensles");
        opt("sub-auto", "fuzzy");
        opt("sub-codepage", "auto");
        opt("osd-level", "0");
        opt("osd-bar", "no");
        opt("ytdl", "no");
        opt("idle", "yes");
        opt("keep-open", "no");
        opt("terminal", "yes");
        // 诊断用：把 mpv 自己的告警留在环形缓冲里
        opt("msg-level", "all=info");
        opt("input-default-bindings", "no");
        opt("input-vo-keyboard", "no");
        opt("osc", "no");
        opt("load-scripts", "no");
        opt("config", "no");
        opt("save-position-on-quit", "no");
        opt("demuxer-max-bytes", "128MiB");
        opt("demuxer-max-back-bytes", "32MiB");
        opt("cache", "yes");
        opt("cache-secs", "60");
        // mpv uses video-params (including pixel aspect/rotation) for auto fit.
        opt("keepaspect", "yes");
        opt("panscan", "0");
        opt("video-aspect-override", "-1");
        opt("video-zoom", "0");
        opt("video-pan-x", "0");
        opt("video-pan-y", "0");
        opt("force-seekable", "yes");
        opt("user-agent", PlaybackUa.current());
        opt("tls-verify", "yes");
        String ca = ensureCacert();
        if (ca != null) opt("tls-ca-file", ca);
        mpv.init();

        observe("time-pos", MPVLib.MPV_FORMAT_DOUBLE);
        // after the built-in defaults so a user override wins
        applyUserOptions();
        observe("duration", MPVLib.MPV_FORMAT_DOUBLE);
        observe("pause", MPVLib.MPV_FORMAT_FLAG);
        observe("paused-for-cache", MPVLib.MPV_FORMAT_FLAG);
        observe("cache-speed", MPVLib.MPV_FORMAT_INT64);
        observe("demuxer-cache-duration", MPVLib.MPV_FORMAT_DOUBLE);
        observe("eof-reached", MPVLib.MPV_FORMAT_FLAG);
        observe("track-list/count", MPVLib.MPV_FORMAT_INT64);
        observe("video-params/w", MPVLib.MPV_FORMAT_INT64);
        observe("video-params/h", MPVLib.MPV_FORMAT_INT64);
        observe("hwdec-current", MPVLib.MPV_FORMAT_STRING);
        observe("video-codec", MPVLib.MPV_FORMAT_STRING);
        observe("audio-codec-name", MPVLib.MPV_FORMAT_STRING);
        observe("aid", MPVLib.MPV_FORMAT_INT64);
        observe("sid", MPVLib.MPV_FORMAT_INT64);
        observe("vid", MPVLib.MPV_FORMAT_INT64);
        observe("sub-text", MPVLib.MPV_FORMAT_STRING);
        observe("tracks-changed", MPVLib.MPV_FORMAT_NONE);
    }

    /**
     * Settings page knobs: decode mode (already applied above), the cache window, and any
     * user-supplied mpv.conf lines. mpv reads these once at load, so a change lands on the
     * next playback rather than the running one.
     */
    private void applyUserOptions() {
        int diskGb = MpvPrefs.diskGb(ctx);
        int cacheMb = MpvPrefs.cacheMb(ctx);
        int cacheSecs = MpvPrefs.cacheSecs(ctx);
        if (diskGb > 0) {
            // 只用 mpv 自己的内存窗口，磁盘缓存交给系统；自建 cache_dir 那套已经删掉。
            opt("cache-on-disk", "no");
            opt("demuxer-max-bytes", String.valueOf(cacheMb > 0 ? cacheMb * 1024L * 1024L
                    : diskGb * 1024L * 1024L));
        } else if (cacheMb > 0) {
            opt("cache-on-disk", "no");
            opt("demuxer-max-bytes", String.valueOf(cacheMb * 1024L * 1024L));
        }
        if (cacheSecs > 0) opt("cache-secs", String.valueOf(Math.min(cacheSecs, 90)));
        // A hard ceiling on the in-memory read-ahead: mpv otherwise buffers ahead without
        // limit and stalls before the first frame on slow servers.
        opt("demuxer-max-back-bytes", "16MiB");
        String extra = MpvPrefs.extra(ctx);
        if (!extra.isEmpty()) {
            for (String line : extra.split("\r?\n")) {
                if (!MpvPrefs.acceptOption(line)) continue;
                opt(MpvPrefs.optionKey(line), MpvPrefs.optionValue(line));
            }
        }
    }

    /**
     * Dolby Vision reshaping and HDR display output.
     *
     * Both are libplacebo features, so both are no-ops without gpu-next - hence the guard
     * here as well as the vo upgrade above. Everything is applied as an option before
     * mpv.init(), because mpv reads the render pipeline only at load time.
     */
    private void mpv_dv_and_hdr(Context ctx) {
        String dv = MpvPrefs.dvCorrection(ctx);
        if (!"off".equals(dv)) {
            // Let libplacebo handle the DV layer instead of passing it through untouched.
            opt("vd-lavc-dr", "yes");
            opt("target-colorspace-hint", "yes");
            if ("hw".equals(dv)) {
                // Hardware decode + libplacebo reshape: fastest path, needs a MediaCodec that
                // will hand back the RPU rather than refusing the stream.
                opt("hwdec", "mediacodec-copy");
            } else {
                // Software decode: works even where MediaCodec rejects DV, at real CPU cost.
                opt("hwdec", "no");
            }
            // tone-mapping stays available as the fallback when the display cannot do DV.
            opt("tone-mapping", "auto");
            opt("hdr-compute-peak", "yes");
        }
        if (MpvPrefs.hdrOutput(ctx)) {
            opt("target-colorspace-hint", "yes");
            if (!"off".equals(dv)) opt("tone-mapping", "auto");
            opt("hdr-compute-peak", "yes");
        }
    }

    /**
     * Audio downmix and graphic-subtitle geometry.
     *
     * Both are plain mpv options with no libplacebo dependency, so they apply on either vo.
     */
    private void stereo_and_subs(Context ctx) {
        if (MpvPrefs.forceStereo(ctx)) {
            // Explicit 2.0 downmix instead of letting the sink drop channels.
            opt("audio-channels", "stereo");
        }
        if (MpvPrefs.fitGraphicSubs(ctx)) {
            /*
             * ASS scripts are authored against the encoded frame size. When the release
             * crops the video (1920x1080 script over a 1920x800 picture) the signs land in
             * the wrong place. `sub-ass-use-video-data` is the current option for telling
             * mpv to take its geometry from the video; the older
             * `sub-ass-vsfilter-aspect-compat` is deprecated in this mpv build (it prints
             * "replaced by sub-ass-use-video-data"), so the new name is used directly.
             */
            opt("sub-ass-use-video-data", "all");
            opt("sub-ass-force-margins", "yes");
        }
    }

    private void opt(String k, String v) {
        try { mpv.setOptionString(k, v); } catch (Throwable ignored) {}
    }

    /**
     * mpv links its own ffmpeg build, so it does not see the Android system trust
     * store. Unpack the bundled Mozilla CA bundle on first use.
     */
    private String ensureCacert() {
        try {
            File f = new File(ctx.getFilesDir(), "cacert.pem");
            if (f.exists() && f.length() > 1024) return f.getAbsolutePath();
            InputStream in = ctx.getAssets().open("cacert.pem");
            FileOutputStream out = new FileOutputStream(f);
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            out.flush();
            out.close();
            in.close();
            return f.getAbsolutePath();
        } catch (Throwable t) {
            return null;
        }
    }

    private void observe(String p, int fmt) {
        try { mpv.observeProperty(p, fmt); } catch (Throwable ignored) {}
    }

    @Override public String id() { return "mpv"; }
    @Override public String displayName() { return "MPV (libmpv)"; }

    /* -------- surface -------- */

    @Override
    public void surfaceCreated(SurfaceHolder holder) {}

    @Override
    public void surfaceChanged(SurfaceHolder holder, int format, int w, int h) {
        if (!created) return;
        Surface s = holder.getSurface();
        if (s == null || !s.isValid()) return;
        try {
            mpv.attachSurface(s);
            attached = true;
            surfaceReady = true;
            mpv.setPropertyString("android-surface-size", w + "x" + h);
            // Re-assert the SAME vo that configure() chose. Hardcoding "gpu" here used to
            // silently undo a gpu-next selection the moment the surface was created.
            mpv.setPropertyString("vo", activeVo);
            mpv.setOptionString("force-window", "yes");
        } catch (Throwable ignored) {}
        if (pendingUrl != null) {
            String u = pendingUrl;
            pendingUrl = null;
            doOpen(u, pendingHeaders, pendingStartMs, pendingPlay);
        }
    }

    @Override
    public void surfaceDestroyed(SurfaceHolder holder) {
        if (!created) return;
        try {
            mpv.setPropertyString("vo", "null");
            mpv.setOptionString("force-window", "no");
            mpv.detachSurface();
        } catch (Throwable ignored) {}
        attached = false;
        surfaceReady = false;
    }

    /* -------- open -------- */

    @Override
    public void open(String url, Map<String, String> headers, long startPositionMs, String title) {
        if (!created) throw new IllegalStateException("libmpv 未就绪");
        resetPlaybackMetrics();
        String scheme = android.net.Uri.parse(url).getScheme();
        networkInput = "http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme);
        pendingUrl = null;
        pendingHeaders = headers;
        pendingStartMs = startPositionMs;
        pendingPlay = true;
        ended = false;
        if (!surfaceReady) {
            pendingUrl = url;
            return;
        }
        doOpen(url, headers, startPositionMs, true);
    }

    private void doOpen(String url, Map<String, String> headers, long startMs, boolean autoplay) {
        try {
            applyVideoLayout();
            // mpv has no per-request header list for the generic ffmpeg demuxer path,
            // but http-header-fields accepts "K: V,K2: V2" for http(s) inputs.
            if (headers != null && !headers.isEmpty()) {
                for(Map.Entry<String,String> h:headers.entrySet())if("User-Agent".equalsIgnoreCase(h.getKey()))opt("user-agent",h.getValue());
                StringBuilder b = new StringBuilder();
                for (Map.Entry<String, String> e : headers.entrySet()) {
                    if (e.getKey() == null || e.getValue() == null) continue;
                    if (b.length() > 0) b.append(',');
                    b.append(e.getKey()).append(": ").append(e.getValue());
                }
                try { mpv.setPropertyString("http-header-fields", b.toString()); } catch (Throwable ignored) {}
            }
            List<String> cmd = new ArrayList<>();
            cmd.add("loadfile");
            String loadUrl = url;
            Map<String, String> fileOptions = new LinkedHashMap<>();
            if ("http".equalsIgnoreCase(android.net.Uri.parse(url).getScheme())
                    || "https".equalsIgnoreCase(android.net.Uri.parse(url).getScheme())) {
                // 直接把这个地址交给 mpv，用自己的流缓存。
                // 之前那套 lavf://shared:<sha256(url)> + cache_dir 的自建共享缓存，
                // 一旦目录里留下半截数据，就会「一开播就 EOF」，而且清不干净；
                // Hills 的同名方案对我们的签名直链并不安全，这里先回归官方做法。
                opt("cache", "yes");
                opt("cache-secs", "80");
                opt("demuxer-max-bytes", "256MiB");
                opt("demuxer-readahead-secs", "40");
                opt("network-timeout", "30");
            }
            cmd.add(loadUrl);
            cmd.add("replace");
            // mpv syntax: loadfile <url> [<flags> [<index> [<options>]]]
            // index must be present before the per-file options map.
            cmd.add("-1");
            if (startMs > 0) {
                fileOptions.put("start=", String.valueOf(startMs / 1000.0));
            }
            if (fileOptions.isEmpty()) {
                // keep the plain two-token form when there is nothing to pass
            } else {
                StringBuilder joined = new StringBuilder();
                for (Map.Entry<String, String> e : fileOptions.entrySet()) {
                    if (joined.length() > 0) joined.append(',');
                    joined.append(e.getKey()).append(e.getValue());
                }
                cmd.add(joined.toString());
            }
            mpv.command(cmd.toArray(new String[0]));
            if (!autoplay) mpv.setPropertyBoolean("pause", true);
            ui.post(() -> listener.onInfo("libmpv " + safeGet("mpv-version")));
        } catch (Throwable t) {
            ui.post(() -> listener.onError("mpv loadfile 失败: " + t));
        }
    }

    private String safeGet(String prop) {
        try {
            String v = mpv.getPropertyString(prop);
            return v == null ? "" : v;
        } catch (Throwable t) {
            return "";
        }
    }

    @Override
    public void setVideoLayout(String mode) {
        videoLayout = VideoAspect.normalizeMode(mode);
        if (created) applyVideoLayout();
    }

    private void applyVideoLayout() {
        // panscan=1 uniformly fills the native output viewport and clips centrally;
        // it does not disable keepaspect. Ratios are explicit source DAR overrides.
        cmd("set", "keepaspect", "yes");
        cmd("set", "video-aspect-override", "ratio16_9".equals(videoLayout) ? "16:9"
                : "ratio4_3".equals(videoLayout) ? "4:3" : "-1");
        cmd("set", "panscan", "crop".equals(videoLayout) ? "1" : "0");
        cmd("set", "video-zoom", "0");
        cmd("set", "video-pan-x", "0");
        cmd("set", "video-pan-y", "0");
        // Re-assert the subtitle channel: a layout change must not leave the text overlay and
        // mpv's own renderer both off.
        cmd("set", "sub-visibility", subtitleEnabled && !overlayTextActive ? "yes" : "no");
    }

    /* -------- controls -------- */

    @Override public void play() { cmd("set", "pause", "no"); }
    @Override public void pause() { cmd("set", "pause", "yes"); }

    @Override
    public void seekTo(long ms) {
        cmd("seek", String.valueOf(ms / 1000.0), "absolute", "exact");
    }

    /** 播放中切解码模式：mpv 支持运行时改 hwdec，下一帧就生效。 */
    public void applyHwdec(String value) {
        try {
            if (mpv != null && value != null && !value.isEmpty()) {
                mpv.setPropertyString("hwdec", value);
            }
        } catch (Throwable ignored) {}
    }

    public void setSpeed(float speed) {
        try { mpv.setPropertyDouble("speed", speed); } catch (Throwable ignored) {}
    }

    @Override
    public void setVolume(float volume) {
        try { mpv.setPropertyDouble("volume", Math.max(0, Math.min(1, volume)) * 100.0); } catch (Throwable ignored) {}
    }

    @Override
    public void selectAudioTrack(int index) {
        if (index < 0) { cmd("set", "aid", "no"); return; }
        if (index >= audioTracks.size()) return;
        cmd("set", "aid", String.valueOf(audioTracks.get(index).id));
    }

    @Override
    public void selectSubtitle(int index) {
        if (index < 0) { cmd("set", "sid", "no"); return; }
        if (index >= subTracks.size()) return;
        cmd("set", "sid", String.valueOf(subTracks.get(index).id));
    }

    @Override
    public void setSubtitleEnabled(boolean enabled) {
        subtitleEnabled = enabled;
        cmd("set", "sub-visibility", enabled && !overlayTextActive ? "yes" : "no");
        if (!enabled) ui.post(() -> listener.onSubtitleText(""));
    }

    /** Text cues use the app's styled TextView; bitmap cues keep native rendering. */
    public void useStyledTextSubtitles(boolean enabled) {
        styledTextSubtitles = enabled;
        if (!enabled) overlayTextActive = false;
        cmd("set", "sub-visibility", subtitleEnabled && !overlayTextActive ? "yes" : "no");
    }

    @Override
    public boolean isPlaying() {
        Object o = props.get("pause");
        return o instanceof Boolean && !((Boolean) o);
    }

    @Override
    public long positionMs() {
        long now = secondsToMs(props.get("time-pos"));
        // A property update can arrive after a newer one; never report a step backwards.
        if (now > 0 && now < lastPositionMs) return lastPositionMs;
        if (now > 0) lastPositionMs = now;
        return now;
    }

    /** Last reported position, so an out-of-order property sample cannot rewind the UI. */
    private volatile long lastPositionMs;

    @Override
    public boolean isBuffering() {
        return created && fileStarted && flag(props.get("paused-for-cache"))
                && !flag(props.get("pause"));
    }

    @Override
    public long networkBytesPerSecond() {
        // mpv's cache-speed is bytes/s on this input; never use device TrafficStats.
        return created && fileStarted && networkInput
                ? (long) nonNegativeNumber(props.get("cache-speed")) : 0;
    }

    @Override
    public long bufferedPositionMs() {
        if (!created || !fileLoaded) return 0;
        long position = positionMs();
        long ahead = secondsToMs(props.get("demuxer-cache-duration"));
        long end = ahead > Long.MAX_VALUE - position ? Long.MAX_VALUE : position + ahead;
        return durationMs > 0 ? Math.min(durationMs, end) : end;
    }

    private void resetPlaybackMetrics() {
        lastPositionMs = 0;
        fileLoaded = false;
        fileStarted = false;
        networkInput = false;
        props.clear();
        prepared = false;
        durationMs = 0;
        lastPosSec = -1;
        lastPosAt = 0;
    }

    private static boolean isCacheProperty(String property) {
        return "paused-for-cache".equals(property) || "cache-speed".equals(property)
                || "demuxer-cache-duration".equals(property);
    }

    /** JNI may report unavailable properties or stringify a numeric value. */
    static double nonNegativeNumber(Object value) {
        try {
            double number = value instanceof Number ? ((Number) value).doubleValue()
                    : value instanceof String ? Double.parseDouble(((String) value).trim()) : 0;
            return number >= 0 && !Double.isNaN(number) && !Double.isInfinite(number) ? number : 0;
        } catch (RuntimeException ignored) {
            return 0;
        }
    }

    static long secondsToMs(Object value) {
        return (long) Math.min(Long.MAX_VALUE, nonNegativeNumber(value) * 1000);
    }

    static boolean flag(Object value) {
        if (value instanceof Boolean) return (Boolean) value;
        if (value instanceof Number) return nonNegativeNumber(value) != 0;
        return "yes".equalsIgnoreCase(String.valueOf(value))
                || "true".equalsIgnoreCase(String.valueOf(value)) || "1".equals(value);
    }

    @Override
    public String technicalInfo() {
        StringBuilder b = new StringBuilder();
        String vc = safeGet("video-codec");
        String ac = safeGet("audio-codec-name");
        String hw = safeGet("hwdec-current");
        String w = safeGet("video-params/w");
        String h = safeGet("video-params/h");
        String fps = safeGet("container-fps");
        if (!vc.isEmpty()) b.append("video: ").append(vc);
        if (!w.isEmpty()) b.append(' ').append(w).append('x').append(h);
        if (!fps.isEmpty()) b.append(' ').append(fps).append("fps");
        if (!hw.isEmpty()) b.append("  hwdec=").append(hw);
        if (!b.toString().isEmpty()) b.append('\n');
        if (!ac.isEmpty()) b.append("audio: ").append(ac).append('\n');
        b.append("mpv: ").append(safeGet("mpv-version"));
        return b.toString().trim();
    }

    private void cmd(String... args) {
        try { mpv.command(args); } catch (Throwable ignored) {}
    }

    @Override
    public void release() {
        super.release();
        boolean wasCreated = created;
        created = false;
        resetPlaybackMetrics();
        pendingUrl = null;
        pendingHeaders = null;
        surfaceReady = false;
        try { MPVLib.removeObserver(this); } catch (Throwable ignored) {}
        try { if (wasCreated) mpv.destroy(); } catch (Throwable ignored) {}
        resetPlaybackMetrics();
        try { container.removeView(surface); } catch (Throwable ignored) {}
    }

    /** Grab a still for the notification / info panel. */
    public Bitmap thumbnail(int width) {
        try { return mpv.grabThumbnail(width); } catch (Throwable t) { return null; }
    }

    /* -------- MPVLib.EventObserver -------- */

    @Override
    public void event(int eventId) {
        if (!created) return;
        switch (eventId) {
            case MPVLib.MPV_EVENT_START_FILE:
                props.remove("paused-for-cache");
                props.remove("cache-speed");
                props.remove("demuxer-cache-duration");
                fileStarted = true;
                break;
            case MPVLib.MPV_EVENT_FILE_LOADED:
                fileLoaded = true;
                applyVideoLayout();
                refreshTracks();
                break;
            case MPVLib.MPV_EVENT_END_FILE:
            case MPVLib.MPV_EVENT_SHUTDOWN:
                fileLoaded = false;
                fileStarted = false;
                props.remove("paused-for-cache");
                props.remove("cache-speed");
                props.remove("demuxer-cache-duration");
                if (!ended) {
                    ended = true;
                    ui.post(listener::onEnded);
                }
                break;
            default:
                break;
        }
    }

    @Override
    public void eventProperty(String property) {
        if (!created) return;
        // MPV_FORMAT_NONE also reports an unavailable/unset observed property.
        if (isCacheProperty(property)) props.remove(property);
        if ("tracks-changed".equals(property)) refreshTracks();
    }

    @Override
    public void eventProperty(String property, boolean value) {
        if (!created || (isCacheProperty(property) && !fileStarted)) return;
        props.put(property, value);
        if ("eof-reached".equals(property) && value && !ended) {
            fileLoaded = false;
            fileStarted = false;
            ended = true;
            ui.post(listener::onEnded);
        }
    }

    @Override
    public void eventProperty(String property, long value) {
        if (!created || (isCacheProperty(property) && !fileStarted)) return;
        props.put(property, value);
        if ("track-list/count".equals(property)) refreshTracks();
        else if ("video-params/w".equals(property) || "video-params/h".equals(property)) {
            int w = intProp("video-params/w");
            int h = intProp("video-params/h");
            if (w > 0 && h > 0) ui.post(() -> listener.onVideoSize(w, h));
        }
    }

    @Override
    public void eventProperty(String property, double value) {
        if (!created || (isCacheProperty(property) && !fileStarted)) return;
        props.put(property, value);
        if ("time-pos".equals(property)) {
            lastPosSec = value;
            lastPosAt = android.os.SystemClock.elapsedRealtime();
            long dur = durationMs;
            if (dur <= 0) {
                Object d = props.get("duration");
                if (d instanceof Double) dur = (long) (((Double) d) * 1000);
            }
            final long p = (long) (value * 1000), fd = dur;
            ui.post(() -> listener.onProgress(p, fd));
            if (!prepared && dur > 0) {
                prepared = true;
                durationMs = dur;
                final long dprep = dur;
                ui.post(() -> listener.onPrepared(dprep));
            }
        } else if ("duration".equals(property)) {
            if (value > 0 && durationMs <= 0) {
                durationMs = (long) (value * 1000);
                final long d = durationMs;
                if (!prepared) {
                    prepared = true;
                    ui.post(() -> listener.onPrepared(d));
                }
            }
        }
    }

    @Override
    public void eventProperty(String property, String value) {
        if (!created || (isCacheProperty(property) && !fileStarted)) return;
        if (value == null) props.remove(property);
        else props.put(property, value);
        if ("sub-text".equals(property)) {
            final String t = value == null ? "" : value;
            boolean textCue = styledTextSubtitles && subtitleEnabled && !t.isEmpty();
            if (textCue != overlayTextActive) {
                overlayTextActive = textCue;
                cmd("set", "sub-visibility", subtitleEnabled && !textCue ? "yes" : "no");
            }
            final String rendered = subtitleEnabled ? t : "";
            ui.post(() -> listener.onSubtitleText(rendered));
        }
    }

    /** 最近若干条 mpv 日志（供「播放诊断」展示，不含 URL 的 query）。 */
    private final java.util.ArrayDeque<String> recentLog = new java.util.ArrayDeque<>();

    void logMessage(String prefix, int level, String text) {
        if (text == null || text.isEmpty()) return;
        // 只留 warn 及以上，info 太多会刷屏
        if (level > 2) return;
        String line = (prefix == null ? "mpv" : prefix) + ": " + text.trim();
        if (line.length() > 300) line = line.substring(0, 300);
        synchronized (recentLog) {
            recentLog.addLast(line);
            while (recentLog.size() > 10) recentLog.removeFirst();
        }
    }

    /** 给播放诊断用：最近 10 条 mpv 告警。 */
    public String recentLog() {
        synchronized (recentLog) {
            if (recentLog.isEmpty()) return "";
            StringBuilder b = new StringBuilder();
            for (String line : recentLog) b.append(line).append('\n');
            return b.toString().trim();
        }
    }

    private int intProp(String p) {
        return (int) Math.min(Integer.MAX_VALUE, nonNegativeNumber(props.get(p)));
    }

    private void refreshTracks() {
        videoTracks.clear();
        audioTracks.clear();
        subTracks.clear();
        try {
            int n = intProp("track-list/count");
            if (n <= 0) {
                Integer i = null;
                try { i = mpv.getPropertyInt("track-list/count"); } catch (Throwable ignored) {}
                n = i == null ? 0 : i;
            }
            for (int i = 0; i < n; i++) {
                String type = strProp("track-list/" + i + "/type");
                Integer id = intOrNull("track-list/" + i + "/id");
                if (id == null) continue;
                String title = strProp("track-list/" + i + "/title");
                String lang = strProp("track-list/" + i + "/lang");
                Track t = new Track(id, title.isEmpty() ? lang : title, lang);
                if ("video".equals(type)) videoTracks.add(t);
                else if ("audio".equals(type)) audioTracks.add(t);
                else if ("sub".equals(type)) subTracks.add(t);
            }
        } catch (Throwable ignored) {}
        final int v = videoTracks.size(), a = audioTracks.size(), s = subTracks.size();
        ui.post(() -> listener.onTracks(v, a, s));
    }

    private String strProp(String p) {
        try {
            String v = mpv.getPropertyString(p);
            return v == null ? "" : v;
        } catch (Throwable t) {
            return "";
        }
    }

    private Integer intOrNull(String p) {
        try {
            return mpv.getPropertyInt(p);
        } catch (Throwable t) {
            return null;
        }
    }

    public List<String> audioTrackNames() {
        List<String> out = new ArrayList<>();
        for (Track t : audioTracks) out.add(t.name + (t.lang.isEmpty() ? "" : " [" + t.lang + "]"));
        return out;
    }

    public List<String> subtitleTrackNames() {
        List<String> out = new ArrayList<>();
        for (Track t : subTracks) out.add(t.name + (t.lang.isEmpty() ? "" : " [" + t.lang + "]"));
        return out;
    }
}
