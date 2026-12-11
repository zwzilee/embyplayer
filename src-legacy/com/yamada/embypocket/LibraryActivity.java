package com.yamada.embypocket;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewGroup.LayoutParams;
import android.widget.FrameLayout;
import android.widget.GridLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Library grid: one Emby library (or a folder) as a poster grid, paged on scroll. */
public class LibraryActivity extends Activity {

    private static final String E_SERVER   = "server_id";
    private static final String E_LIBRARY  = "library_id";
    private static final String E_NAME     = "name";

    private Store store;
    private Server server;
    private String libraryId;
    private String title;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private LinearLayout grid;
    private TextView footNote;
    private int startIndex = 0;
    private boolean loading = false;
    private boolean done = false;
    private int loadToken = 0;
    private ScrollView scroll;
    private WallpaperView wallpaper;
    /** Transparent when the theme has a wallpaper - the same rule the home page uses. */
    private int pageTone(){return Ui.hasWallpaper()?android.graphics.Color.TRANSPARENT:Ui.BG;}
    private final List<JSONObject> loadedItems = new ArrayList<>();
    private LinearLayout headerRow;
    private String geometryKey = "";
    private long styledRevision = -1;

    private void applyLayoutStyle() {
        if (grid == null) return;
        StyleTokens style = Theme.get().style;
        int pad = Math.max(0, Ui.pagePad(this));
        grid.setPadding(pad, Ui.gap(this, 14), pad, 0);
        if (headerRow != null) headerRow.setPadding(pad, Ui.gap(this, 10), pad, Ui.gap(this, 10));
        String key = style.gridColumns + ":" + style.pagePadding + ":" + style.cardGap
                + ":" + style.spacingScale + ":" + style.posterAspect + ":" + style.showPosterTitles;
        if (!key.equals(geometryKey)) {
            geometryKey = key;
            renderGrid();
        }
        UiStyle.applyTree(scroll, "library");
        styledRevision = Theme.revision();
    }

    private int columns() {
        int available = getResources().getDisplayMetrics().widthPixels
                - 2 * Math.max(Ui.dp(this, 14), Ui.pagePad(this))
                - 2 * LayoutConfig.sideInset(this, getResources().getDisplayMetrics().widthPixels);
        int fallback = Math.max(1, Math.min(8, Theme.get().style.gridColumns));
        return LayoutConfig.gridColumns(this, available, LayoutConfig.isTablet(this) ? 150 : 118, fallback);
    }

    /** Count items, not row Views: pagination remains correct for every column count. */
    private void renderGrid() {
        grid.removeAllViews();
        renderedCount = 0;
        lastRow = null;
        appendGrid();
        if (done) padLastRow();
    }

    /**
     * Add only the items that are not on screen yet.
     *
     * Rebuilding the whole grid on every page used to discard every ImageView, so
     * all posters were requested again while the pool was still busy with the
     * previous batch - the visible tiles flashed and stayed empty. Appending keeps
     * the already-loaded views (and their bitmaps) untouched.
     */
    private void appendGrid() {
        int columns = columns();
        for (int i = renderedCount; i < loadedItems.size(); i++) {
            if (lastRow == null || lastRow.getChildCount() >= columns) {
                lastRow = new LinearLayout(this);
                lastRow.setOrientation(LinearLayout.HORIZONTAL);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
                lp.topMargin = Ui.gap(this, Theme.get().style.cardGap);
                grid.addView(lastRow, lp);
            }
            lastRow.addView(tile(loadedItems.get(i)), cellParams(lastRow.getChildCount()));
        }
        renderedCount = loadedItems.size();
        UiStyle.applyTree(grid, "library");
    }

    /** Only the very last row is padded, and only once nothing else is coming. */
    private void padLastRow() {
        int columns = columns();
        if (lastRow == null) return;
        while (lastRow.getChildCount() < columns)
            lastRow.addView(new View(this), cellParams(lastRow.getChildCount()));
    }

