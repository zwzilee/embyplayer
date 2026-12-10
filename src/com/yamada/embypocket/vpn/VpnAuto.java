package com.yamada.embypocket.vpn;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.net.VpnService;
import android.util.Log;

import com.yamada.embypocket.MainActivity;

/**
 * Brings the tunnel up by itself, either when the app is opened or after a boot.
 *
 * <p>The system grants a VPN session exactly once, through the prompt in
 * {@link com.yamada.embypocket.VpnActivity}; from then on {@link VpnService#prepare}
 * returns {@code null} and this class can start the service silently. That is the
 * behaviour a TV box wants: grant it once, and every later launch is already
 * connected without anyone touching a remote.
 *
 * <p>Before the grant exists we stay quiet instead of throwing a dialog the user did
 * not ask for on this particular launch — the switch in the settings page is one
 * press away.
 */
public final class VpnAuto {

    private static final String TAG = "VpnAuto";

    /** One attempt per process: activity callbacks fire a lot and the service is sticky. */
    private static boolean tried;

    public static void maybeStart(Activity a) {
        if (a == null || tried) return;
        if (!(a instanceof MainActivity)) return;
        tried = true;
        maybeStart((Context) a);
    }

    public static void maybeStart(Context c) {
        if (c == null || !VpnPrefs.autoOnLaunch(c)) return;
        if (VpnPrefs.enabled(c) || VpnServiceTv.isRunning()) return;
        if (!VpnCore.hasBinaries(c)) return;
        try {
            if (VpnService.prepare(c) != null) return;
            VpnPrefs.enabled(c, true);
            VpnServiceTv.start(c);
            Log.i(TAG, "tunnel auto-started");
        } catch (Throwable t) {
            Log.w(TAG, "auto start failed", t);
        }
    }

    /** Reset on a fresh process start so the next launch gets its own attempt. */
    public static void forget() {
        tried = false;
    }

    private VpnAuto() {}
}
