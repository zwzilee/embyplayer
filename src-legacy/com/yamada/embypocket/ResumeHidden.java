package com.yamada.embypocket;

import android.content.Context;
import android.content.SharedPreferences;
import java.util.HashSet;
import java.util.Set;

/** Local "removed from Continue Watching" list: the server may keep returning an item, so the
 * shelf filters it here until the user actually plays it again. */
final class ResumeHidden {
    private static final String PREFS = "resume_hidden";
    private ResumeHidden() {}

    private static String key(Server s, String id) {
        return ResumeData.accountKey(s) + "|" + id;
    }
    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static void hide(Context c, Server s, String itemId) {
        if (s == null || itemId == null || itemId.isEmpty()) return;
        Set<String> keys = new HashSet<>(prefs(c).getStringSet("keys", new HashSet<>()));
        keys.add(key(s, itemId));
        prefs(c).edit().putStringSet("keys", keys).apply();
    }

    static void show(Context c, Server s, String itemId) {
        if (s == null || itemId == null) return;
        Set<String> keys = new HashSet<>(prefs(c).getStringSet("keys", new HashSet<>()));
        if (keys.remove(key(s, itemId))) prefs(c).edit().putStringSet("keys", keys).apply();
    }

    static boolean hidden(Context c, Server s, String itemId) {
        if (s == null || itemId == null) return false;
        return prefs(c).getStringSet("keys", new HashSet<>()).contains(key(s, itemId));
    }

    /** Playback clears the mark: watching again is an explicit request to see it. */
    static void forget(Context c, Server s, String itemId) { show(c, s, itemId); }
}