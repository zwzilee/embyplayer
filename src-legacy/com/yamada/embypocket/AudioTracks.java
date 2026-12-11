package com.yamada.embypocket;

import org.json.JSONArray;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Audio track labels for the player menu.
 *
 * The server is the only honest source of a track name: Emby's DisplayTitle already
 * reads "English EAC3 5.1", which is exactly what every other client shows. So the
 * label is taken from the server whenever it exists and is only synthesised from
 * language/codec/layout when a source omits it. Nothing here guesses at a track the
 * file does not actually carry.
 *
 * The remembered key is language+codec+layout+title, never the ordinal. Ordinals are
 * per-file and shift between episodes when a release carries a commentary track, so
 * pinning "track 2" would silently pick the wrong language on the next episode.
 */
public final class AudioTracks {
    private AudioTracks() {}

    /** One audio stream of the item being played. */
    public static final class Track {
        /** 0-based position among audio streams; what the backends' selectAudioTrack takes. */
        public final int ordinal;
        /** MediaStream.Index inside the container, kept for the info panel. */
        public final int streamIndex;
        public final String label;
        /** Stable identity used by the remember switch. */
        public final String key;
        public final boolean isDefault;
        /** Container codec, e.g. eac3 / ac3 / aac. Drives the decoder check before a switch. */
        public final String codec;

        Track(int ordinal, int streamIndex, String label, String key, boolean isDefault, String codec) {
            this.ordinal = ordinal;
            this.streamIndex = streamIndex;
            this.label = label;
            this.key = key;
            this.isDefault = isDefault;
            this.codec = codec == null ? "" : codec;
        }
    }

    /** Audio streams of the first media source, in container order. */
    public static List<Track> parse(JSONObject detail) {
        return parse(detail, null);
    }

    /** Parses the streams of the given media source, or of the first one when unknown. */
    public static List<Track> parse(JSONObject detail, String sourceId) {
        List<Track> out = new ArrayList<>();
        if (detail == null) return out;
        JSONObject source = pickSource(detail, sourceId);
        if (source == null) return out;
        JSONArray streams = source.optJSONArray("MediaStreams");
        if (streams == null) return out;
        for (int i = 0; i < streams.length(); i++) {
            JSONObject s = streams.optJSONObject(i);
            if (s == null || !"Audio".equalsIgnoreCase(trim(s.optString("Type", "")))) continue;
            String lang = trim(s.optString("Language", ""));
            String codec = trim(s.optString("Codec", ""));
            String layout = trim(s.optString("ChannelLayout", ""));
            String title = trim(s.optString("Title", ""));
            String label = label(trim(s.optString("DisplayTitle", "")), lang, codec, layout,
                    title, s.optInt("Channels", 0));
            out.add(new Track(out.size(), s.optInt("Index", -1), label,
                    key(lang, codec, layout, title), s.optBoolean("IsDefault", false), codec));
        }
        unique(out);
        return out;
    }

    /**
     * The source the player actually opened. An item can carry several versions and each
     * has its own stream list, so reading the first one would name the wrong tracks.
     */
    static JSONObject pickSource(JSONObject detail, String sourceId) {
        JSONArray sources = detail.optJSONArray("MediaSources");
        if (sources == null || sources.length() == 0) return null;
        if (sourceId != null && !sourceId.isEmpty()) {
            for (int i = 0; i < sources.length(); i++) {
                JSONObject s = sources.optJSONObject(i);
                if (s == null) continue;
                if (sourceId.equals(trim(s.optString("Id", "")))) return s;
            }
        }
        return sources.optJSONObject(0);
    }

    /**
     * Server DisplayTitle with the "(默认)"/"(Default)" suffix removed, because the menu
     * already marks the selected row. Falls back to a synthesised name when missing.
     */
    public static String label(String displayTitle, String lang, String codec, String layout,
                               String title, int channels) {
        String text = stripDefaultSuffix(displayTitle);
        if (!text.isEmpty()) return text;
        String synth = synthesised(lang, codec, layout, channels);
        if (!synth.isEmpty()) return synth;
        return title.isEmpty() ? "音轨" : title;
    }

    /** "Chinese EAC3 5.1" style name, used only when the server sent no DisplayTitle. */
    public static String synthesised(String lang, String codec, String layout, int channels) {
        StringBuilder b = new StringBuilder();
        String name = languageName(lang);
        if (!name.isEmpty()) b.append(name);
        if (!codec.isEmpty()) {
            if (b.length() > 0) b.append(' ');
            b.append(codec.toUpperCase(Locale.US));
        }
        String shape = layout.isEmpty() ? channelShape(channels) : layout;
        if (!shape.isEmpty()) {
            if (b.length() > 0) b.append(' ');
            b.append(shape);
        }
        return b.toString();
    }

