package com.yamada.embypocket;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Subtitle streams of one media source, in the order the players index them.
 *
 * Emby's DisplayTitle is not good enough for subtitles: a season pack can carry thirty
 * Chinese tracks and the server labels every one of them "Chinese Simplified (PGSSUB)".
 * The only thing telling 国配特效 from 简英带解说 is Title, so the label here is built
 * from language + Title + forced/external flags, falling back to the server title.
 *
 * ordinal is the position among subtitle streams only, which is exactly the index
 * ExoBackend.selectSubtitle and MpvBackend.selectSubtitle expect.
 */
public final class Subtitles {

    public static final class Track {
        public final int ordinal;
        public final String label;
        public final String key;
        public final boolean isDefault;
        public final boolean isForced;
        public final boolean isExternal;

        Track(int ordinal, String label, String key, boolean isDefault, boolean isForced, boolean isExternal) {
            this.ordinal = ordinal;
            this.label = label;
            this.key = key;
            this.isDefault = isDefault;
            this.isForced = isForced;
            this.isExternal = isExternal;
        }
    }

    private Subtitles() {}

    public static List<Track> parse(JSONObject detail) {
        return parse(detail, null);
    }

    /** Parses the subtitles of the media source the player opened, or of the first one. */
    public static List<Track> parse(JSONObject detail, String sourceId) {
        List<Track> out = new ArrayList<>();
        if (detail == null) return out;
        JSONObject source = AudioTracks.pickSource(detail, sourceId);
        if (source == null) return out;
        JSONArray streams = source.optJSONArray("MediaStreams");
        if (streams == null) return out;
        int seen = 0;
        for (int i = 0; i < streams.length(); i++) {
            JSONObject st = streams.optJSONObject(i);
            if (st == null) continue;
            if (!"Subtitle".equals(AudioTracks.trim(st.optString("Type", "")))) continue;
            String language = AudioTracks.trim(st.optString("Language", ""));
            String title = AudioTracks.trim(st.optString("Title", ""));
            String codec = AudioTracks.trim(st.optString("Codec", ""));
            boolean forced = st.optBoolean("IsForced", false);
            boolean external = st.optBoolean("IsExternal", false);
            String label = label(st, language, title, codec, forced, external);
            out.add(new Track(seen, label, key(language, title, codec), st.optBoolean("IsDefault", false), forced, external));
            seen++;
        }
        unique(out);
        return out;
    }

    /**
     * Human name for one subtitle track.
     *
     * Order matters: the track's own Title is the only field that separates the twenty
     * Chinese tracks of a remux, so it wins over everything else. Real servers ship titles
     * like "Chs/SUP 简体中文" or "TX-CHS[GP-GY]", so the raw text is normalised first:
     * the container tag is dropped and the language codes are spelt out. Language only
     * leads when the name itself says nothing about it.
     */
    static String label(JSONObject st, String language, String title, String codec, boolean forced, boolean external) {
        List<String> parts = new ArrayList<>();
        // Chinese names inside the subtitle menu, so "Eng/SUP" and a nameless stream
        // do not end up as "英文" and "English" side by side in the same list.
        String lang = zhLanguage(language);
        String name = cleanTitle(title);
        if (!name.isEmpty()) {
            // "简体中文" already names the language; "Chinese · 简体中文" is just noise.
            if (!lang.isEmpty() && !hasCjk(name)
                    && !name.toLowerCase(Locale.ROOT).startsWith(lang.toLowerCase(Locale.ROOT))) {
                parts.add(lang);
            }
            parts.add(name);
        } else if (!lang.isEmpty()) {
            parts.add(lang);
        } else {
            String server = stripFormat(AudioTracks.trim(st.optString("DisplayTitle", "")));
            if (!server.isEmpty()) parts.add(server);
        }
        if (forced) parts.add("强制");
        if (external) parts.add("外挂");
        if (parts.isEmpty()) {
            String fmt = AudioTracks.trim(st.optString("Codec", codec));
            parts.add(fmt.isEmpty() ? "字幕" : fmt.toUpperCase(Locale.ROOT));
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < parts.size(); i++) {
            if (i > 0) sb.append(" · ");
            sb.append(parts.get(i));
        }
        return sb.toString();
    }

    /**
     * Turns whatever the server put in Title into something a person can read.
     *
     * "Chs/SUP 简体中文" -> "简体中文"   (the "Chs/SUP " prefix is the container, not a name)
     * "Eng/SUP"         -> ""          (nothing but the container, so fall back to language)
     * "CHS[TW]"         -> "简体（台湾）"
     * "TX-CHS/ENG"      -> "腾讯简英双语"
     * Anything unrecognised is returned untouched rather than guessed at.
     */
    static String cleanTitle(String title) {
        if (title == null) return "";
        String v = title.trim();
        if (v.isEmpty()) return "";
        // A leading "Chs/SUP " style tag is format noise; keep only what follows it.
        int sp = v.indexOf(' ');
        if (sp > 0) {
            String head = v.substring(0, sp);
            if (head.indexOf('/') > 0 && isCodeTag(head)) {
                v = v.substring(sp + 1).trim();
                if (v.isEmpty()) return "";
            }
        }
        return expand(v);
    }

