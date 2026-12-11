package com.yamada.embypocket;

import org.json.JSONArray;
import org.json.JSONObject;
import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Pure detail-data helpers: no Android, network, account or UI dependencies. */
public final class DetailData {
    private DetailData() {}

    public static String name(JSONObject item, String fallback) {
        String value = text(item, "Name");
        return value.isEmpty() ? (fallback == null ? "" : fallback) : value;
    }

    /** Year and runtime only; genres are exposed separately. */
    public static String metadata(JSONObject item) {
        List<String> parts = new ArrayList<>();
        long year = positive(item, "ProductionYear");
        if (year > 0 && year <= 9999) parts.add(Long.toString(year));
        long ticks = positive(item, "RunTimeTicks");
        if (ticks > 0) {
            long minutes = Math.max(1, ticks / 600000000L);
            long hours = minutes / 60;
            parts.add(hours == 0 ? minutes + "分钟" : hours + "小时" + (minutes % 60 == 0 ? "" : minutes % 60 + "分钟"));
        }
        return join(parts);
    }

    public static List<String> genres(JSONObject item) {
        Set<String> result = new LinkedHashSet<>();
        JSONArray values = array(item, "Genres");
        if (values != null) for (int i = 0; i < values.length(); i++) {
            Object value = values.opt(i);
            if (value instanceof String && !((String) value).trim().isEmpty()) result.add(((String) value).trim());
        }
        return new ArrayList<>(result);
    }

    /** Keep cast (including voice cast), never directors/writers or invented people. */
    public static List<JSONObject> people(JSONObject item) {
        List<JSONObject> result = new ArrayList<>();
        JSONArray values = array(item, "People");
        if (values != null) for (int i = 0; i < values.length(); i++) {
            JSONObject person = values.optJSONObject(i);
            String type = text(person, "Type");
            if (!text(person, "Name").isEmpty() && (type.equalsIgnoreCase("Actor")
                    || type.equalsIgnoreCase("GuestStar") || type.equalsIgnoreCase("VoiceActor"))) result.add(person);
        }
        return result;
    }

    /** All real backdrop indices, then tagged primary/thumb; parents only as fallback. */
    public static List<JSONObject> artwork(JSONObject item) {
        List<JSONObject> result = new ArrayList<>();
        if (item == null) return result;
        String id = text(item, "Id");
        addBackdrops(result, id, array(item, "BackdropImageTags"));
        if (result.isEmpty()) addBackdrops(result, text(item, "ParentBackdropItemId"), array(item, "ParentBackdropImageTags"));
        JSONObject primary = primary(item);
        if (primary != null) result.add(primary);
        String tag = imageTag(item, "Thumb");
        JSONObject thumb = image(id, "Thumb", tag, 0, 16.0 / 9.0);
        if (thumb == null) thumb = image(text(item, "ParentThumbItemId"), "Thumb", text(item, "ParentThumbImageTag"), 0, 16.0 / 9.0);
        if (thumb != null) result.add(thumb);
        return result;
    }

    /** Portrait UI: primary first; if absent use a real backdrop, then thumb. Null means no image. */
    public static JSONObject hero(JSONObject item) {
        JSONObject primary = primary(item);
        if (primary != null) return primary;
        List<JSONObject> images = artwork(item);
        return images.isEmpty() ? null : images.get(0);
    }

    public static JSONObject logo(JSONObject item) {
        JSONObject result = image(text(item, "Id"), "Logo", imageTag(item, "Logo"), 0, 3.0);
        return result != null ? result : image(text(item, "ParentLogoItemId"), "Logo", text(item, "ParentLogoImageTag"), 0, 3.0);
    }

    /** Selectable sources must be JSON objects with a real, nonempty source Id. */
    public static List<JSONObject> sources(JSONObject item) {
        List<JSONObject> result = new ArrayList<>();
        JSONArray values = array(item, "MediaSources");
        if (values != null) for (int i = 0; i < values.length(); i++) {
            JSONObject source = values.optJSONObject(i);
            if (!text(source, "Id").isEmpty()) result.add(source);
        }
        return result;
    }

