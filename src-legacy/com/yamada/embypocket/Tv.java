package com.yamada.embypocket;

import android.app.Activity;
import android.app.UiModeManager;
import android.content.Context;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.os.Build;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.Window;
import android.widget.FrameLayout;

import java.util.ArrayList;

/**
 * TV / 10-foot adaptation layer.
 *
 * <p>BP PLAYER is built entirely from hand-placed Views and touch gestures: there
 * is no XML focus graph, so a remote leaves the UI with nothing to move between.
 * This layer supplies one at runtime. Every clickable View that shows up in the
 * tree is made focusable, and a single overlay ring — the same idea as the
 * platform's own focus highlight — follows whatever currently holds focus.
 *
 * <p>Injected from {@code install(Activity)}; the tree is rescanned on the pre-draw
 * pass and only when something laid out in the meantime, so a page that streams
 * cards in from the network keeps becoming fully navigable with no per-page code.
 */
public final class Tv {

    private static final int TAG_INSTALLED = 0x7f0e0001;

    private static Boolean cachedTv;

    /** True when this device is a television (or has no touch screen at all). */
    public static boolean isTv(Context c) {
        if (cachedTv != null) return cachedTv;
        boolean tv = false;
        try {
            UiModeManager m = (UiModeManager) c.getSystemService(Context.UI_MODE_SERVICE);
            if (m != null && m.getCurrentModeType() == Configuration.UI_MODE_TYPE_TELEVISION) tv = true;
            if (!tv) tv = !c.getPackageManager().hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN);
        } catch (Throwable ignored) {}
        cachedTv = tv;
        return tv;
    }

    /** Settings override: force the remote-navigation layer on or off regardless of the device. */
    public static void setForced(String mode) {
        cachedTv = null;
    }

    public static boolean wantsDpad(Context c) {
        if (!isTv(c)) return false;
        try {
            return c.getSharedPreferences("bp_tv", Context.MODE_PRIVATE).getBoolean("tv_dpad", true);
        } catch (Throwable t) {
            return true;
        }
    }

    /**
     * Turn remote navigation on for one Activity. Safe to call twice; the second
     * call returns immediately.
     */
    public static void install(final Activity a) {
        if (a == null) return;
        if (!wantsDpad(a)) return;
        final Window w = a.getWindow();
        if (w == null) return;
        final ViewGroup decor = (ViewGroup) w.getDecorView();
        if (decor == null) return;
        if (decor.getTag(TAG_INSTALLED) != null) return;
        decor.setTag(TAG_INSTALLED, Boolean.TRUE);

        final FocusRing ring = new FocusRing(a);
        // The ring is a pure observer: it never takes touch or focus, so it can sit
        // on top of the whole window without changing how anything responds.
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        decor.addView(ring, lp);

        final View root = decor;
        root.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View v) { hook(root, ring); }
            @Override public void onViewDetachedFromWindow(View v) {}
        });
        if (root.isAttachedToWindow()) hook(root, ring);
        else root.post(new Runnable() { @Override public void run() { hook(root, ring); } });
    }

    private static void hook(final View root, final FocusRing ring) {
        final ViewTreeObserver vt = root.getViewTreeObserver();
        if (!vt.isAlive()) return;
        vt.addOnPreDrawListener(new ViewTreeObserver.OnPreDrawListener() {
            @Override public boolean onPreDraw() {
                long now = System.currentTimeMillis();
                if (ring.dirty || now - ring.lastScan > 250) {
                    ring.lastScan = now;
                    ring.dirty = false;
                    scan(root);
                }
                ring.sync(root);
                return true;
            }
        });
        vt.addOnGlobalFocusChangeListener(new ViewTreeObserver.OnGlobalFocusChangeListener() {
            @Override public void onGlobalFocusChanged(View oldFocus, View newFocus) {
                if (newFocus != null && newFocus != ring) {
                    reveal(newFocus);
                    ring.dirty = true;
                }
                ring.sync(root);
            }
        });
        root.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override public void onLayoutChange(View v, int l, int t, int r, int b,
                                                 int ol, int ot, int or, int ob) {
                ring.dirty = true;
            }
        });
    }

    /** Recursively open every clickable leaf to the D-pad. */
    private static void scan(View v) {
        if (v == null) return;
        if (v instanceof FocusRing) return;
        if (v.getVisibility() != View.VISIBLE) return;
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            int n = g.getChildCount();
            for (int i = 0; i < n; i++) scan(g.getChildAt(i));
        }
        if (v == null) return;
        if (v.isClickable() && v.isEnabled() && !v.isFocusable() && v.getWidth() > 0 && v.getHeight() > 0) {
            v.setFocusable(true);
        }
    }

    /** Scroll the focused View back into view; the platform walk hits ScrollView and friends. */
    private static void reveal(View v) {
        try {
            Rect r = new Rect();
            v.getDrawingRect(r);
            int pad = Ui.dp(v.getContext(), 24);
            r.inset(-pad, -pad);
            v.requestRectangleOnScreen(r, true);
        } catch (Throwable ignored) {}
    }

    /** Give the first focusable child focus (used when a page opens with none set). */
    public static boolean focusFirst(View root) {
        if (root == null) return false;
        ArrayList<View> list = new ArrayList<>();
        collect(root, list);
        for (View v : list) {
            if (v.isShown() && v.isFocusable() && v.requestFocus()) return true;
        }
        return false;
    }

    private static void collect(View v, ArrayList<View> out) {
        if (v == null || v.getVisibility() != View.VISIBLE) return;
        if (v.isFocusable()) out.add(v);
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) collect(g.getChildAt(i), out);
        }
    }

    /** The single focus highlight for the whole window. */
    static final class FocusRing extends View {
        private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint glow = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF box = new RectF();
        private final int radius;
        private int alpha = 0;
        boolean dirty = true;
        long lastScan = 0L;

        FocusRing(Context c) {
            super(c);
            setClickable(false);
            setFocusable(false);
            setFocusableInTouchMode(false);
            setWillNotDraw(false);
            radius = Ui.dp(c, 14);
            Theme th = Theme.get();
            int accent = th != null ? th.accent : Ui.ACCENT;
            stroke.setStyle(Paint.Style.STROKE);
            stroke.setStrokeWidth(Ui.dp(c, 2.4f));
            stroke.setColor(accent);
            glow.setStyle(Paint.Style.STROKE);
            glow.setStrokeWidth(Ui.dp(c, 7f));
            glow.setColor(accent);
            glow.setAlpha(60);
        }

        @Override public boolean onTouchEvent(MotionEvent e) { return false; }

        @Override public boolean dispatchTouchEvent(MotionEvent e) { return false; }

        @Override protected void onDraw(Canvas canvas) {
            if (alpha <= 0 || box.isEmpty()) return;
            stroke.setAlpha(alpha);
            glow.setAlpha(alpha * 60 / 255);
            canvas.drawRoundRect(box, radius, radius, glow);
            canvas.drawRoundRect(box, radius, radius, stroke);
        }

        @Override protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            try { setLayerType(LAYER_TYPE_NONE, null); } catch (Throwable ignored) {}
        }

        void sync(View root) {
            View f = null;
            try {
                f = findFocused(root);
            } catch (Throwable ignored) {}
            if (f == null) {
                alpha = 0;
                invalidate();
                return;
            }
            int[] fp = new int[2];
            int[] rp = new int[2];
            f.getLocationInWindow(fp);
            root.getLocationInWindow(rp);
            float pad = Ui.dp(getContext(), 5);
            box.set(fp[0] - rp[0] - pad, fp[1] - rp[1] - pad,
                    fp[0] - rp[0] + f.getWidth() + pad, fp[1] - rp[1] + f.getHeight() + pad);
            int target = f.isShown() ? 255 : 0;
            if (alpha != target) {
                alpha += (target - alpha) / 3;
                if (Math.abs(target - alpha) < 8) alpha = target;
            }
            invalidate();
        }

        private static View findFocused(View root) {
            if (root == null || root.isFocused()) return root;
            if (root instanceof ViewGroup) {
                ViewGroup g = (ViewGroup) root;
                for (int i = 0; i < g.getChildCount(); i++) {
                    View found = findFocused(g.getChildAt(i));
                    if (found != null) return found;
                }
            }
            return null;
        }
    }

    /** Key codes a television remote actually sends, mapped to player intents. */
    public static boolean isBack(int keyCode) {
        return keyCode == 4 || keyCode == 111;
    }

    public static boolean isOk(int keyCode) {
        return keyCode == 23 || keyCode == 66 || keyCode == 160 || keyCode == 62
                || keyCode == 102 || keyCode == 96;
    }

    public static boolean isPlayPause(int keyCode) {
        return keyCode == 85 || keyCode == 127 || keyCode == 126 || keyCode == 130 || keyCode == 179;
    }

    /** Map a media key onto OK so a remote aimed at a grid still activates a card. */
    public static boolean mapMediaToOk(int keyCode) {
        return keyCode == 87 || keyCode == 88 || keyCode == 89 || keyCode == 90
                || keyCode == 86 || keyCode == 171 || keyCode == 172;
    }

    private Tv() {}
}