    public static boolean isDefaultSuffix(String text) {
        if (text == null) return false;
        String s = text.trim().toLowerCase(Locale.US);
        return s.endsWith("(默认)") || s.endsWith("(default)");
    }

    public static String stripDefaultSuffix(String text) {
        String value = trim(text);
        while (isDefaultSuffix(value)) {
            int cut = value.lastIndexOf('(');
            if (cut <= 0) break;
            value = value.substring(0, cut).trim();
        }
        return value;
    }

    /** Identity for the remember switch: language first, then the physical track shape. */
    public static String key(String lang, String codec, String layout, String title) {
        return normalizeLang(lang).toLowerCase(Locale.US) + '|' + trim(codec).toLowerCase(Locale.US)
                + '|' + trim(layout).toLowerCase(Locale.US) + '|' + trim(title).toLowerCase(Locale.US);
    }

    /**
     * Ordinal of the remembered track, or -1 when this item has nothing comparable.
     *
     * Three passes, tightest first: the exact track, then same language+codec, then the
     * same language with any codec. A comment track or a remux that changes 5.1 to 7.1
     * still lands on the right language instead of dropping back to the file default.
     */
    public static int match(List<Track> tracks, String rememberedKey) {
        if (tracks == null || tracks.isEmpty()) return -1;
        if (rememberedKey == null || rememberedKey.isEmpty()) return -1;
        if (!isKey(rememberedKey)) return -1;
        for (int i = 0; i < tracks.size(); i++) {
            if (rememberedKey.equals(tracks.get(i).key)) return tracks.get(i).ordinal;
        }
        String wantLang = slot(rememberedKey, 0);
        String wantCodec = slot(rememberedKey, 1);
        if (wantLang.isEmpty()) return -1;
        for (int i = 0; i < tracks.size(); i++) {
            String have = tracks.get(i).key;
            if (!isKey(have)) continue;
            if (slot(have, 0).equals(wantLang) && slot(have, 1).equals(wantCodec)) return tracks.get(i).ordinal;
        }
        for (int i = 0; i < tracks.size(); i++) {
            String have = tracks.get(i).key;
            if (!isKey(have)) continue;
            if (slot(have, 0).equals(wantLang)) return tracks.get(i).ordinal;
        }
        return -1;
    }

    /** A key is exactly the four slots written by {@link #key}; anything else is ignored. */
    public static boolean isKey(String key) {
        return key != null && key.split("\\|", -1).length == 4;
    }

    /** One slot of a key, or "" when absent so comparisons never throw. */
    public static String slot(String key, int index) {
        if (key == null) return "";
        String[] f = key.split("\\|", -1);
        return index >= 0 && index < f.length ? f[index] : "";
    }

    public static String languageName(String lang) {
        String code = normalizeLang(lang).toLowerCase(Locale.US);
        if (code.isEmpty()) return "";
        // Emby emits ISO 639-2/B three-letter codes; a few servers send 639-1 instead.
        if (code.length() == 3) {
            String mapped = THREE.get(code);
            if (mapped != null) return mapped;
        } else {
            String mapped = TWO.get(code);
            if (mapped != null) return mapped;
        }
        return code.toUpperCase(Locale.US);
    }

    /** "chi"/"zho"/"zh" are all Chinese; the server mixes them across scrapers. */
    public static String normalizeLang(String lang) {
        String code = trim(lang).toLowerCase(Locale.US);
        if (code.startsWith("chi") || code.startsWith("zho") || "zh".equals(code)) return "chi";
        if (code.startsWith("eng") || "en".equals(code)) return "eng";
        return code;
    }

    public static String channelShape(int channels) {
        switch (channels) {
            case 1: return "1.0";
            case 2: return "stereo";
            case 3: return "2.1";
            case 6: return "5.1";
            case 7: return "6.1";
            case 8: return "7.1";
            default: return channels > 0 ? channels + "ch" : "";
        }
    }

    /** Two tracks that read identically get their own Title or ordinal appended. */
    private static void unique(List<Track> tracks) {
        for (int i = 0; i < tracks.size(); i++) {
            Track t = tracks.get(i);
            for (int j = 0; j < i; j++) {
                if (!tracks.get(j).label.equals(t.label)) continue;
                tracks.set(i, new Track(t.ordinal, t.streamIndex, numbered(t.label, i + 1), t.key,
                        t.isDefault, t.codec));
                break;
            }
        }
    }

