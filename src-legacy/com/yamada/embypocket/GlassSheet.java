package com.yamada.embypocket;

import android.app.Dialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.animation.OvershootInterpolator;
import android.view.animation.PathInterpolator;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * Cinema-glass bottom sheet replacing native AlertDialog menus/pickers.
 * Supports velocity-aware drag-to-dismiss, drawer-curve enter, and edge-consistent exit.
 */
final class GlassSheet {
    interface OnPick { void onPick(int index); }

    private static final PathInterpolator EASE_DRAWER = new PathInterpolator(0.32f, 0.72f, 0f, 1f);
    private static final PathInterpolator EASE_OUT = new PathInterpolator(0.23f, 1f, 0.32f, 1f);

    private final Dialog dialog;
    private final LinearLayout card;
    private final LinearLayout body;
    private final Context ctx;
    private boolean dismissing;

    private GlassSheet(Context ctx, String title, String subtitle) {
        this.ctx = ctx;
        dialog = new Dialog(ctx, Ui.alertTheme(ctx));
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);

        card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);
        Theme t = Theme.get();
        int sheetBg = Theme.PRESET_MONET.equals(t.preset) ? t.surface
                : Theme.PRESET_FROST.equals(t.preset) ? Ui.alpha(t.bgElev, 0.94f)
                : Ui.alpha(t.bgElev, t.day ? 0.96f : 0.94f);
        card.setBackground(Ui.roundStroke(sheetBg, Ui.dp(ctx, 24), Math.max(1, Ui.dp(ctx, 0.8f)), t.line));
        card.setClipToOutline(true);

        // Top drag handle pill
        FrameLayout handleWrap = new FrameLayout(ctx);
        handleWrap.setPadding(0, Ui.dp(ctx, 10), 0, Ui.dp(ctx, 6));
        View handle = new View(ctx);
        handle.setBackground(Ui.round(Ui.alpha(Ui.TEXT, 0.22f), Ui.dp(ctx, 2)));
        handleWrap.addView(handle, new FrameLayout.LayoutParams(Ui.dp(ctx, 36), Ui.dp(ctx, 4), Gravity.CENTER));
        card.addView(handleWrap, new LinearLayout.LayoutParams(-1, -2));

        // Velocity-aware drag-to-dismiss gesture on handle
        final float[] downY = {0f};
        final VelocityTracker[] tracker = {null};
        handleWrap.setOnTouchListener((v, e) -> {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    if (tracker[0] != null) tracker[0].recycle();
                    tracker[0] = VelocityTracker.obtain();
                    tracker[0].addMovement(e);
                    downY[0] = e.getRawY();
                    card.animate().cancel();
                    return true;
                case MotionEvent.ACTION_MOVE:
                    if (tracker[0] != null) tracker[0].addMovement(e);
                    float dy = Math.max(0f, e.getRawY() - downY[0]);
                    card.setTranslationY(dy);
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    float vy = 0f;
                    if (tracker[0] != null) {
                        tracker[0].computeCurrentVelocity(1000);
                        vy = tracker[0].getYVelocity();
                        tracker[0].recycle();
                        tracker[0] = null;
                    }
                    if (card.getTranslationY() > Ui.dp(ctx, 84) || vy > Ui.dp(ctx, 800)) {
                        dismiss();
                    } else {
                        card.animate().translationY(0f).setDuration(220)
                                .setInterpolator(new OvershootInterpolator(0.4f)).start();
                    }
                    return true;
            }
            return false;
        });

        int pad = Ui.dp(ctx, 20);
        if (title != null && !title.isEmpty()) {
            LinearLayout head = new LinearLayout(ctx);
            head.setOrientation(LinearLayout.VERTICAL);
            head.setPadding(pad, Ui.dp(ctx, 4), pad, Ui.dp(ctx, 10));
            TextView tv = new TextView(ctx);
            tv.setText(title);
            tv.setTextColor(Ui.TEXT);
            tv.setTextSize(19);
            tv.setTypeface(UiStyle.typeface(ctx, true));
            tv.setIncludeFontPadding(false);
            tv.setMaxLines(2);
            tv.setEllipsize(TextUtils.TruncateAt.END);
            head.addView(tv);
            if (subtitle != null && !subtitle.isEmpty()) {
                TextView sub = new TextView(ctx);
                sub.setText(subtitle);
                sub.setTextColor(Ui.TEXT_MUTE);
                sub.setTextSize(12);
                sub.setIncludeFontPadding(false);
                sub.setPadding(0, Ui.dp(ctx, 5), 0, 0);
                head.addView(sub);
            }
            card.addView(head);
        }

        ScrollView scroll = new ScrollView(ctx);
        scroll.setVerticalScrollBarEnabled(false);
        body = new LinearLayout(ctx);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(Ui.dp(ctx, 14), 0, Ui.dp(ctx, 14), Ui.dp(ctx, 14));
        scroll.addView(body, new FrameLayout.LayoutParams(-1, -2));
        card.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1f));
    }

    static Dialog showCustom(Context ctx, String title, String subtitle, View content) {
        GlassSheet sheet = new GlassSheet(ctx, title, subtitle);
        if (content != null) {
            sheet.body.addView(content, new LinearLayout.LayoutParams(-1, -2));
        }
        sheet.show();
        return sheet.dialog;
    }

    static void showItems(Context ctx, String title, String subtitle, String[] items, OnPick onPick) {
        GlassSheet sheet = new GlassSheet(ctx, title, subtitle);
        for (int i = 0; i < items.length; i++) {
            final int idx = i;
            sheet.addOption(items[i], false, false, () -> {
                sheet.dismiss();
                if (onPick != null) onPick.onPick(idx);
            });
        }
        sheet.addCancel();
        sheet.show();
    }

    static void showSingleChoice(Context ctx, String title, String subtitle, String[] items, int checked, OnPick onPick) {
        GlassSheet sheet = new GlassSheet(ctx, title, subtitle);
        for (int i = 0; i < items.length; i++) {
            final int idx = i;
            sheet.addOption(items[i], i == checked, true, () -> {
                sheet.dismiss();
                if (onPick != null) onPick.onPick(idx);
            });
        }
        sheet.addCancel();
        sheet.show();
    }

    private void addOption(String label, boolean selected, boolean showCheck, Runnable onClick) {
        LinearLayout row = new LinearLayout(ctx);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(Ui.dp(ctx, 50));
        row.setPadding(Ui.dp(ctx, 14), Ui.dp(ctx, 11), Ui.dp(ctx, 14), Ui.dp(ctx, 11));
        int bg = selected ? Ui.alpha(Ui.ACCENT, 0.14f) : Ui.alpha(Ui.TEXT, 0.045f);
        row.setBackground(new RippleDrawable(
                ColorStateList.valueOf(Ui.alpha(Ui.TEXT, 0.12f)),
                Ui.round(bg, Ui.dp(ctx, 14)),
                Ui.round(Color.WHITE, Ui.dp(ctx, 14))));
        row.setClickable(true);
        row.setFocusable(true);
        row.setOnClickListener(v -> onClick.run());

        TextView tv = new TextView(ctx);
        tv.setText(label);
        tv.setTextSize(15);
        tv.setTextColor(selected ? Theme.get().accentText : Ui.TEXT);
        tv.setTypeface(UiStyle.typeface(ctx, selected));
        tv.setIncludeFontPadding(false);
        tv.setMaxLines(2);
        tv.setEllipsize(TextUtils.TruncateAt.END);
        row.addView(tv, new LinearLayout.LayoutParams(0, -2, 1f));

        if (showCheck && selected) {
            TextView check = new TextView(ctx);
            check.setText("✓");
            check.setTextSize(15);
            check.setTextColor(Theme.get().accentText);
            check.setTypeface(null, Typeface.BOLD);
            check.setPadding(Ui.dp(ctx, 8), 0, 0, 0);
            row.addView(check);
        }

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = Ui.dp(ctx, 6);
        body.addView(row, lp);
    }

    private void addCancel() {
        TextView cancel = new TextView(ctx);
        cancel.setText("取消");
        cancel.setTextSize(14.5f);
        cancel.setTextColor(Ui.TEXT_DIM);
        cancel.setGravity(Gravity.CENTER);
        cancel.setMinimumHeight(Ui.dp(ctx, 46));
        cancel.setBackground(new RippleDrawable(
                ColorStateList.valueOf(Ui.alpha(Ui.TEXT, 0.10f)),
                Ui.round(Ui.alpha(Ui.TEXT, 0.06f), Ui.dp(ctx, 14)),
                Ui.round(Color.WHITE, Ui.dp(ctx, 14))));
        cancel.setOnClickListener(v -> dismiss());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = Ui.dp(ctx, 12);
        body.addView(cancel, lp);
    }

    private void show() {
        dialog.setContentView(card);
        Window w = dialog.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            w.setGravity(Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
            w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
            w.setDimAmount(0.55f);
        }
        dialog.show();
        if (w != null) {
            int maxW = Math.min(Ui.dp(ctx, 460), ctx.getResources().getDisplayMetrics().widthPixels - Ui.dp(ctx, 20));
            w.setLayout(maxW, ViewGroup.LayoutParams.WRAP_CONTENT);
            WindowManager.LayoutParams lp = w.getAttributes();
            lp.y = Ui.dp(ctx, 10);
            w.setAttributes(lp);
        }
        if (Theme.get().style.animations) {
            card.setTranslationY(Ui.dp(ctx, 36));
            card.setAlpha(0f);
            card.animate().translationY(0f).alpha(1f).setDuration(240).setInterpolator(EASE_DRAWER).start();
        } else {
            card.setAlpha(0f);
            card.animate().alpha(1f).setDuration(140).start();
        }
    }

    private void dismiss() {
        if (dismissing || !dialog.isShowing()) return;
        dismissing = true;
        if (Theme.get().style.animations) {
            card.animate().translationY(Ui.dp(ctx, 36)).alpha(0f).setDuration(200).setInterpolator(EASE_OUT)
                    .withEndAction(() -> { try { if (dialog.isShowing()) dialog.dismiss(); } catch (Throwable ignored) {} }).start();
        } else {
            card.animate().alpha(0f).setDuration(120)
                    .withEndAction(() -> { try { if (dialog.isShowing()) dialog.dismiss(); } catch (Throwable ignored) {} }).start();
        }
    }
}
