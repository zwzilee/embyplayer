package com.yamada.embypocket.vpn;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * Opens the tunnel after a reboot when the user asked for it. Android does not
 * restart a VpnService by itself, and a TV box is usually never shut down
 * properly, so this is the only way the switch in the settings page can mean
 * anything.
 */
public class BootReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context context, Intent intent) {
        if (context == null || intent == null) return;
        String action = intent.getAction();
        if (!Intent.ACTION_BOOT_COMPLETED.equals(action)
                && !"android.intent.action.QUICKBOOT_POWERON".equals(action)) {
            return;
        }
        if (VpnPrefs.autoStart(context)) VpnAuto.maybeStart(context);
    }
}
