package com.yamada.embypocket.vpn;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.File;

/** All persisted state for the built-in tunnel, in one place. */
public final class VpnPrefs {

    private static final String FILE = "bp_vpn";

    public static SharedPreferences of(Context c) {
        return c.getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    public static boolean enabled(Context c) {
        return of(c).getBoolean("enabled", false);
    }

    public static void enabled(Context c, boolean v) {
        of(c).edit().putBoolean("enabled", v).apply();
    }

    /** Subscription URL; empty means the hand-written config in config.yaml is used. */
    public static String subscription(Context c) {
        return of(c).getString("sub", "");
    }

    public static void subscription(Context c, String v) {
        of(c).edit().putString("sub", v == null ? "" : v.trim()).apply();
    }

    public static long lastUpdate(Context c) {
        return of(c).getLong("updated", 0L);
    }

    public static void lastUpdate(Context c, long v) {
        of(c).edit().putLong("updated", v).apply();
    }

    public static int socksPort(Context c) {
        return of(c).getInt("socks_port", 7895);
    }

    public static void socksPort(Context c, int v) {
        of(c).edit().putInt("socks_port", Math.max(1024, Math.min(65000, v))).apply();
    }

    public static int apiPort(Context c) {
        return of(c).getInt("api_port", 9095);
    }

    public static String mode(Context c) {
        String m = of(c).getString("mode", "rule");
        return "global".equals(m) || "direct".equals(m) ? m : "rule";
    }

    public static void mode(Context c, String m) {
        of(c).edit().putString("mode", m).apply();
    }

    /** Bring the tunnel up by itself on every app launch, once the system grant exists. */
    public static boolean autoOnLaunch(Context c) {
        return of(c).getBoolean("auto_launch", true);
    }

    public static void autoOnLaunch(Context c, boolean v) {
        of(c).edit().putBoolean("auto_launch", v).apply();
    }

    public static boolean autoStart(Context c) {
        return of(c).getBoolean("autostart", false);
    }

    public static void autoStart(Context c, boolean v) {
        of(c).edit().putBoolean("autostart", v).apply();
    }

    /** Keep this app out of its own tunnel so its API traffic cannot loop back in. */
    public static boolean bypassSelf(Context c) {
        return of(c).getBoolean("bypass_self", true);
    }

    public static void bypassSelf(Context c, boolean v) {
        of(c).edit().putBoolean("bypass_self", v).apply();
    }

    public static File dir(Context c) {
        File d = new File(c.getFilesDir(), "vpn");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    public static File configFile(Context c) {
        return new File(dir(c), "config.yaml");
    }

    public static File hevConfig(Context c) {
        return new File(dir(c), "tunnel.yml");
    }

    public static File logFile(Context c) {
        return new File(dir(c), "core.log");
    }

    public static void clear(Context c) {
        of(c).edit().clear().apply();
        File d = dir(c);
        File[] kids = d.listFiles();
        if (kids != null) for (File f : kids) {
            //noinspection ResultOfMethodCallIgnored
            f.delete();
        }
    }

    private VpnPrefs() {}
}
