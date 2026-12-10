package com.yamada.embypocket;

import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.os.Build;


import java.util.LinkedHashSet;

import java.util.Locale;

/**
 * What this device can actually decode, as far as audio goes.
 *
 * The bug this class exists for: PlaybackInfo used to claim ac3/eac3/dts/truehd
 * support unconditionally, so the server handed back the untouched MKV. ExoPlayer
 * ships no AC-3 family decoder and most phones have no vendor one, so the video
 * played and the audio track was silently dropped. mpv carries its own ffmpeg and
 * therefore had sound, which is exactly what the user saw.
 *
 * Two things are reported:
 *   directPlayCodecs() - what we may keep untouched (probed, not guessed)
 *   transcodeTarget()  - what we ask the server to produce when it must convert
 *
 * Detection is cached: MediaCodecList enumeration is a few ms but it is called
 * from a background resolve thread on every playback.
 */
final class AudioCaps {

    /** Codecs every Android device ships with a platform decoder for. */
    private static final String[] SOFT = {"aac", "mp3"};

    /**
     * Emby codec name -> MediaCodec MIME types that would prove support.
     * media3-decoder.jar in this build carries no bundled software decoders (flac/opus/vorbis
     * artifacts are absent), so these must be probed rather than assumed.
     */
    private static final String[][] PROBE = {
            {"ac3", "audio/ac3"},
            {"eac3", "audio/eac3"},
            {"dts", "audio/vnd.dts", "audio/vnd.dts.hd"},
            {"truehd", "audio/true-hd"},
            {"flac", "audio/flac"},
            {"opus", "audio/opus"},
            {"vorbis", "audio/vorbis"},
            {"pcm_s16le", "audio/raw"},
            {"pcm_s24le", "audio/raw"},
    };

    private static volatile String cachedDirect;
    private static volatile String cachedTarget;

    private AudioCaps() {
    }

    /** Comma separated Emby audio codec names safe to direct play on this device. */
    static String directPlayCodecs() {
        String v = cachedDirect;
        if (v != null) return v;
        synchronized (AudioCaps.class) {
            if (cachedDirect != null) return cachedDirect;
            LinkedHashSet<String> out = new LinkedHashSet<>();
            for (String c : SOFT) out.add(c);
            // The extension makes these direct-playable regardless of the vendor decoder list.
            if (ffmpegExtension()) {
                for (String c : new String[]{"ac3", "eac3", "dts", "dts-hd", "truehd", "mlp",
                        "flac", "opus", "vorbis", "alac"}) out.add(c);
            }
            for (String[] row : PROBE) {
                for (int i = 1; i < row.length; i++) {
                    if (hasDecoder(row[i])) {
                        out.add(row[0]);
                        break;
                    }
                }
            }
            StringBuilder sb = new StringBuilder();
            for (String c : out) {
                if (sb.length() > 0) sb.append(',');
                sb.append(c);
            }
            cachedDirect = sb.toString();
            return cachedDirect;
        }
    }

    /** Preferred transcode output: AAC, the one thing every Android device decodes. */
    static String transcodeTarget() {
        String v = cachedTarget;
        if (v != null) return v;
        cachedTarget = "aac";
        return cachedTarget;
    }

    /**
     * True when the app's ExoPlayer build carries the FFmpeg extension renderer.
     *
     * This is the difference between "the phone has a decoder" and "the app can decode it".
     * Since 2.33.0 the Exo kernel ships libffmpegJNI.so and appends FfmpegAudioRenderer after
     * the MediaCodec renderer, so AC-3 / E-AC-3 / DTS / TrueHD / MLP decode in software even
     * on phones with no vendor decoder at all.
     *
     * Every probe below is therefore the OR of two facts: a platform decoder exists, or the
     * extension can handle the codec itself. Without the OR the device profile lies about
     * what we can play, the server transcodes needlessly, and the player is pushed to mpv for
     * no reason - which is exactly what happened after the extension was added.
     */
    static boolean ffmpegExtension() {
        Boolean cached = ffmpegAvailable;
        if (cached != null) return cached;
        synchronized (AudioCaps.class) {
            if (ffmpegAvailable != null) return ffmpegAvailable;
            /*
             * No main-thread guard here, deliberately.
             *
             * System.loadLibrary of libffmpegJNI is a one-time mmap, and the honest answer
             * matters more than a single frame: defaultCore() runs during PlayerActivity
             * creation and needs to know whether ExoPlayer can actually decode, otherwise a
             * false negative silently pins the whole app to mpv again - the exact bug this
             * class is fixing. The load is cached by the classloader after the first call.
             */
            boolean ok = false;
            try {
                // FfmpegLibrary ships in this APK (media3-decoder-ffmpeg.jar), so call it
                // directly: reflection would only add a failure mode. isAvailable() loads
                // libffmpegJNI.so as a side effect, so a missing or ABI-mismatched .so
                // answers false here instead of throwing at the first playback.
                ok = androidx.media3.decoder.ffmpeg.FfmpegLibrary.isAvailable();
            } catch (Throwable ignored) {
                ok = false;   // library absent or failed to load: stay conservative
            }
            ffmpegAvailable = ok;
            return ok;
        }
    }

