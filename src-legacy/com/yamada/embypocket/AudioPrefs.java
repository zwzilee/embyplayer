package com.yamada.embypocket;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * Remembers the audio track the user last picked.
 *
 * Stored as the track's identity (language|codec|layout|title), never its ordinal, so a
 * new episode cannot land on a commentary track just because it sits in the same slot.
 * The switch itself lives in Settings -> 音频; playback only reads it.
 */
public final class AudioPrefs {
    public static final String KEY_REMEMBER = "remember_track";
    public static final String KEY_LAST = "last_key";
    public static final String KEY_LAST_LABEL = "last_label";
    private AudioPrefs() {}

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences("audio", Context.MODE_PRIVATE);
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
        return AudioTracks.isKey(key) ? key : "";
    }

    /** Human-readable name of the remembered track, shown in Settings for confirmation. */
    public static String lastLabel(Context context) {
        String label = prefs(context).getString(KEY_LAST_LABEL, "");
        return label == null ? "" : label.trim();
    }

    /** Writes identity and label together so the setting row never shows a stale name. */
    public static void setLast(Context context, String key, String label) {
        SharedPreferences.Editor edit = prefs(context).edit();
        if (AudioTracks.isKey(key)) {
            edit.putString(KEY_LAST, key).putString(KEY_LAST_LABEL, label == null ? "" : label.trim());
        } else {
            edit.remove(KEY_LAST).remove(KEY_LAST_LABEL);
        }
        edit.apply();
    }

    public static void clear(Context context) {
        prefs(context).edit().remove(KEY_LAST).remove(KEY_LAST_LABEL).apply();
    }
}
