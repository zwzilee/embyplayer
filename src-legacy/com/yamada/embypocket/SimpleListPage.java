package com.yamada.embypocket;

import android.content.Context;
import android.graphics.Typeface;
import android.view.Gravity;
import android.view.ViewGroup.LayoutParams;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** Placeholder page for tabs that have not been ported yet. Keeps the chrome honest. */
final class SimpleListPage extends ScrollView {

    private TextView heading, message;

    void applyStyle() {
        setBackgroundColor(Ui.veil());
        int pad = Math.max(0, Ui.pagePad(getContext()));
        if (heading != null) heading.setPadding(pad, Ui.gap(getContext(), 16), pad, Ui.gap(getContext(), 8));
        if (message != null) message.setPadding(pad, Ui.gap(getContext(), 80), pad, 0);
        UiStyle.applyTree(this, "app");
    }

    SimpleListPage(Context ctx, String title, String note) {
        super(ctx);
        setBackgroundColor(Ui.veil());
        setFillViewport(true);

        LinearLayout root = new LinearLayout(ctx);
        root.setOrientation(LinearLayout.VERTICAL);
        addView(root, new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        TextView t = new TextView(ctx);
        t.setText(title);
        t.setTextColor(Ui.TEXT);
        t.setTextSize(19);
        t.setTypeface(null, Typeface.BOLD);
        t.setPadding(Ui.dp(ctx, 17), Ui.dp(ctx, 16), Ui.dp(ctx, 17), Ui.dp(ctx, 8));
        root.addView(t);

        TextView n = new TextView(ctx);
        n.setText(note);
        n.setTextColor(Ui.TEXT_MUTE);
        n.setTextSize(13);
        n.setGravity(Gravity.CENTER);
        n.setPadding(Ui.dp(ctx, 24), Ui.dp(ctx, 80), Ui.dp(ctx, 24), 0);
        root.addView(n);
        heading = t;
        message = n;
        UiStyle.role(this, "favorites");
        UiStyle.role(t, "title");
        UiStyle.role(n, "caption");
        applyStyle();
    }
}
