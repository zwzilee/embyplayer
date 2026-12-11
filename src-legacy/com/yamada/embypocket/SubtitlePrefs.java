package com.yamada.embypocket;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * Remembers the subtitle stream the user last picked.
 *
 * Same shape as {@link AudioPrefs}: the identity is language|title|codec, never the
 * ordinal, because a comment track or a remux would otherwise sit in the same slot.
 *
 * One difference matters. "关闭字幕" is a real choice the user can make, and it has to be
 * distinguishable from "never chose anything" — otherwise a file whose subtitles were
 * switched off would come back with whatever the server marks as default. So OFF is
 * stored as an explicit all-empty key rather than by deleting the entry.
 */
public final class SubtitlePrefs {
    public static final String KEY_REMEMBER = "remember_subtitle";
    public static final String KEY_LAST = "last_sub_key";
    public static final String KEY_LAST_LABEL = "last_sub_label";
    /**
     * language|title|codec with all three slots empty. Exactly three, because
     * {@link Subtitles#isKey} splits on "|" and a four-field string is not a track key.
     */
    public static final String OFF_KEY = "||";
    private SubtitlePrefs() {}

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences("subtitle", Context.MODE_PRIVATE);
    }

    public static boolean remember(Context context) {
        return prefs(context).getBoolean(KEY_REMEMBER, false);
    }

    public static void setRemember(Context context, boolean remember) {
        prefs(context).edit().putBoolean(KEY_REMEMBER, remember).apply();
    }

    /** The remembered identity, or "" when nothing valid is stored. */
    public static String lastKey(Context context) {
        String key = prefs(context).getString(KEY_LAST, "");
        return Subtitles.isKey(key) ? key : "";
    }

    /** Human-readable name of the remembered stream, shown in Settings for confirmation. */
    public static String lastLabel(Context context) {
        String label = prefs(context).getString(KEY_LAST_LABEL, "");
        return label == null ? "" : label.trim();
    }

    public static void setLast(Context context, String key, String label) {
        SharedPreferences.Editor edit = prefs(context).edit();
        if (Subtitles.isKey(key)) {
            edit.putString(KEY_LAST, key).putString(KEY_LAST_LABEL, label == null ? "" : label.trim());
        } else {
            edit.remove(KEY_LAST).remove(KEY_LAST_LABEL);
        }
        edit.apply();
    }

    /** Used by the "关闭字幕" branch, which is a choice and not a cleared memory. */
    public static void setOff(Context context) {
        setLast(context, OFF_KEY, "关闭字幕");
    }

    public static void clear(Context context) {
        prefs(context).edit().remove(KEY_LAST).remove(KEY_LAST_LABEL).apply();
    }
}