    private static volatile Boolean ffmpegAvailable;

    /** Codecs the FFmpeg extension decodes that MediaCodec usually cannot. */
    private static boolean extensionHandles(String embyCodec) {
        if (!ffmpegExtension()) return false;
        String c = embyCodec == null ? "" : embyCodec.trim().toLowerCase(Locale.US);
        switch (c) {
            case "ac3": case "eac3": case "dts": case "dts-hd": case "truehd": case "mlp":
            case "flac": case "opus": case "vorbis": case "alac": case "mp3": case "aac":
                return true;
            default:
                return c.startsWith("pcm_");
        }
    }

    private static volatile java.util.Set<String> cachedMimes;

    /** All audio MIME types this device can decode. Enumerated once. */
    private static java.util.Set<String> decodedMimes() {
        java.util.Set<String> v = cachedMimes;
        if (v != null) return v;
        synchronized (AudioCaps.class) {
            if (cachedMimes != null) return cachedMimes;
            java.util.HashSet<String> out = new java.util.HashSet<>();
            try {
                MediaCodecList list = new MediaCodecList(MediaCodecList.REGULAR_CODECS);
                for (MediaCodecInfo info : list.getCodecInfos()) {
                    if (info == null || info.isEncoder()) continue;
                    String[] types;
                    try {
                        types = info.getSupportedTypes();
                    } catch (Throwable t) {
                        continue;
                    }
                    if (types == null) continue;
                    for (String type : types) {
                        if (type != null) out.add(type.toLowerCase(Locale.US));
                    }
                }
            } catch (Throwable ignored) {
                // Enumeration is best effort; an unknown device keeps the software set only,
                // which makes the server transcode instead of sending silence.
            }
            cachedMimes = out;
            return cachedMimes;
        }
    }

    /** True when the device reports a hardware or vendor decoder for this MIME. */
    static boolean hasDecoder(String mime) {
        if (mime == null || mime.isEmpty()) return false;
        return decodedMimes().contains(mime.toLowerCase(Locale.US));
    }

    /** True when this Emby audio codec name can be decoded on this device. */
    static boolean decodable(String codec) {
        if (codec == null) return true;
        String c = codec.trim().toLowerCase(Locale.US);
        if (c.isEmpty()) return true; // unknown: trust the device profile we just sent
        if (extensionHandles(c)) return true;
        for (String name : directPlayCodecs().split(",")) if (name.equals(c)) return true;
        return false;
    }

    /**
     * False only when the source really carries audio and none of its audio tracks can be
     * decoded here. A video-only file, or a source the server returned without stream detail,
     * counts as playable - we never force a transcode on a guess.
     */
    static boolean sourceAudioPlayable(org.json.JSONObject source) {
        if (source == null) return true;
        org.json.JSONArray streams = source.optJSONArray("MediaStreams");
        if (streams == null) return true;
        boolean sawAudio = false;
        for (int i = 0; i < streams.length(); i++) {
            org.json.JSONObject stream = streams.optJSONObject(i);
            if (stream == null) continue;
            if (!"Audio".equals(stream.optString("Type", ""))) continue;
            sawAudio = true;
            if (decodable(stream.optString("Codec", ""))) return true;
        }
        return !sawAudio;
    }

    /** Diagnostics for the player OSD / logs. */
    static String summary() {
        StringBuilder sb = new StringBuilder();
        sb.append("sdk=").append(Build.VERSION.SDK_INT);
        sb.append(" direct=").append(directPlayCodecs());
        sb.append(" ac3=").append(hasDecoder("audio/ac3"));
        sb.append(" eac3=").append(hasDecoder("audio/eac3"));
        sb.append(" dts=").append(hasDecoder("audio/vnd.dts"));
        sb.append(" truehd=").append(hasDecoder("audio/true-hd"));
        return sb.toString();
    }
}
