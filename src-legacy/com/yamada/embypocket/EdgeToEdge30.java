package com.yamada.embypocket;

import android.app.Activity;
import android.graphics.Color;
import android.os.Build;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;

/**
 * API 30+ half of the edge-to-edge setup.
 *
 * This lives in its own class on purpose: {@link android.graphics.Insets} and
 * {@link WindowInsets.Type} only exist from API 29/30, and keeping them in
 * MainActivity would make the verifier choke on minSdk 24 devices. Class loading
 * is lazy, so this file is never touched below API 30.
 */
final class EdgeToEdge30 {

    /** status | navigation | caption | displayCutout */
    private static final int MASKS = 0x1 | 0x2 | 0x4 | 0x80;
    /** ime */
    private static final int MASK_IME = 0x8;

    private EdgeToEdge30() {}

    interface Sink {
        void pushInsets(int topPx, int bottomPx);
        void setKeyboardLift(int px);
    }

    static void install(final Activity act, final Sink sink) {
        final Window win = act.getWindow();
        win.setStatusBarColor(Color.TRANSPARENT);
        win.setNavigationBarColor(Color.TRANSPARENT);
        win.setDecorFitsSystemWindows(false);

        if (Build.VERSION.SDK_INT >= 28) {
            WindowManager.LayoutParams lp = win.getAttributes();
            lp.layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            win.setAttributes(lp);
        }

        win.getDecorView().setOnApplyWindowInsetsListener((v, insets) -> {
            android.graphics.Insets bars = insets.getInsets(MASKS);
            android.graphics.Insets ime = insets.getInsets(MASK_IME);
            sink.pushInsets(bars.top, bars.bottom);
            // adjustResize does nothing once the decor stops fitting, so the
            // WebView has to be lifted out from under the keyboard by hand.
            sink.setKeyboardLift(Math.max(0, ime.bottom - bars.bottom));
            return insets.consumeSystemWindowInsets();
        });
    }

    /** Light/dark system-bar icons. API 30 class, kept out of the MainActivity verify path. */
    static void setIconDark(Window win, boolean dark) {
        WindowInsetsController c = win.getInsetsController();
        if (c == null) return;
        int mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                 | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
        c.setSystemBarsAppearance(dark ? mask : 0, mask);
    }
}
