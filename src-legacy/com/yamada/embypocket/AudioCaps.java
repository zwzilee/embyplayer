package com.yamada.embypocket;

import android.media.MediaCodec;
import android.os.Build;

import org.json.JSONObject;

/**
 * Legacy (API 14) replacement for the media3-backed capability probe.
 *
 * The 4.x build ships no software decoder extension and no media3, so the only
 * thing we can ask is whether the platform itself has a decoder for a MIME type.
 * MediaCodec only arrived in API 16, so below that we answer conservatively:
 * only the two codecs every 4.0 device is guaranteed to decode.
 */
final class AudioCaps {

    private AudioCaps() {
    }

    /** Codecs the server may send without transcoding when it plays video. */
    static String directPlayCodecs() {
        return "h264,aac,mp3";
    }

    /** Target codecs for a transcode. */
    static String transcodeTarget() {
        return "h264,aac";
    }

    static boolean ffmpegExtension() {
        return false;
    }

    static boolean hasDecoder(String mime) {
        if (mime == null || mime.isEmpty()) return false;
        if (Build.VERSION.SDK_INT < 16) {
            return "audio/mp4a-latm".equals(mime) || "audio/mpeg".equals(mime);
        }
        MediaCodec codec = null;
        try {
            codec = MediaCodec.createDecoderByType(mime);
            return true;
        } catch (Throwable t) {
            return false;
        } finally {
            if (codec != null) {
                try {
                    codec.release();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    static boolean decodable(String codec) {
        if (codec == null || codec.isEmpty()) return false;
        String mime = mimeOf(codec.toLowerCase(java.util.Locale.US));
        return mime != null && hasDecoder(mime);
    }

    static boolean sourceAudioPlayable(JSONObject source) {
        if (source == null) return true;
        String codec = source.optString("Codec", "");
        if (codec.isEmpty()) return true;
        return decodable(codec);
    }

    static String summary() {
        return "系统解码（无扩展解码器）";
    }

    private static String mimeOf(String c) {
        if (c.startsWith("aac")) return "audio/mp4a-latm";
        if ("mp3".equals(c)) return "audio/mpeg";
        if ("ac3".equals(c)) return "audio/ac3";
        if ("eac3".equals(c)) return "audio/eac3";
        if ("flac".equals(c)) return "audio/flac";
        if ("opus".equals(c)) return "audio/opus";
        if ("vorbis".equals(c)) return "audio/vorbis";
        if (c.startsWith("dts")) return "audio/vnd.dts";
        if ("truehd".equals(c)) return "audio/true-hd";
        if (c.startsWith("pcm")) return "audio/raw";
        return null;
    }
}
