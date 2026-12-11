package com.yamada.embypocket;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Left-hand navigation rail for television. One vertical column, D-pad first:
 * every row is a 64dp focus target whose only feedback is an accent ring plus a
 * 3dp accent bar, so the eye lands on the focused row and not on a fill colour.
 * The current page keeps an accent label; everything else stays dim.
 */
final class TvNavRail extends LinearLayout {

    interface Host {
        String tvCurrent();

        String tvLabel(int index);

        void tvPick(String id);

        void tvSearch();
    }

    static final String[] IDS = { "home", "watch", "servers", "settings" };

    /** 外部（Activity）按 tab 取行：启动焦点、返回键回栏都靠它。 */
    View rowFor(String id) {
        for (int i = 0; i < IDS.length; i++) if (IDS[i].equals(id) && i < rows.size()) return rows.get(i);
        return null;
    }
    static final int WIDTH_DP = 128;

    private final Host host;
    private final LinearLayout column;
    private final java.util.List<View> rows = new java.util.ArrayList<>();
    private final java.util.List<ImageView> icons = new java.util.ArrayList<>();
    private final java.util.List<TextView> labels = new java.util.ArrayList<>();
    private final java.util.List<View> bars = new java.util.ArrayList<>();

    TvNavRail(Context c, Host host) {
        super(c);
        this.host = host;
        setOrientation(VERTICAL);
        setBackground(railFill());
        setPadding(Ui.dp(c, 9), Ui.dp(c, 92), Ui.dp(c, 9), Ui.dp(c, 26));

        column = new LinearLayout(c);
        column.setOrientation(VERTICAL);
        addView(column, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        for (int i = 0; i < IDS.length; i++) addRow(i);

        View spacer = new View(c);
        addView(spacer, new LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f));

        LinearLayout search = newRow(c);
        ImageView searchIcon = new ImageView(c);
        searchIcon.setImageDrawable(new LucideNavGlyph(LucideNavGlyph.SEARCH, 1.8f));
        search.addView(searchIcon, new LinearLayout.LayoutParams(Ui.dp(c, 26), Ui.dp(c, 26)));
        TextView searchLabel = new TextView(c);
        searchLabel.setText("搜索");
        searchLabel.setTextSize(13f);
        searchLabel.setSingleLine(true);
        search.addView(searchLabel, labelParams(c));
        search.setOnClickListener(v -> {
            if (!v.isClickable()) return;
            v.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP);
            host.tvSearch();
        });
        LayoutParams slp = new LayoutParams(LayoutParams.MATCH_PARENT, Ui.dp(c, 64));
        addView(search, slp);
        rows.add(search);
        icons.add(searchIcon);
        labels.add(searchLabel);
        bars.add(null);

        sync();
    }

    private void addRow(int index) {
        final Context c = getContext();
        LinearLayout row = newRow(c);
        View bar = new View(c);
        GradientDrawable barFill = new GradientDrawable();
        barFill.setColor(Ui.ACCENT);
        barFill.setCornerRadius(Ui.dp(c, 1.5f));
        bar.setBackground(barFill);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(Ui.dp(c, 3), Ui.dp(c, 26));
        blp.rightMargin = Ui.dp(c, 11);
        row.addView(bar, blp);
        ImageView icon = new ImageView(c);
        icon.setImageDrawable(new LucideNavGlyph(index, 1.8f));
        row.addView(icon, new LinearLayout.LayoutParams(Ui.dp(c, 26), Ui.dp(c, 26)));
        TextView label = new TextView(c);
        label.setTextSize(13f);
        label.setSingleLine(true);
        label.setEllipsize(android.text.TextUtils.TruncateAt.END);
        row.addView(label, labelParams(c));
        final String id = IDS[index];
        row.setOnClickListener(v -> {
            if (!v.isClickable()) return;
            v.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP);
            host.tvPick(id);
        });
        LayoutParams lp = new LayoutParams(LayoutParams.MATCH_PARENT, Ui.dp(c, 64));
        lp.bottomMargin = Ui.dp(c, 4);
        column.addView(row, lp);
        rows.add(row);
        icons.add(icon);
        labels.add(label);
        bars.add(bar);
    }

    private LinearLayout newRow(Context c) {
        LinearLayout row = new LinearLayout(c);
        row.setOrientation(HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, 0, Ui.dp(c, 6), 0);
        row.setFocusable(true);
        row.setFocusableInTouchMode(false);
        row.setBackground(Ui.focusRing(0x00000000, Ui.ACCENT, Ui.dp(c, 12), Ui.dp(c, 2)));
        return row;
    }

    private static LinearLayout.LayoutParams labelParams(Context c) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f);
        lp.leftMargin = Ui.dp(c, 12);
        return lp;
    }

    private static GradientDrawable railFill() {
        GradientDrawable base = new GradientDrawable();
        base.setColor(0xF20A0D12);
        base.setCornerRadius(0f);
        return base;
    }

    /** Re-reads the current tab and repaints every row. */
    void sync() {
        Context c = getContext();
        String now = host.tvCurrent();
        for (int i = 0; i < rows.size(); i++) {
            boolean isTab = i < IDS.length;
            boolean selected = isTab && IDS[i].equals(now);
            int color = selected ? Ui.ACCENT : Ui.TEXT_DIM;
            labels.get(i).setText(isTab ? host.tvLabel(i) : "搜索");
            labels.get(i).setTextColor(color);
            icons.get(i).setColorFilter(color);
            View bar = bars.get(i);
            if (bar != null) bar.setVisibility(selected ? View.VISIBLE : View.INVISIBLE);
        }
    }
}
