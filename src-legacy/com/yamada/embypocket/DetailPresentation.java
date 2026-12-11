package com.yamada.embypocket;

import java.math.BigDecimal;
import java.util.Date;
import java.util.GregorianCalendar;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Server-backed detail labels and selection, independent of Android and network. */
final class DetailPresentation {
    private static final long TICKS_PER_SECOND = 10_000_000L;
    private static final long NO_DATE = Long.MIN_VALUE;
    private static final Pattern ISO_DATE = Pattern.compile(
            "([0-9]{4})-([0-9]{2})-([0-9]{2})(?:[Tt]([0-9]{2}):([0-9]{2})"
            + "(?::([0-9]{2})(?:\\.([0-9]{1,7}))?)?([Zz]|[+-][0-9]{2}:?[0-9]{2})?)?");

    private DetailPresentation() {}

    static long ticks(JSONObject item) {
        return positive(object(item, "UserData"), "PlaybackPositionTicks");
    }

    static float progress(JSONObject item) {
        long total = positive(item, "RunTimeTicks");
        return total == 0 ? 0f : (float) ((double) Math.min(ticks(item), total) / total);
    }

    static String stamp(long ticks) {
        if (ticks <= 0) return "";
        long seconds = ticks / TICKS_PER_SECOND, minutes = seconds / 60;
        return (minutes < 60 ? Long.toString(minutes) : minutes / 60 + ":" + twoDigits(minutes % 60))
                + ":" + twoDigits(seconds % 60);
    }

    static String episodeCode(JSONObject ep) {
        long season = positive(ep, "ParentIndexNumber"), episode = positive(ep, "IndexNumber");
        return (season == 0 ? "" : "S" + season) + (episode == 0 ? "" : "E" + episode);
    }

    static String episodeTitle(JSONObject ep, int position) {
        long number = positive(ep, "IndexNumber");
        String name = text(value(ep, "Name"));
        return "E" + (number == 0 ? position + 1L : number) + ". " + (name.isEmpty() ? "未命名" : name);
    }

    static String episodeMeta(JSONObject ep) {
        long runtime = positive(ep, "RunTimeTicks");
        String duration = "";
        if (runtime > 0) {
            long minutes = Math.max(1, runtime / (60 * TICKS_PER_SECOND));
            long hours = minutes / 60, rest = minutes % 60;
            duration = hours == 0 ? minutes + "分钟" : hours + "小时" + (rest == 0 ? "" : rest + "分钟");
        }
        String premiere = text(value(ep, "PremiereDate"));
        if (dateTicks(premiere) == NO_DATE) return duration;
        return (duration.isEmpty() ? "" : duration + " · ") + premiere.substring(0, 10);
    }

    static JSONObject episodeArt(JSONObject ep) {
        String id = token(value(ep, "Id"));
        if (id.isEmpty()) return null;
        JSONObject tags = ep.optJSONObject("ImageTags");
        String type = "Primary", tag = token(value(tags, "Primary"));
        if (tag.isEmpty()) tag = token(ep.opt("PrimaryImageTag"));
        if (tag.isEmpty()) {
            type = "Thumb";
            tag = token(value(tags, "Thumb"));
        }
        if (tag.isEmpty()) {
            type = "Backdrop";
            JSONArray backs = ep.optJSONArray("BackdropImageTags");
            tag = backs == null ? "" : token(backs.opt(0));
        }
        if (tag.isEmpty()) return null;
        try { return new JSONObject().put("ItemId", id).put("Type", type).put("Tag", tag).put("Index", 0); }
        catch (JSONException ignored) { return null; }
    }

    /** A dated ongoing episode outranks an undated one; ties keep the input order. */
    static JSONObject pickEpisode(List<JSONObject> episodes, String preferredId) {
        if (episodes == null) return null;
        String preferred = token(preferredId);
        JSONObject first = null, unplayed = null, ongoing = null;
        long latest = NO_DATE;
        for (JSONObject ep : episodes) {
            String id = token(value(ep, "Id"));
            if (id.isEmpty()) continue;
            if (id.equals(preferred)) return ep;
            if (first == null) first = ep;
            JSONObject data = ep.optJSONObject("UserData");
            if (data != null && data.optBoolean("Played", false)) continue;
            if (unplayed == null) unplayed = ep;
            if (positive(data, "PlaybackPositionTicks") == 0) continue;
            long playedAt = dateTicks(text(value(data, "LastPlayedDate")));
            if (ongoing == null || playedAt > latest) {
                ongoing = ep;
                latest = playedAt;
            }
        }
        return ongoing != null ? ongoing : unplayed != null ? unplayed : first;
    }

    // Strict ISO calendar on API 24 as well. Zone-less values sort as UTC; Emby emits 100 ns fractions.
    private static long dateTicks(String date) {
        Matcher m = ISO_DATE.matcher(date);
        if (!m.matches()) return NO_DATE;
        GregorianCalendar calendar = new GregorianCalendar(TimeZone.getTimeZone("UTC"), Locale.US);
        calendar.setGregorianChange(new Date(Long.MIN_VALUE));
        calendar.setLenient(false);
        calendar.clear();
        calendar.set(field(m, 1), field(m, 2) - 1, field(m, 3), field(m, 4), field(m, 5), field(m, 6));
        int offset = 0;
        String zone = m.group(8);
        if (zone != null && zone.length() > 1) {
            int hours = Integer.parseInt(zone.substring(1, 3));
            int minutes = Integer.parseInt(zone.substring(zone.length() - 2));
            if (hours > 23 || minutes > 59) return NO_DATE;
            offset = (hours * 60 + minutes) * (zone.charAt(0) == '-' ? -60 : 60);
        }
        String fraction = m.group(7);
        int extra = fraction == null ? 0 : Integer.parseInt((fraction + "0000000").substring(0, 7));
        try { return (calendar.getTimeInMillis() / 1000 - offset) * TICKS_PER_SECOND + extra; }
        catch (IllegalArgumentException invalid) { return NO_DATE; }
    }

    private static int field(Matcher m, int index) {
        String field = m.group(index);
        return field == null ? 0 : Integer.parseInt(field);
    }

    private static String twoDigits(long value) { return (value < 10 ? "0" : "") + value; }
    private static JSONObject object(JSONObject item, String key) { return item == null ? null : item.optJSONObject(key); }
    private static Object value(JSONObject item, String key) { return item == null ? null : item.opt(key); }
    private static String text(Object value) { return value instanceof String ? ((String) value).trim() : ""; }
    private static String token(Object value) {
        String string = text(value);
        return "null".equalsIgnoreCase(string) ? "" : string;
    }

    private static long positive(JSONObject item, String key) {
        Object value = value(item, key);
        if (value instanceof Integer || value instanceof Long) return Math.max(0, ((Number) value).longValue());
        if (!(value instanceof Number) && !(value instanceof String)) return 0;
        try { return Math.max(0, new BigDecimal(value.toString().trim()).longValueExact()); }
        catch (NumberFormatException | ArithmeticException invalid) { return 0; }
    }
}
