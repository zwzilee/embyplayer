package com.yamada.embypocket;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Locale;
import org.json.JSONArray;
import org.json.JSONObject;

/** Facts and stable ordering for a single MediaSources entry, independent of UI and server. */
final class DetailResourceQuality {
    private DetailResourceQuality() {}

    enum Sort {
        ORIGINAL("", "默认顺序", "默认"),
        RES_HIGH("画质", "画质从高到低", "高画质"),
        RES_LOW("画质", "画质从低到高", "低画质"),
        RES_4K("画质", "4K 优先", "4K"),
        RES_1080("画质", "1080p 优先", "1080p"),
        RES_720("画质", "720p 优先", "720p"),
        HDR_FIRST("SDR / HDR", "HDR 优先", "HDR"),
        SDR_FIRST("SDR / HDR", "SDR 优先", "SDR"),
        BIT_HIGH("比特率", "比特率从高到低", "高比特率"),
        BIT_LOW("比特率", "比特率从低到高", "低比特率"),
        FPS_HIGH("帧率", "帧率从高到低", "高帧率"),
        FPS_LOW("帧率", "帧率从低到高", "低帧率"),
        SUB_FIRST("字幕", "有字幕优先", "有字幕"),
        SUB_MANY("字幕", "字幕数量从多到少", "字幕最多");

        final String group, label, shortLabel;

        Sort(String group, String label, String shortLabel) {
            this.group = group;
            this.label = label;
            this.shortLabel = shortLabel;
        }
    }

    static int compare(JSONObject a, JSONObject b, Sort sort) {
        if (a == b || sort == null || sort == Sort.ORIGINAL) return 0;
        if (sort == Sort.SUB_FIRST || sort == Sort.SUB_MANY) {
            int x = subtitles(a), y = subtitles(b);
            if (sort == Sort.SUB_FIRST) {
                x = Integer.compare(x, 0);
                y = Integer.compare(y, 0);
            }
            return Integer.compare(y, x);
        }
        JSONObject va = video(a), vb = video(b);
        switch (sort) {
            case RES_HIGH: case RES_LOW: case RES_4K: case RES_1080: case RES_720:
                Resolution x = new Resolution(a, va), y = new Resolution(b, vb);
                if (sort == Sort.RES_4K || sort == Sort.RES_1080 || sort == Sort.RES_720) {
                    int bucket = sort == Sort.RES_4K ? 2160 : sort == Sort.RES_1080 ? 1080 : 720;
                    int preferred = Boolean.compare(y.bucket() == bucket, x.bucket() == bucket);
                    if (preferred != 0) return preferred;
                }
                return ordered(x.pixels(), y.pixels(), sort != Sort.RES_LOW);
            case HDR_FIRST: case SDR_FIRST:
                boolean hdr = sort == Sort.HDR_FIRST;
                return Integer.compare(range(b, vb).rank(hdr), range(a, va).rank(hdr));
            case BIT_HIGH: case BIT_LOW:
                return ordered(bitrate(a, va), bitrate(b, vb), sort == Sort.BIT_HIGH);
            case FPS_HIGH: case FPS_LOW:
                double fa = frameRate(a, va), fb = frameRate(b, vb);
                return sort == Sort.FPS_HIGH || fa < 0 || fb < 0
                        ? Double.compare(fb, fa) : Double.compare(fa, fb);
            default:
                return 0;
        }
    }