    /** "Chs/SUP", "Eng/SUP", "Cht/SUP" — a container tag with no name in it. */
    private static boolean isCodeTag(String token) {
        String[] p = token.split("/", -1);
        if (p.length != 2) return false;
        for (String s : p) {
            if (s.isEmpty() || s.length() > 6) return false;
            for (int i = 0; i < s.length(); i++) {
                char ch = s.charAt(i);
                if (!Character.isLetterOrDigit(ch)) return false;
            }
        }
        return true;
    }

    /** Spells out the compact language codes used inside Title. */
    static String expand(String value) {
        String s = value == null ? "" : value.trim();
        if (s.isEmpty()) return "";
        // Only touch strings that are made of code characters; a real name passes through.
        if (!s.matches("[A-Za-z0-9\\-\\[\\]/_ ]+")) return s;

        String source = "";
        if (s.length() > 3 && s.substring(0, 3).equalsIgnoreCase("TX-")) {
            source = "腾讯";
            s = s.substring(3);
        }
        String variant = "";
        int open = s.indexOf('[');
        if (open >= 0) {
            int close = s.indexOf(']', open);
            if (close > open) {
                variant = variantName(s.substring(open + 1, close));
                s = (s.substring(0, open) + s.substring(close + 1)).trim();
            }
        }
        String core = "";
        int slash = s.indexOf('/');
        if (slash > 0) {
            String head = languageCode(s.substring(0, slash));
            String tailRaw = s.substring(slash + 1);
            String tail = languageCode(tailRaw);
            if (!head.isEmpty() && !tail.isEmpty()) {
                core = bilingual(head, tail);
            } else if (!head.isEmpty()) {
                core = head;
                // "CHS/GP-GY" is a dub, not a second language: the tail names the variant.
                if (variant.isEmpty()) variant = variantName(tailRaw);
            } else if (!tail.isEmpty()) {
                core = tail;
            }
        } else {
            core = languageCode(s);
        }
        if (core.isEmpty() && variant.isEmpty() && source.isEmpty()) return value.trim();
        StringBuilder sb = new StringBuilder();
        sb.append(source).append(core);
        if (!variant.isEmpty()) sb.append("（").append(variant).append("）");
        return sb.toString();
    }

    /** "chi"/"chs" family to the short Chinese form used inside a track name. */
    private static String languageCode(String code) {
        String c = code == null ? "" : code.trim().toUpperCase(Locale.ROOT);
        if (c.isEmpty()) return "";
        if (c.equals("CHS") || c.equals("SC") || c.equals("GB") || c.equals("HANS")) return "简体";
        if (c.equals("CHT") || c.equals("TC") || c.equals("BIG5") || c.equals("HANT")) return "繁体";
        if (c.equals("ENG") || c.equals("EN")) return "英文";
        if (c.equals("CHI") || c.equals("ZHO") || c.equals("CN")) return "中文";
        if (c.equals("JPN") || c.equals("JP")) return "日文";
        if (c.equals("KOR") || c.equals("KR")) return "韩文";
        if (c.equals("SUP")) return "";
        return "";
    }

    /** "简体" + "英文" -> "简英双语", which is how releases actually name these. */
    private static String bilingual(String base, String extra) {
        boolean zh = base.endsWith("体") || base.equals("中文");
        if (zh && extra.startsWith("英")) {
            return (base.equals("繁体") ? "繁" : "简") + "英双语";
        }
        if (zh && !extra.isEmpty()) return base + extra + "双语";
        if (base.isEmpty()) return extra + "双语";
        return base + extra;
    }

    private static String variantName(String code) {
        String c = code == null ? "" : code.trim().toUpperCase(Locale.ROOT);
        // A container name sitting after the slash ("Eng/SUP") is not a variant, it is
        // the format, and the format is already shown by the codec when it matters.
        if (c.equals("SUP") || c.equals("SRT") || c.equals("ASS") || c.equals("SSA")
                || c.equals("PGS") || c.equals("VOBSUB") || c.equals("SUB") || c.equals("IDX")) return "";
        if (c.equals("TW")) return "台湾";
        if (c.equals("HK")) return "香港";
        if (c.equals("CN")) return "大陆";
        if (c.equals("GP-GY") || c.equals("GP")) return "国配";
        if (c.equals("GY")) return "国语";
        return c;
    }