    static void open(Context ctx, String serverId, String libraryId, String name) {
        Intent i = new Intent(ctx, LibraryActivity.class);
        i.putExtra(E_SERVER, serverId);
        i.putExtra(E_LIBRARY, libraryId);
        i.putExtra(E_NAME, name == null ? "" : name);
        ctx.startActivity(i);
    }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        store = PocketApp.store();
        server = store.server(getIntent().getStringExtra(E_SERVER));
        libraryId = getIntent().getStringExtra(E_LIBRARY);
        title = getIntent().getStringExtra(E_NAME);

        FrameLayout host = new FrameLayout(this);
        host.setBackgroundColor(pageTone());
        wallpaper = new WallpaperView(this);
        host.addView(wallpaper, new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT,
                LayoutParams.MATCH_PARENT));
        wallpaper.sync();
        GlassButton.bindScene(this, wallpaper);

        scroll = new ScrollView(this);
        scroll.setBackgroundColor(pageTone());
        scroll.setFillViewport(true);
        UiStyle.role(scroll, "library");
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(col, new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        col.addView(header(title));
        grid = new LinearLayout(this);
        grid.setOrientation(LinearLayout.VERTICAL);
        int hPad = Math.max(Ui.dp(this, 14), Ui.pagePad(this))
                + LayoutConfig.sideInset(this, getResources().getDisplayMetrics().widthPixels);
        grid.setPadding(hPad, Ui.dp(this, 12), hPad, 0);
        col.addView(grid);

        footNote = new TextView(this);
        footNote.setTextColor(Ui.TEXT_MUTE);
        footNote.setTextSize(12);
        UiStyle.role(footNote, "library.caption");
        footNote.setGravity(Gravity.CENTER);
        footNote.setPadding(0, Ui.dp(this, 22), 0, Ui.dp(this, 40));
        col.addView(footNote);

        scroll.setOnScrollChangeListener((v, x, y, ox, oy) -> {
            View child = scroll.getChildAt(0);
            if (child == null) return;
            if (y + scroll.getHeight() >= child.getHeight() - Ui.dp(this, 320)) loadMore();
        });

        host.addView(scroll, new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT,
                LayoutParams.MATCH_PARENT));
        setContentView(host);
        applyInsets();
        applyLayoutStyle();
        scroll.getViewTreeObserver().addOnGlobalLayoutListener(() -> {
            if (!isFinishing() && styledRevision != Theme.revision()) applyLayoutStyle();
        });
        loadMore();
    }

    private View header(String text) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        int hPad = Math.max(Ui.dp(this, 16), Ui.pagePad(this));
        row.setPadding(hPad, Ui.dp(this, 14), hPad, Ui.dp(this, 10));

        // No in-page back chip: the system back key and gesture already leave this list,
        // and the floating circle only covered the first poster.
        TextView t = new TextView(this);
        t.setText(text == null || text.isEmpty() ? "媒体库" : text);
        t.setTextColor(Ui.TEXT);
        t.setTextSize(22);
        t.setTypeface(null, Typeface.BOLD);
        UiStyle.role(t, "library.title");
        t.setMaxLines(1);
        t.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f);
        row.addView(t, lp);
        headerRow = row;
        return row;
    }

    private void applyInsets() {
        getWindow().setStatusBarColor(android.graphics.Color.TRANSPARENT);
        getWindow().setNavigationBarColor(android.graphics.Color.TRANSPARENT);
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION | Ui.systemBarIconFlags(this));
        getWindow().getDecorView().setOnApplyWindowInsetsListener((v, insets) -> {
            int top = android.os.Build.VERSION.SDK_INT >= 30
                    ? insets.getInsets(android.view.WindowInsets.Type.systemBars()).top
                    : insets.getSystemWindowInsetTop();
            int bottom = android.os.Build.VERSION.SDK_INT >= 30
                    ? insets.getInsets(android.view.WindowInsets.Type.systemBars()).bottom
                    : insets.getSystemWindowInsetBottom();
            scroll.setPadding(0, top, 0, bottom);
            return insets;
        });
    }

    private void loadMore() {
        if (loading || done || server == null) return;
        loading = true;
        final int token = loadToken;
        final int from = startIndex;
        if (from == 0) footNote.setText("正在读取…");

        new Thread(() -> {
            JSONObject resp = null;
            try {
                // One level only: a library's children are Series/Movies. Recursive
                // here returned every Season/Episode in the library (77k rows on
                // this server), and those tiles cannot be played from a detail page.
                resp = EmbyApi.items(server, libraryId, "", 60, from, "SortName", null,
                        "UserData,PrimaryImageAspectRatio,ProductionYear,RunTimeTicks,SeriesName,IndexNumber",
                        false, "Ascending");
                // Some servers wrap every movie in its own same-named folder, so the
                // first level is nothing but empty shells. When that happens, fall
                // back to a recursive query restricted to playable types.
                if (from == 0) nested = onlyFolders(resp);
                if (nested) {
                    JSONObject deep = EmbyApi.items(server, libraryId,
                            "Movie,Series,Video,BoxSet", 60, from, "SortName", null,
                            "UserData,PrimaryImageAspectRatio,ProductionYear,RunTimeTicks,SeriesName,IndexNumber",
                            true, "Ascending");
                    // 只在真有片子时才采信：纯剧集库递归后可能一个 Series 都没有，
                    // 那就退回原来的文件夹列表，至少能点进去。
                    if (deep != null && deep.optBoolean("ok", false) && deepCount(deep) > 0) resp = deep;
                }
            } catch (Exception ignored) {}
            final JSONObject r = resp;
            ui.post(() -> {
                if (token != loadToken) return;
                loading = false;
                apply(r, from);
            });
        }, "lib-load").start();
    }


    private static int deepCount(JSONObject resp) {
        JSONObject json = resp == null ? null : resp.optJSONObject("json");
        return json == null ? 0 : json.optInt("TotalRecordCount", 0);
    }

    /**
     * True when every returned row is a folder shell, i.e. the library nests each
     * title in its own directory. IsFolder is asked for on purpose: it is the
     * server's own containment flag and does not depend on the item's type name.
     */
    private static boolean onlyFolders(JSONObject resp) {
        if (resp == null || !resp.optBoolean("ok", false)) return false;
        JSONObject json = resp.optJSONObject("json");
        JSONArray arr = json == null ? null : json.optJSONArray("Items");
        if (arr == null || arr.length() == 0) return false;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null || !o.optBoolean("IsFolder", false)) return false;
        }
        return true;
    }

    private void apply(JSONObject resp, int from) {
        List<JSONObject> items = new ArrayList<>();
        JSONObject j = resp == null ? null : resp.optJSONObject("json");
        JSONArray a = j == null ? null : j.optJSONArray("Items");
        if (a != null) {
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.optJSONObject(i);
                if (o != null) items.add(o);
            }
        }
        total = j == null ? total : j.optInt("TotalRecordCount", total);

        if (from == 0 && items.isEmpty()) {
            footNote.setText("这个库里还没有内容");
            done = true;
            return;
        }
        if (items.isEmpty()) { done = true; footNote.setText("没有更多了"); return; }

        startIndex = from + items.size();
        if (total > 0 && startIndex >= total) done = true;

        loadedItems.addAll(items);
        appendGrid();
        if (done) padLastRow();
        footNote.setText(done ? "没有更多了" : "");
        // 不再在这里连锁拉下一页：以前一进库就把整库几百条全请求一遍，
        // 边拉边重建网格，封面全被冲掉。滚动到底部会自然触发。
        if (!done && grid.getChildCount() == 0) loadMore();
    }

    private int total = 0;
    /** This library nests every title in its own folder; the deep query is then paged too. */
    private boolean nested = false;

    private int renderedCount = 0;
    private LinearLayout lastRow;

    private LinearLayout.LayoutParams cellParams(int slot) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f);
        int gap = Ui.gap(this, Theme.get().style.cardGap);
        lp.leftMargin = slot == 0 ? 0 : gap / 2;
        lp.rightMargin = slot == columns() - 1 ? 0 : gap - gap / 2;
        return lp;
    }

    private View tile(final JSONObject it) {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);

        final String id = it.optString("Id", "");
        final String name = HomePage.displayTitle(it);

        FrameLayout box = new FrameLayout(this);
        box.setBackground(Ui.roundStroke(Ui.CARD, Ui.dp(this, Theme.get().style.cardRadius), Math.max(1, Ui.dp(this, 0.7f)), Ui.alpha(Ui.TEXT, 0.08f)));
        UiStyle.role(box, "library.poster");
        box.setClipToOutline(true);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, Ui.dp(this, 156));
        box.setLayoutParams(blp);
        box.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            float ratio = Theme.get().style.posterAspect;
            if (Float.isNaN(ratio) || Float.isInfinite(ratio)) ratio = 1.5f;
            int width = r - l;
            int height = Math.max(1, Math.round(width * Math.max(.5f, Math.min(2.5f, ratio))));
            if (width > 0 && box.getLayoutParams().height != height) {
                ViewGroup.LayoutParams params = box.getLayoutParams();
                params.height = height;
                box.setLayoutParams(params);
            }
        });

        ImageView img = new ImageView(this);
        img.setScaleType(ImageView.ScaleType.CENTER_CROP);
        box.addView(img, new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        String tag = tagOf(it, "Primary");
        if (tag.isEmpty()) tag = tagOf(it, "Thumb");
        if (!tag.isEmpty()) {
            boolean primary = !tagOf(it, "Primary").isEmpty();
            Map<String, String> h = new LinkedHashMap<>();
            try { h.put("X-Emby-Authorization", EmbyApi.authHeader(server)); } catch (Exception ignored) {}
            ImgLoader.load(EmbyApi.imageUrl(server, id, primary ? "Primary" : "Thumb", tag, 400), h, 0, img);
        }

        JSONObject ud = it.optJSONObject("UserData");
        long played = ud == null ? 0 : ud.optLong("PlaybackPositionTicks", 0);
        long totalTicks = it.optLong("RunTimeTicks", 0);
        if (played > 0 && totalTicks > 0) {
            View fill = new View(this);
            fill.setBackgroundColor(Ui.ACCENT);
            FrameLayout track = new FrameLayout(this);
            track.setBackgroundColor(0x33FFFFFF);
            track.addView(fill, new FrameLayout.LayoutParams(0, LayoutParams.MATCH_PARENT));
            FrameLayout.LayoutParams tlp = new FrameLayout.LayoutParams(
                    LayoutParams.MATCH_PARENT, Ui.dp(this, 3));
            tlp.gravity = Gravity.BOTTOM;
            box.addView(track, tlp);
            final float pct = (float) (played * 100.0 / totalTicks);
            track.post(() -> {
                FrameLayout.LayoutParams p = (FrameLayout.LayoutParams) fill.getLayoutParams();
                p.width = Math.round(track.getWidth() * (pct / 100f));
                fill.setLayoutParams(p);
            });
        }

        box.setOnClickListener(v -> DetailActivity.open(this, server.id, id, name));
        col.addView(box);

        TextView t = new TextView(this);
        t.setText(name);
        t.setTextColor(Ui.TEXT);
        t.setTextSize(12);
        UiStyle.role(t, "library.caption");
        t.setVisibility(Theme.get().style.showPosterTitles ? View.VISIBLE : View.GONE);
        t.setMaxLines(2);
        t.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        tlp.topMargin = Ui.dp(this, 6);
        col.addView(t, tlp);
        return col;
    }

    private static String tagOf(JSONObject it, String type) {
        JSONObject tags = it.optJSONObject("ImageTags");
        return tags == null ? "" : tags.optString(type, "");
    }
}