    static String facts(JSONObject source) {
        JSONObject activeVideo = video(source);
        StringBuilder result = new StringBuilder();
        add(result, new Resolution(source, activeVideo).label());
        add(result, range(source, activeVideo).label);
        long bits = bitRateField(source);
        if (bits >= 0) add(result, bitRateLabel(bits));
        else if ((bits = bitRateField(activeVideo)) >= 0) add(result, "视频 " + bitRateLabel(bits));
        double fps = frameRate(source, activeVideo);
        if (fps >= 0) {
            BigDecimal actual = BigDecimal.valueOf(fps);
            BigDecimal display = actual.setScale(3, RoundingMode.HALF_UP).stripTrailingZeros();
            add(result, (display.signum() == 0 ? actual.toString() : display.toPlainString()) + " fps");
        }
        long bytes = whole(source, "Size", 1, Long.MAX_VALUE);
        if (bytes >= 0) add(result, sizeLabel(bytes));
        int count = subtitles(source);
        if (count >= 0) add(result, count + " 条字幕");
        return result.toString();
    }

    private static final class Resolution {
        final long width, height;

        Resolution(JSONObject source, JSONObject video) {
            long w = whole(video, "Width", 1, 65535), h = whole(video, "Height", 1, 65535);
            long sw = whole(source, "Width", 1, 65535), sh = whole(source, "Height", 1, 65535);
            // A source can fill in a missing axis, but don't mix conflicting resolutions.
            if ((w < 0 || sw < 0 || w == sw) && (h < 0 || sh < 0 || h == sh)) {
                if (w < 0) w = sw;
                if (h < 0) h = sh;
            }
            width = w;
            height = h;
        }

        int bucket() {
            if (height == 4320 || width == 7680 || width == 8192) return 4320;
            // UHD/DCI crops may retain the full width, or lose a few border pixels too.
            if ((height >= 2144 && height <= 2160) || (width >= 3824 && width <= 4096)) return 2160;
            if (height == 1440 || (width == 2560 && height < 0)) return 1440;
            if (height == 1080 || (width == 1920 && height < 1080)) return 1080;
            if (height == 720 || (width == 1280 && height < 720)) return 720;
            return 0;
        }

        long pixels() {
            // Exact area when available, scaled by 144. For a lone axis, use its
            // 16:9-equivalent area for sorting only; don't display an inferred axis.
            if (width >= 0 && height >= 0) return width * height * 144;
            if (width >= 0) return width * width * 81;
            if (height >= 0) return height * height * 256;
            return -1;
        }

        String label() {
            if (width < 0 && height < 0) return "";
            String dimensions = width < 0 ? height + " px 高" : height < 0 ? width + " px 宽" : width + "×" + height;
            int tier = bucket();
            if (tier == 0) return dimensions;
            String name = tier == 4320 ? "8K" : tier == 2160 ? "4K" : tier + "p";
            return name + " (" + dimensions + ")";
        }
    }

    private enum Range {
        UNKNOWN(""), SDR("SDR"), HDR("HDR"), HDR10("HDR10"), HDR10_PLUS("HDR10+"),
        HLG("HLG"), DOLBY_VISION("Dolby Vision");

        final String label;

        Range(String label) { this.label = label; }

        boolean isHdr() { return this != UNKNOWN && this != SDR; }

        int rank(boolean hdrFirst) {
            return this == UNKNOWN ? 0 : isHdr() == hdrFirst ? 2 : 1;
        }
    }

    private static Range range(JSONObject source, JSONObject video) {
        Range selected = taggedRange(video), fallback = taggedRange(source);
        // Dolby Vision can have an HDR10 or SDR compatibility layer.
        if (selected == Range.DOLBY_VISION || fallback == Range.DOLBY_VISION) return Range.DOLBY_VISION;
        if (selected == Range.UNKNOWN || (selected == Range.HDR && fallback.isHdr())
                || (selected == Range.HDR10 && fallback == Range.HDR10_PLUS)) selected = fallback;
        if (selected != Range.UNKNOWN && selected != Range.HDR) return selected;
        Range transfer = transferRange(video);
        if (transfer == Range.UNKNOWN) transfer = transferRange(source);
        return selected == Range.UNKNOWN || transfer.isHdr() ? transfer : selected;
    }