    /** Explicit HDR metadata only: HEVC, 10-bit and BT.2020 alone do NOT establish HDR. */
    public static String sourceSummary(JSONObject source) {
        List<String> parts = new ArrayList<>();
        JSONObject video = video(source);
        JSONObject visual = video == null ? source : video;
        long width = positive(visual, "Width"), height = positive(visual, "Height");
        if (width > 0 && height > 0) parts.add(width + "×" + height);
        else if (height > 0) parts.add(height + "p");
        String range = hdr(visual);
        if (range.isEmpty()) range = hdr(source);
        if (video != null || width > 0 || height > 0 || !range.isEmpty()) parts.add(range.isEmpty() ? "SDR" : range);
        String container = text(source, "Container");
        if (!container.isEmpty()) parts.add(container.toUpperCase(Locale.US));
        String codec = text(video, "Codec");
        if (codec.isEmpty()) codec = text(source, "VideoCodec");
        if (!codec.isEmpty()) parts.add(codec.toUpperCase(Locale.US));
        return join(parts);
    }

    public static String sourceSize(JSONObject source) {
        long bytes = positive(source, "Size");
        return bytes == 0 ? "" : String.format(Locale.US, "%.2f GiB", bytes / 1073741824.0);
    }

    public static String sourceBitrate(JSONObject source) {
        long bits = positive(source, "Bitrate");
        if (bits == 0) bits = positive(source, "BitRate");
        return bits == 0 ? "" : String.format(Locale.US, "%.2f Mbps", bits / 1000000.0);
    }

    /** HTTPS provider allowlist, verified ids only. Episodes/seasons never inherit series ids. */
    public static List<JSONObject> externalLinks(JSONObject item) {
        List<JSONObject> result = new ArrayList<>();
        Set<String> providers = new LinkedHashSet<>();
        String type = text(item, "Type");
        boolean movie = type.equalsIgnoreCase("Movie"), series = type.equalsIgnoreCase("Series");
        boolean child = type.equalsIgnoreCase("Season") || type.equalsIgnoreCase("Episode");
        if (!movie && !series && !child) return result;
        JSONArray values = array(item, "ExternalUrls");
        if (values != null) for (int i = 0; i < values.length(); i++) {
            JSONObject external = values.optJSONObject(i);
            String url = text(external, "Url");
            String provider = legalProvider(url, type);
            if (!provider.isEmpty() && providers.add(provider)) result.add(link(provider, url));
        }
        if (child) return result;
        JSONObject ids = item == null ? null : item.optJSONObject("ProviderIds");
        String imdb = providerId(ids, "Imdb");
        if (imdb.matches("tt[0-9]+") && providers.add("IMDb")) result.add(link("IMDb", "https://www.imdb.com/title/" + imdb + "/"));
        String tmdb = providerId(ids, "Tmdb");
        if (tmdb.matches("[0-9]+") && providers.add("TMDB")) result.add(link("TMDB", "https://www.themoviedb.org/" + (movie ? "movie/" : "tv/") + tmdb));
        return result;
    }

    private static JSONObject primary(JSONObject item) {
        JSONObject result = image(text(item, "Id"), "Primary", imageTag(item, "Primary"), 0, ratio(item, "PrimaryImageAspectRatio", 2.0 / 3.0));
        if (result != null) return result;
        String parent = text(item, "ParentPrimaryImageItemId");
        if (parent.isEmpty()) parent = text(item, "ParentId");
        result = image(parent, "Primary", text(item, "ParentPrimaryImageTag"), 0, ratio(item, "ParentPrimaryImageAspectRatio", 2.0 / 3.0));
        return result != null ? result : image(text(item, "SeriesId"), "Primary", text(item, "SeriesPrimaryImageTag"), 0, 2.0 / 3.0);
    }

    private static void addBackdrops(List<JSONObject> result, String id, JSONArray tags) {
        if (tags == null) return;
        for (int i = 0; i < tags.length(); i++) {
            Object value = tags.opt(i);
            JSONObject image = image(id, "Backdrop", value instanceof String ? ((String) value).trim() : "", i, 16.0 / 9.0);
            if (image != null) result.add(image);
        }
    }

    private static JSONObject image(String id, String type, String tag, int index, double ratio) {
        if (id.isEmpty() || tag.isEmpty()) return null;
        try {
            return new JSONObject().put("ItemId", id).put("Type", type).put("Tag", tag).put("Index", index).put("Ratio", ratio);
        } catch (Exception ignored) { return null; }
    }