    /**
     * True when ExoPlayer can be expected to decode this track on this device.
     *
     * Exo ships no AC-3 family decoder and most phones have no vendor one, so handing it a
     * track switch to eac3/ac3 throws a decoder-init failure that kills the whole playback.
     * The caller uses this to keep such a switch on mpv instead.
     */
    public static boolean decodableByExo(String codec) {
        String c = trim(codec).toLowerCase(Locale.US);
        if (c.isEmpty()) return true;
        if ("aac".equals(c) || "mp3".equals(c)) return true;
        /*
         * The FFmpeg extension renderer changes the answer for the whole AC-3 family.
         *
         * This predicate used to mean "MediaCodec has a decoder", which is why switching to an
         * AC-3 track was refused and the session was torn down into mpv. Now that ExoPlayer
         * carries FfmpegAudioRenderer as a fallback, the correct question is "can the Exo
         * kernel decode this at all" - and for these codecs the answer is yes even on phones
         * with no vendor decoder.
         */
        if (AudioCaps.ffmpegExtension()) {
            switch (c) {
                case "ac3": case "eac3": case "dts": case "dts-hd":
                case "truehd": case "mlp": case "flac": case "opus":
                case "vorbis": case "alac":
                    return true;
                default:
                    if (c.startsWith("pcm_")) return true;
            }
        }
        if ("ac3".equals(c)) return AudioCaps.hasDecoder("audio/ac3");
        if ("eac3".equals(c)) return AudioCaps.hasDecoder("audio/eac3");
        if ("dts".equals(c) || "dts-hd".equals(c) || "truehd".equals(c)) {
            return AudioCaps.hasDecoder("audio/vnd.dts") || AudioCaps.hasDecoder("audio/vnd.dts.hd")
                    || AudioCaps.hasDecoder("audio/true-hd");
        }
        if ("flac".equals(c)) return AudioCaps.hasDecoder("audio/flac");
        if ("opus".equals(c)) return AudioCaps.hasDecoder("audio/opus");
        if ("vorbis".equals(c)) return AudioCaps.hasDecoder("audio/vorbis");
        if (c.startsWith("pcm_")) return true;
        // Unknown codec: do not block the switch, Exo may still handle it.
        return true;
    }

    private static String numbered(String label, int ordinal) {
        return label + " · " + ordinal;
    }

    private static final java.util.Map<String, String> THREE = new java.util.HashMap<>();
    private static final java.util.Map<String, String> TWO = new java.util.HashMap<>();

    static {
        THREE.put("chi", "Chinese"); THREE.put("zho", "Chinese"); THREE.put("cmn", "Chinese");
        THREE.put("eng", "English"); THREE.put("jpn", "Japanese"); THREE.put("kor", "Korean");
        THREE.put("fre", "French"); THREE.put("fra", "French"); THREE.put("ger", "German");
        THREE.put("deu", "German"); THREE.put("spa", "Spanish"); THREE.put("ita", "Italian");
        THREE.put("rus", "Russian"); THREE.put("por", "Portuguese"); THREE.put("tha", "Thai");
        THREE.put("vie", "Vietnamese"); THREE.put("ara", "Arabic"); THREE.put("hin", "Hindi");
        THREE.put("may", "Malay"); THREE.put("msa", "Malay"); THREE.put("ind", "Indonesian");
        THREE.put("dut", "Dutch"); THREE.put("nld", "Dutch"); THREE.put("swe", "Swedish");
        THREE.put("nor", "Norwegian"); THREE.put("dan", "Danish"); THREE.put("fin", "Finnish");
        THREE.put("pol", "Polish"); THREE.put("tur", "Turkish"); THREE.put("gre", "Greek");
        THREE.put("ell", "Greek"); THREE.put("heb", "Hebrew"); THREE.put("cze", "Czech");
        THREE.put("ces", "Czech"); THREE.put("hun", "Hungarian"); THREE.put("rum", "Romanian");
        THREE.put("ron", "Romanian"); THREE.put("ukr", "Ukrainian"); THREE.put("tam", "Tamil");
        THREE.put("tel", "Telugu"); THREE.put("und", "");

        TWO.put("zh", "Chinese"); TWO.put("en", "English"); TWO.put("ja", "Japanese");
        TWO.put("ko", "Korean"); TWO.put("fr", "French"); TWO.put("de", "German");
        TWO.put("es", "Spanish"); TWO.put("it", "Italian"); TWO.put("ru", "Russian");
        TWO.put("pt", "Portuguese"); TWO.put("th", "Thai"); TWO.put("vi", "Vietnamese");
        TWO.put("ar", "Arabic"); TWO.put("hi", "Hindi"); TWO.put("ms", "Malay");
        TWO.put("id", "Indonesian"); TWO.put("nl", "Dutch"); TWO.put("sv", "Swedish");
        TWO.put("da", "Danish"); TWO.put("fi", "Finnish"); TWO.put("pl", "Polish");
        TWO.put("tr", "Turkish"); TWO.put("el", "Greek"); TWO.put("he", "Hebrew");
        TWO.put("cs", "Czech"); TWO.put("hu", "Hungarian"); TWO.put("ro", "Romanian");
        TWO.put("uk", "Ukrainian"); TWO.put("no", "Norwegian");
    }

    static String trim(String value) {
        return value == null ? "" : value.trim();
    }
}
