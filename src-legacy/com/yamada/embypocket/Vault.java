package com.yamada.embypocket;

import android.content.Context;
import android.content.SharedPreferences;

import java.security.MessageDigest;

/**
 * The secret vault: a password-protected second server list.
 *
 * <p>Servers flagged {@code vault} are hidden from the normal list, from search and from every
 * aggregation path; they only appear after the vault password is entered. The password is stored
 * as a salted SHA-256 digest - enough to keep a casual looker out without pretending to be
 * encryption.</p>
 */
final class Vault {
    private static final String PREFS = "vault";
    private static final String K_HASH = "hash";
    private static final String K_SALT = "salt";
    /** Set while this process is unlocked; cleared when the app leaves the vault screen. */
    private static volatile boolean unlocked;

    /**
     * The vault server the user opened from the vault page. It behaves like a normal server
     * (search, aggregation, home switcher) until the process dies.
     */
    private static String revealed = null;

    static void reveal(String serverId) { revealed = serverId; }

    static boolean revealed(String serverId) {
        return serverId != null && serverId.equals(revealed);
    }

    static void hideRevealed() { revealed = null; }

    private Vault() {}

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static boolean hasPassword(Context c) {
        return !prefs(c).getString(K_HASH, "").isEmpty();
    }

    static void setPassword(Context c, String password) {
        String salt = Long.toHexString(System.nanoTime()) + Integer.toHexString((int) (Math.random() * 0xffffff));
        prefs(c).edit().putString(K_SALT, salt).putString(K_HASH, hash(password, salt)).apply();
    }

    static boolean check(Context c, String password) {
        SharedPreferences p = prefs(c);
        String salt = p.getString(K_SALT, "");
        String stored = p.getString(K_HASH, "");
        if (stored.isEmpty()) return false;
        return stored.equals(hash(password, salt));
    }

    static boolean unlocked() { return unlocked; }
    static void unlock() { unlocked = true; }
    static void lock() { unlocked = false; }

    /** True when this server must stay out of lists, search and aggregation. */
    static boolean hidden(Server s) { return s != null && s.vault && !revealed(s.id); }

    static void moveToVault(Context c, Server s) {
        if (s == null) return;
        s.vault = true;
        PocketApp.store().putServer(s);
    }

    static void moveOutOfVault(Context c, Server s) {
        if (s == null) return;
        s.vault = false;
        PocketApp.store().putServer(s);
    }

    private static String hash(String password, String salt) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] d = md.digest((salt + ":" + password).getBytes("UTF-8"));
            StringBuilder b = new StringBuilder();
            for (byte x : d) b.append(String.format(java.util.Locale.US, "%02x", x));
            return b.toString();
        } catch (Throwable t) { return ""; }
    }
}