    private static String imageTag(JSONObject item, String type) {
        return text(item == null ? null : item.optJSONObject("ImageTags"), type);
    }

    private static JSONObject video(JSONObject source) {
        JSONArray streams = array(source, "MediaStreams");
        if (streams != null) for (int i = 0; i < streams.length(); i++) {
            JSONObject stream = streams.optJSONObject(i);
            if ("Video".equalsIgnoreCase(text(stream, "Type")) && !stream.optBoolean("IsAttachedPic", false)) return stream;
        }
        return null;
    }

    private static String hdr(JSONObject data) {
        if (data == null) return "";
        String range = text(data, "VideoRange").toUpperCase(Locale.US);
        String rangeType = text(data, "VideoRangeType").toUpperCase(Locale.US);
        String transfer = text(data, "ColorTransfer").toLowerCase(Locale.US);
        if (positive(data, "DvProfile") > 0 || positive(data, "DolbyVisionProfile") > 0
                || rangeType.equals("DOVI") || rangeType.equals("DOLBYVISION") || rangeType.equals("DOLBY VISION")) return "Dolby Vision";
        if (rangeType.equals("HDR10PLUS") || rangeType.equals("HDR10+")) return "HDR10+";
        if (rangeType.equals("HDR10") || transfer.equals("smpte2084") || transfer.equals("smpte-st-2084") || transfer.equals("pq")) return "HDR10";
        if (rangeType.equals("HLG") || transfer.equals("arib-std-b67") || transfer.equals("hlg")) return "HLG";
        if (range.equals("HDR") || rangeType.equals("HDR")) return "HDR";
        return "";
    }

    private static String legalProvider(String value, String type) {
        try {
            URI uri = new URI(value);
            if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getRawUserInfo() != null || uri.getPort() != -1) return "";
            String host = uri.getHost(), path = uri.getRawPath();
            if (host == null || path == null) return "";
            if (host.equalsIgnoreCase("www.imdb.com") && path.matches("/title/tt[0-9]+/?")) return "IMDb";
            if (!host.equalsIgnoreCase("www.themoviedb.org")) return "";
            if (type.equalsIgnoreCase("Movie")) return path.matches("/movie/[0-9]+(?:-[A-Za-z0-9_~-]+)?/?") ? "TMDB" : "";
            if (type.equalsIgnoreCase("Series")) return path.matches("/tv/[0-9]+(?:-[A-Za-z0-9_~-]+)?/?") ? "TMDB" : "";
            return path.matches("/(movie|tv)/[0-9]+(?:-[A-Za-z0-9_~-]+)?(/season/[0-9]+(/episode/[0-9]+)?)?/?") ? "TMDB" : "";
        } catch (Exception ignored) { return ""; }
    }

    private static JSONObject link(String provider, String url) {
        try { return new JSONObject().put("Name", provider).put("Url", url); }
        catch (Exception ignored) { return new JSONObject(); }
    }

    private static String providerId(JSONObject ids, String wanted) {
        if (ids == null) return "";
        java.util.Iterator<String> keys = ids.keys();
        while (keys.hasNext()) {
            String key = keys.next();
            if (key.equalsIgnoreCase(wanted)) return text(ids, key);
        }
        return "";
    }

    private static String text(JSONObject object, String key) {
        Object value = object == null ? null : object.opt(key);
        return value instanceof String ? ((String) value).trim() : "";
    }

    private static JSONArray array(JSONObject object, String key) {
        return object == null ? null : object.optJSONArray(key);
    }

    private static long positive(JSONObject object, String key) {
        Object value = object == null ? null : object.opt(key);
        if (!(value instanceof Number) && !(value instanceof String)) return 0;
        try {
            double number = Double.parseDouble(value.toString());
            return Double.isNaN(number) || Double.isInfinite(number) || number <= 0 || number >= Long.MAX_VALUE ? 0 : (long) number;
        } catch (Exception ignored) { return 0; }
    }

    private static double ratio(JSONObject object, String key, double fallback) {
        double value = object == null ? fallback : object.optDouble(key, fallback);
        return Double.isNaN(value) || Double.isInfinite(value) || value <= 0 ? fallback : value;
    }

    private static String join(List<String> parts) {
        StringBuilder result = new StringBuilder();
        for (String part : parts) {
            if (result.length() > 0) result.append(" · ");
            result.append(part);
        }
        return result.toString();
    }
}
