package com.yamada.embypocket;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Color;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.List;

/**
 * 采集模块管理：加一个 JS 地址、刷新它的元数据、删掉。
 *
 * <p>页面只做管理，不负责放片——模块能抓到什么、怎么播，由模块自己那套流程决定，
 * 这里不去猜它的接口。
 */
public class ModulesActivity extends Activity {

    private FrameLayout host;
    private ScrollView scroll;
    private LinearLayout list;
    private TextView hint;

    private int dp(float v) { return Ui.dp(this, v); }

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        UiStyle.observe(this);
        host = new FrameLayout(this);
        host.setBackgroundColor(Ui.BG);
        setContentView(host);
        build();
        Tv.install(this);
        getWindow().getDecorView().post(() -> {
            Tv.install(this);
            Tv.focusFirst(scroll);
        });
    }

    @Override protected void onResume() {
        super.onResume();
        refreshList();
    }

    private TextView text(String value, float size, int color, boolean bold) {
        TextView v = new TextView(this);
        v.setText(value);
        v.setTextColor(color);
        v.setTextSize(size * Math.max(.85f, Math.min(1.35f, Theme.get().style.fontScale)));
        v.setTypeface(UiStyle.typeface(this, bold));
        v.setIncludeFontPadding(false);
        return v;
    }

    private void build() {
        scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setClipToPadding(false);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        int pad = Ui.pagePad(this);
        col.setPadding(pad, dp(28), pad, dp(40));
        scroll.addView(col, new FrameLayout.LayoutParams(-1, -2));

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = text("采集模块", 26, Ui.TEXT, true);
        head.addView(title, new LinearLayout.LayoutParams(0, -2, 1f));
        TextView add = pill("＋ 添加模块", true);
        add.setOnClickListener(v -> askUrl());
        head.addView(add, new LinearLayout.LayoutParams(-2, dp(46)));
        col.addView(head, new LinearLayout.LayoutParams(-1, -2));

        hint = text("模块是一段 JS：用 Widget.http 抓页面，用 $(html) 走选择器，"
                + "自己把标题写进 Widget.metadata。这里只把它跑起来，不替它决定片源。",
                13, Ui.TEXT_DIM, false);
        hint.setLineSpacing(dp(5), 1f);
        LinearLayout.LayoutParams hp = new LinearLayout.LayoutParams(-1, -2);
        hp.topMargin = dp(12);
        hp.bottomMargin = dp(18);
        col.addView(hint, hp);

        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        col.addView(list, new LinearLayout.LayoutParams(-1, -2));

        host.addView(scroll, new FrameLayout.LayoutParams(-1, -1));
    }

    private TextView pill(String label, boolean accent) {
        TextView v = text(label, 15, accent ? Ui.BG : Ui.TEXT, true);
        v.setGravity(Gravity.CENTER);
        v.setPadding(dp(20), 0, dp(20), 0);
        v.setBackground(Ui.round(accent ? Ui.ACCENT : Ui.BG_ELEV, dp(23)));
        v.setFocusable(true);
        Ui.tvFocus(v, LayoutConfig.isTv(this));
        return v;
    }

    private void refreshList() {
        if (list == null) return;
        list.removeAllViews();
        List<ModuleStore.Item> items = ModuleStore.list(this);
        if (items.isEmpty()) {
            TextView empty = text("还没有模块。点右上角「添加模块」，粘一个 .js 地址进来。", 15, Ui.TEXT_DIM, false);
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(0, dp(60), 0, dp(60));
            list.addView(empty, new LinearLayout.LayoutParams(-1, -2));
            return;
        }
        for (ModuleStore.Item it : items) list.addView(card(it));
    }

    private View card(final ModuleStore.Item item) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(Ui.round(Ui.CARD, dp(16)));
        card.setPadding(dp(20), dp(18), dp(20), dp(16));

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout info = new LinearLayout(this);
        info.setOrientation(LinearLayout.VERTICAL);
        TextView name = text(item.label(), 17, Ui.TEXT, true);
        info.addView(name, new LinearLayout.LayoutParams(-1, -2));
        String meta = (item.version == null || item.version.isEmpty() ? "" : "v" + item.version + "　")
                + (item.checkedAt > 0 ? "已读取" : "未读取");
        TextView sub = text(meta, 12, Ui.TEXT_DIM, false);
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(-1, -2);
        sp.topMargin = dp(5);
        info.addView(sub, sp);
        row.addView(info, new LinearLayout.LayoutParams(0, -2, 1f));

        TextView reload = pill("刷新", false);
        reload.setOnClickListener(v -> reload(item));
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-2, dp(42));
        rlp.leftMargin = dp(10);
        row.addView(reload, rlp);

        TextView del = pill("删除", false);
        del.setOnClickListener(v -> confirmDelete(item));
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(-2, dp(42));
        dlp.leftMargin = dp(8);
        row.addView(del, dlp);

        card.addView(row, new LinearLayout.LayoutParams(-1, -2));

        if (item.description != null && !item.description.isEmpty()) {
            TextView desc = text(item.description, 12, Ui.TEXT_DIM, false);
            desc.setMaxLines(2);
            desc.setLineSpacing(dp(4), 1f);
            LinearLayout.LayoutParams dp2 = new LinearLayout.LayoutParams(-1, -2);
            dp2.topMargin = dp(8);
            card.addView(desc, dp2);
        }

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.bottomMargin = dp(12);
        card.setLayoutParams(lp);
        return card;
    }

    private void reload(final ModuleStore.Item item) {
        Toast.makeText(this, "正在读取 " + item.label() + " …", Toast.LENGTH_SHORT).show();
        ModuleRunner.fetch(this, item, (rec, error) -> {
            if (error != null) {
                Toast.makeText(this, "读取失败：" + error, Toast.LENGTH_LONG).show();
                return;
            }
            ModuleStore.upsert(this, rec);
            refreshList();
            Toast.makeText(this, "已读取：" + rec.label(), Toast.LENGTH_SHORT).show();
        });
    }

    private void askUrl() {
        EditText input = new EditText(this);
        input.setHint("https://…/module.js");
        input.setSingleLine(true);
        input.setTextColor(Ui.TEXT);
        input.setHintTextColor(Ui.alpha(Ui.TEXT, 0.45f));
        input.setPadding(dp(16), dp(12), dp(16), dp(12));
        input.setBackground(Ui.round(Ui.BG_ELEV, dp(12)));

        new AlertDialog.Builder(this)
                .setTitle("添加模块")
                .setView(input)
                .setPositiveButton("读取", (d, w) -> {
                    String url = input.getText() == null ? "" : input.getText().toString().trim();
                    if (url.isEmpty()) return;
                    if (ModuleStore.hasUrl(this, url)) {
                        Toast.makeText(this, "这个地址已经在列表里了", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    ModuleStore.Item it = new ModuleStore.Item();
                    it.url = url;
                    it.name = "";
                    ModuleRunner.fetch(this, it, (rec, error) -> {
                        if (error != null) {
                            Toast.makeText(this, "读取失败：" + error, Toast.LENGTH_LONG).show();
                            return;
                        }
                        ModuleStore.upsert(this, rec);
                        refreshList();
                    });
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void confirmDelete(final ModuleStore.Item item) {
        new AlertDialog.Builder(this)
                .setTitle("删除模块")
                .setMessage("确定删掉「" + item.label() + "」？")
                .setPositiveButton("删除", (d, w) -> {
                    ModuleStore.remove(this, item.id);
                    refreshList();
                })
                .setNegativeButton("取消", null)
                .show();
    }
}
