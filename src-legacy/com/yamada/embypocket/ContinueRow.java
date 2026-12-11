package com.yamada.embypocket;

import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.ClipDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.*;
import java.util.Locale;
import org.json.JSONObject;

/** 观看页续播卡片：玻璃卡片容器 + 16:9 剧照 + 进度条 + 精简元信息 */
final class ContinueRow {
    private ContinueRow() {}

    static View make(Context c, Server s, JSONObject item, Runnable click, View.OnLongClickListener hold) {
        if (item == null) item = new JSONObject();
        Theme t = Theme.get();
        Glass.Panel shell = WatchViews.panel(c);
        LinearLayout row = new LinearLayout(c);
        row.setGravity(Gravity.CENTER_VERTICAL);
        int pad = Ui.dp(c, 10);
        row.setPadding(pad, pad, pad, pad);

        int width = Math.min(Ui.dp(c, 146), Math.round(c.getResources().getDisplayMetrics().widthPixels * .36f));
        FrameLayout thumb = new FrameLayout(c);
        thumb.setBackground(Ui.roundStroke(t.card, Ui.dp(c, 12), Math.max(1, Ui.dp(c, 0.7f)), Ui.alpha(Ui.TEXT, 0.08f)));
        thumb.setClipToOutline(true);
        row.addView(thumb, width, Math.round(width * 9f / 16));

        TextView placeholder = label(c, "▶", 18, t.textMute, 1);
        placeholder.setGravity(Gravity.CENTER);
        placeholder.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        thumb.addView(placeholder, -1, -1);

        ImageView image = new ImageView(c);
        image.setScaleType(ImageView.ScaleType.CENTER_CROP);
        thumb.addView(image, -1, -1);
        ResumeData.ImageRef ref = ResumeData.image(item);
        if (s != null && !ref.id.isEmpty()) {
            ImgLoader.load(EmbyApi.imageUrl(s, ref.id, ref.type, ref.tag, width), EmbyApi.headers(s, false), width, image);
        }

        long ticks = ResumeData.ticks(item), total = item.optLong("RunTimeTicks", 0);
        if (ticks > 0) {
            long sec = ticks / 10000000L;
            String stamp = sec >= 3600 ? String.format(Locale.ROOT, "%d:%02d:%02d", sec/3600, sec/60%60, sec%60)
                    : String.format(Locale.ROOT, "%d:%02d", sec/60, sec%60);
            int inset = Ui.dp(c, 6);
            TextView time = label(c, stamp, 10, 0xFFF3F5FA, 1);
            time.setTypeface(Typeface.DEFAULT_BOLD);
            time.setPadding(Ui.dp(c, 6), Ui.dp(c, 2), Ui.dp(c, 6), Ui.dp(c, 2));
            time.setBackground(Ui.round(0xA60D0E12, Ui.dp(c, 5)));
            FrameLayout.LayoutParams tp = new FrameLayout.LayoutParams(-2, -2, Gravity.RIGHT | Gravity.BOTTOM);
            tp.setMargins(inset, 0, inset, Ui.dp(c, total > 0 ? 10 : 6));
            thumb.addView(time, tp);
            if (total > 0) {
                int h = Ui.dp(c, 3);
                FrameLayout track = new FrameLayout(c);
                track.setBackgroundColor(0x44FFFFFF);
                FrameLayout.LayoutParams bp = new FrameLayout.LayoutParams(-1, h, Gravity.BOTTOM);
                thumb.addView(track, bp);
                View fill = new View(c);
                ClipDrawable progress = new ClipDrawable(Ui.round(Ui.ACCENT, 0), Gravity.LEFT, ClipDrawable.HORIZONTAL);
                fill.setBackground(progress);
                progress.setLevel(Math.round(10000 * ResumeData.fraction(item)));
                track.addView(fill, -1, -1);
            }
        }

        LinearLayout details = new LinearLayout(c);
        details.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams dp = new LinearLayout.LayoutParams(0, -2, 1);
        dp.leftMargin = Ui.dp(c, 12);
        row.addView(details, dp);

        String title = field(item, "SeriesName");
        if (title.isEmpty()) title = field(item, "Name");
        TextView heading = label(c, title.isEmpty() ? "未命名" : title, 15, t.text, 1);
        heading.setTypeface(Typeface.DEFAULT_BOLD);
        details.addView(heading);

        String sub = ResumeData.subtitle(item);
        if (!sub.isEmpty()) {
            addBelow(details, label(c, sub, 12, t.accentText, 1));
        }

        String meta = ServerLabels.displayName(s);
        double rating = item.optDouble("CommunityRating", Double.NaN);
        if (rating > 0 && rating <= 10) meta += String.format(Locale.ROOT, "  ·  ★ %.1f", rating);
        if (total > 0) meta += "  ·  " + Math.max(1L, Math.round(total / 600000000.0)) + "m";
        addBelow(details, label(c, meta, 11.5f, t.textDim, 1));

        shell.addView(row, new FrameLayout.LayoutParams(-1, -2));
        shell.setClickable(click != null);
        shell.setFocusable(click != null || hold != null);
        if (click != null) shell.setOnClickListener(v -> click.run());
        if (hold != null) shell.setOnLongClickListener(hold);
        return shell;
    }

    private static String field(JSONObject item, String key) {
        return item.isNull(key) ? "" : item.optString(key).trim();
    }

    private static void addBelow(LinearLayout parent, TextView text) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
        p.topMargin = Ui.dp(parent.getContext(), 4);
        parent.addView(text, p);
    }

    private static TextView label(Context c, String value, float sp, int color, int lines) {
        TextView text = new TextView(c);
        text.setText(value);
        text.setTextColor(color);
        text.setTextSize(sp);
        text.setIncludeFontPadding(false);
        text.setMaxLines(lines);
        text.setEllipsize(TextUtils.TruncateAt.END);
        return text;
    }
}