    /** The Chinese form of a stream language, used inside the subtitle menu. */
    static String zhLanguage(String language) {
        String l = AudioTracks.trim(language).toLowerCase(Locale.ROOT);
        if (l.isEmpty()) return "";
        if (l.startsWith("zh") || l.equals("chi") || l.equals("zho") || l.equals("cn")) return "中文";
        if (l.startsWith("en") || l.equals("eng")) return "英文";
        if (l.startsWith("ja") || l.equals("jpn")) return "日文";
        if (l.startsWith("ko") || l.equals("kor")) return "韩文";
        if (l.startsWith("fr") || l.equals("fre") || l.equals("fra")) return "法文";
        if (l.startsWith("de") || l.equals("ger") || l.equals("deu")) return "德文";
        if (l.startsWith("es") || l.equals("spa")) return "西班牙文";
        if (l.startsWith("ru") || l.equals("rus")) return "俄文";
        if (l.startsWith("th") || l.equals("tha")) return "泰文";
        if (l.startsWith("vi") || l.equals("vie")) return "越南文";
        if (l.startsWith("pt") || l.equals("por")) return "葡萄牙文";
        if (l.startsWith("it") || l.equals("ita")) return "意大利文";
        if (l.startsWith("ar") || l.equals("ara")) return "阿拉伯文";
        // Unknown language: keep the server's tag rather than pretending to know it.
        return AudioTracks.languageName(language);
    }

    private static boolean hasCjk(String s) {        for (int i = 0; i < s.length(); i++) {
            if (s.charAt(i) >= 0x4E00 && s.charAt(i) <= 0x9FFF) return true;
        }
        return false;
    }

    /** Drops a trailing "(PGSSUB)" so the label is not half codec noise. */
    static String stripFormat(String value) {
        if (value == null) return "";
        String v = value.trim();
        int open = v.lastIndexOf('(');
        if (open > 0 && v.endsWith(")")) {
            String inner = v.substring(open + 1, v.length() - 1).trim().toUpperCase(Locale.ROOT);
            if (!inner.isEmpty() && inner.equals(inner.replace(" ", "")) && inner.matches("[A-Z0-9\\-]+")) {
                return v.substring(0, open).trim();
            }
        }
        return v;
    }

    /**
     * Identity of a track across episodes. Title text is unusual enough to separate the
     * variants, and it survives a remux that changes the codec or the stream order.
     */
    public static String key(String language, String title, String codec) {
        String lang = AudioTracks.trim(language).toLowerCase(Locale.ROOT);
        String name = AudioTracks.trim(title).toLowerCase(Locale.ROOT);
        String fmt = AudioTracks.trim(codec).toLowerCase(Locale.ROOT);
        // A stream with all three fields blank would produce "||", which is the
        // "关闭字幕" sentinel. Give it an explicit language so the two never collide.
        if (lang.isEmpty() && name.isEmpty() && fmt.isEmpty()) lang = "und";
        return lang + "|" + name + "|" + fmt;
    }

    /**
     * Ordinal of the remembered subtitle, or -1 when this item has nothing comparable.
     *
     * Tightest first: exact track, then same language+title with a different container,
     * then same language. "关闭" is stored as an empty key by the caller, so it never
     * reaches here.
     */
    public static int match(List<Track> tracks, String rememberedKey) {
        if (tracks == null || tracks.isEmpty()) return -1;
        if (rememberedKey == null || rememberedKey.isEmpty()) return -1;
        if (!isKey(rememberedKey)) return -1;
        for (int i = 0; i < tracks.size(); i++) {
            if (rememberedKey.equals(tracks.get(i).key)) return tracks.get(i).ordinal;
        }
        String wantLang = AudioTracks.trim(slot(rememberedKey, 0));
        String wantTitle = AudioTracks.trim(slot(rememberedKey, 1));
        if (wantLang.isEmpty()) return -1;
        if (!wantTitle.isEmpty()) {
            for (int i = 0; i < tracks.size(); i++) {
                String have = tracks.get(i).key;
                if (!isKey(have)) continue;
                if (slot(have, 0).equals(wantLang) && slot(have, 1).equals(wantTitle)) return tracks.get(i).ordinal;
            }
        }
        for (int i = 0; i < tracks.size(); i++) {
            String have = tracks.get(i).key;
            if (!isKey(have)) continue;
            if (slot(have, 0).equals(wantLang)) return tracks.get(i).ordinal;
        }
        return -1;
    }

    public static boolean isKey(String key) {
        return key != null && key.split("\\|", -1).length == 3;
    }

    public static String slot(String key, int index) {
        if (key == null) return "";
        String[] f = key.split("\\|", -1);
        return index >= 0 && index < f.length ? f[index] : "";
    }

    /** Identical labels are indistinguishable in a menu, so mark the repeats. */
    private static void unique(List<Track> tracks) {
        List<String> seen = new ArrayList<>();
        for (int i = 0; i < tracks.size(); i++) {
            Track t = tracks.get(i);
            String base = t.label;
            String use = base;
            int n = 2;
            while (seen.contains(use)) use = base + " (" + (n++) + ")";
            seen.add(use);
            if (!use.equals(base)) {
                tracks.set(i, new Track(t.ordinal, use, t.key, t.isDefault, t.isForced, t.isExternal));
            }
        }
    }
}