    private static Range taggedRange(JSONObject object) {
        if (object == null) return Range.UNKNOWN;
        if (whole(object, "DvProfile", 1, 127) >= 0 || whole(object, "DoviProfile", 1, 127) >= 0
                || whole(object, "DolbyVisionProfile", 1, 127) >= 0) return Range.DOLBY_VISION;
        // Emby exposes ExtendedVideo* enums; Jellyfin can expose VideoRangeType instead.
        String subtype = token(object, "ExtendedVideoSubType");
        Range exact = rangeTag(subtype);
        if (exact == Range.DOLBY_VISION || subtype.matches("doviprofile[1-9][0-9]?")) return Range.DOLBY_VISION;
        Range type = rangeTag(token(object, "VideoRangeType"));
        Range extended = rangeTag(token(object, "ExtendedVideoType"));
        Range declared = rangeTag(token(object, "VideoRange"));
        if (type == Range.DOLBY_VISION || extended == Range.DOLBY_VISION || declared == Range.DOLBY_VISION) {
            return Range.DOLBY_VISION;
        }
        if (exact == Range.HDR10_PLUS || type == Range.HDR10_PLUS || extended == Range.HDR10_PLUS
                || declared == Range.HDR10_PLUS) return Range.HDR10_PLUS;
        if (type != Range.UNKNOWN && type != Range.HDR) return type;
        if (exact.isHdr() && exact != Range.HDR) return exact;
        if (extended.isHdr() && extended != Range.HDR) return extended;
        if (declared.isHdr() && declared != Range.HDR) return declared;
        if (type == Range.HDR || exact == Range.HDR || extended == Range.HDR || declared == Range.HDR) return Range.HDR;
        return declared == Range.SDR || extended == Range.SDR || exact == Range.SDR ? Range.SDR : Range.UNKNOWN;
    }

    private static Range transferRange(JSONObject object) {
        switch (token(object, "ColorTransfer")) {
            case "aribstdb67": case "hlg": return Range.HLG;
            // PQ signals HDR, but not enough to distinguish HDR10 from other PQ formats.
            case "smpte2084": case "smptest2084": case "st2084": case "pq": return Range.HDR;
            case "bt709": case "smpte170m": case "bt470bg": case "bt470m":
            case "iec6196621": case "srgb": return Range.SDR;
            default: return Range.UNKNOWN;
        }
    }

    private static Range rangeTag(String tag) {
        switch (tag) {
            case "dv": case "dovi": case "dolbyvision": case "doviwithhdr10":
            case "doviwithhdr10+": case "doviwithhdr10plus": case "doviwithhlg": case "doviwithsdr":
                return Range.DOLBY_VISION;
            case "hdr10+": case "hdr10plus": return Range.HDR10_PLUS;
            case "hdr10": return Range.HDR10;
            case "hlg": return Range.HLG;
            case "hdr": case "pq": return Range.HDR;
            case "sdr": return Range.SDR;
            default: return Range.UNKNOWN;
        }
    }

    private static JSONObject video(JSONObject source) {
        JSONArray streams = streams(source);
        if (streams == null) return null;
        long preferred = whole(source, "DefaultVideoStreamIndex", 0, Integer.MAX_VALUE);
        JSONObject first = null;
        for (int i = 0; i < streams.length(); i++) {
            JSONObject stream = streams.optJSONObject(i);
            if (!isVideo(stream)) continue;
            if (first == null) first = stream;
            if (preferred >= 0 && whole(stream, "Index", 0, Integer.MAX_VALUE) == preferred) return stream;
        }
        return first;
    }

    private static boolean isVideo(JSONObject stream) {
        return "Video".equalsIgnoreCase(text(stream, "Type")) && !stream.optBoolean("IsAttachedPic", false);
    }

    private static int subtitles(JSONObject source) {
        long declared = whole(source, "SubtitleCount", 0, Integer.MAX_VALUE);
        if (declared >= 0) return (int) declared;
        JSONArray streams = streams(source);
        if (streams == null) return -1;
        int count = 0;
        boolean known = false;
        for (int i = 0; i < streams.length(); i++) {
            JSONObject stream = streams.optJSONObject(i);
            String type = text(stream, "Type");
            if ("Subtitle".equalsIgnoreCase(type)) { count++; known = true; }
            else if ("Audio".equalsIgnoreCase(type) || isVideo(stream)) known = true;
        }
        return known ? count : -1;
    }

    private static long bitRateField(JSONObject object) {
        long bits = whole(object, "Bitrate", 1, Long.MAX_VALUE);
        return bits >= 0 ? bits : whole(object, "BitRate", 1, Long.MAX_VALUE);
    }

    private static long bitrate(JSONObject source, JSONObject video) {
        long bits = bitRateField(source);
        return bits >= 0 ? bits : bitRateField(video);
    }

    private static double frameRate(JSONObject source, JSONObject video) {
        double fps = rate(video, "AverageFrameRate");
        if (fps < 0) fps = rate(source, "AverageFrameRate");
        if (fps < 0) fps = rate(video, "RealFrameRate");
        if (fps < 0) fps = rate(source, "RealFrameRate");
        return fps;
    }

    private static double rate(JSONObject object, String key) {
        String value = numeric(object, key);
        try {
            int slash = value.indexOf('/');
            double fps = new BigDecimal(slash < 0 ? value : value.substring(0, slash).trim()).doubleValue();
            if (!Double.isFinite(fps) || fps <= 0) return -1;
            if (slash >= 0) {
                double divisor = new BigDecimal(value.substring(slash + 1).trim()).doubleValue();
                if (!Double.isFinite(divisor) || divisor <= 0) return -1;
                fps /= divisor;
            }
            return Double.isFinite(fps) && fps > 0 ? fps : -1;
        } catch (NumberFormatException ignored) { return -1; }
    }

    private static long whole(JSONObject object, String key, long min, long max) {
        String value = numeric(object, key);
        if (value.isEmpty()) return -1;
        try {
            long number = new BigDecimal(value).longValueExact();
            return number >= min && number <= max ? number : -1;
        } catch (ArithmeticException | NumberFormatException ignored) { return -1; }
    }

    private static String numeric(JSONObject object, String key) {
        Object value = object == null ? null : object.opt(key);
        return value instanceof Number || value instanceof String ? value.toString().trim() : "";
    }

    private static JSONArray streams(JSONObject source) {
        return source == null ? null : source.optJSONArray("MediaStreams");
    }

    private static String text(JSONObject object, String key) {
        Object value = object == null ? null : object.opt(key);
        return value instanceof String ? ((String) value).trim() : "";
    }

    private static String token(JSONObject object, String key) {
        return text(object, key).toLowerCase(Locale.ROOT).replace("_", "").replace("-", "").replace(" ", "");
    }

    private static int ordered(long a, long b, boolean descending) {
        return descending || a < 0 || b < 0 ? Long.compare(b, a) : Long.compare(a, b);
    }

    private static String bitRateLabel(long bits) {
        if (bits >= 1000000) return String.format(Locale.ROOT, "%.2f Mbps", bits / 1000000.0);
        if (bits >= 1000) return String.format(Locale.ROOT, "%.2f kbps", bits / 1000.0);
        return bits + " bps";
    }

    private static String sizeLabel(long bytes) {
        String[] units = {"B", "KiB", "MiB", "GiB", "TiB", "PiB", "EiB"};
        int unit = 0;
        double size = bytes;
        while (size >= 1024 && unit < units.length - 1) { size /= 1024; unit++; }
        return unit == 0 ? bytes + " B" : String.format(Locale.ROOT, "%.2f %s", size, units[unit]);
    }

    private static void add(StringBuilder line, String field) {
        if (field.isEmpty()) return;
        if (line.length() > 0) line.append(" · ");
        line.append(field);
    }
}
