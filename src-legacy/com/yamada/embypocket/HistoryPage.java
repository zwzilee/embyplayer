package com.yamada.embypocket;

import android.content.Context;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 播放记录 — every server's resume shelf, kept apart.
 *
 * The user's requirement was explicit: do NOT aggregate the servers into one list. Each
 * server gets its own block: its name top-left, then that server's watch records in a
 * horizontally scrollable rail. Tapping the header collapses or expands the block.
 *
 * Why a dedicated page instead of reusing WatchPage: WatchPage deliberately shows only the
 * *active* server (one resume call, one shelf, cheap to rebuild on every tab entry). Showing
 * every server means N calls, N caches and N independent failure states, which is a
 * different shape of screen, not a parameter of the old one.
 *
 * Data model per server, mirroring the rest of the app:
 *   cache first  -> the last good reply is painted immediately;
 *   live second  -> a background reply replaces that one block only.
 * A server that fails keeps its cached block instead of blanking the page, and one broken
 * server never stops the others from rendering.
 */
final class HistoryPage extends LinearLayout {

    interface Host {
        Context ctx();
        Store store();
        void openItem(String serverId, String itemId, String name);
    }

    private static final int LIMIT = 24;

    private final Host host;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final LinearLayout column;

    /** One entry per server, keyed by server id, so a late reply lands in the right block. */
    private final Map<String, Group> groups = new LinkedHashMap<>();
    private int loadToken;

    HistoryPage(Host host) {
        super(host.ctx());
        this.host = host;
        setOrientation(LinearLayout.VERTICAL);
        UiStyle.role(this, "history");

        column = new LinearLayout(host.ctx());
        column.setOrientation(LinearLayout.VERTICAL);
        addView(column, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        UiStyle.role(column, "history.column");
        applyStyle();
    }

    void applyStyle() {
        for (Group g : groups.values()) g.applyStyle();
    }

    // ------------------------------------------------------------------ load

    /** Called on every entry. Cheap when the cache already covers every server. */
    void reload() {
        applyStyle();
        final int token = ++loadToken;
        List<Server> servers = host.store().servers();

        column.removeAllViews();
        groups.clear();

        if (servers.isEmpty()) {
            column.addView(emptyState("还没有配置服务器",
                    "请到服务器页右上角添加"), pageParams(true));
            return;
        }

        // A one-line summary of what this page actually loaded. Without it, a page that
        // shows a single block is ambiguous: is that one server configured, or did the
        // list collapse? The count makes the difference visible at a glance.
        column.addView(summary(servers.size()), summaryParams());

        Group first = null;
        for (int i = 0; i < servers.size(); i++) {
            Server s = servers.get(i);
            Group g = new Group(s);
            // Key by id, but never let a blank/duplicate id collapse two servers into one
            // block: a colliding key would make the second server's reply land in the
            // first one's rail, which reads exactly like "only the active server shows".
            String key = keyOf(s, i);
            groups.put(key, g);
            column.addView(g.root, pageParams(first == null));
            if (first == null) first = g;

            JSONObject cached = cacheOf(s);
            JSONObject cachedResume = cached == null ? null : cached.optJSONObject("resume");
            if (cachedResume != null) g.render(itemsOf(cachedResume), false);
            else g.render(null, false);

            if (s.token == null || s.token.isEmpty()) {
                g.markNeedsLogin();
                continue;
            }
            loadServer(g, s, key, token);
        }
    }

    /** Stable per-block key: the server id when it is unique, else id + ordinal. */
    private String keyOf(Server s, int index) {
        String id = s == null || s.id == null ? "" : s.id;
        if (!id.isEmpty() && !groups.containsKey(id)) return id;
        return (id.isEmpty() ? "server" : id) + "#" + index;
    }

    private void loadServer(final Group g, final Server s, final String key, final int token) {
        new Thread(() -> {
            JSONObject resp = null;
            try { resp = EmbyApi.resume(s, LIMIT); } catch (Exception ignored) {}
            final JSONObject fresh = ResumeData.valid(resp) ? resp : null;
            if (fresh != null) {
                try { HomeCache.mergeWrite(host.ctx(), s, fresh, null, null); } catch (Exception ignored) {}
            }
            ui.post(() -> {
                if (token != loadToken) return;
                Group target = groups.get(key);
                if (target == null) return;
                if (fresh == null) { target.markFailed(); return; }   // keep the cache
                target.render(itemsOf(fresh), true);
            });
        }, "history-" + s.id).start();
    }

    private JSONObject cacheOf(Server s) {
        try { return HomeCache.read(host.ctx(), s); } catch (Throwable ignored) { return null; }
    }

    private static List<JSONObject> itemsOf(JSONObject resp) {
        List<JSONObject> out = new ArrayList<>();
        if (resp == null) return out;
        JSONObject json = resp.optJSONObject("json");
        if (json == null) return out;
        JSONArray a = json.optJSONArray("Items");
        if (a == null) return out;
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            if (o != null && !o.optString("Id", "").isEmpty()) out.add(o);
        }
        return out;
    }

    // ------------------------------------------------------------- geometry

    private LinearLayout.LayoutParams pageParams(boolean first) {
        int pad = Math.max(0, Ui.pagePad(host.ctx()));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = pad;
        lp.rightMargin = pad;
        lp.topMargin = first ? Ui.gap(host.ctx(), 12) : Ui.gap(host.ctx(), 14);
        return lp;
    }

    private LinearLayout.LayoutParams summaryParams() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        int pad = Math.max(0, Ui.pagePad(host.ctx()));
        lp.leftMargin = pad;
        lp.rightMargin = pad;
        lp.topMargin = Ui.gap(host.ctx(), 10);
        return lp;
    }

    /** "全部 3 个服务器的播放记录" — proves the page is not following the active server. */
    private View summary(int serverCount) {
        TextView t = new TextView(host.ctx());
        t.setText("全部 " + serverCount + " 个服务器的播放记录");
        t.setTextColor(Ui.TEXT_MUTE);
        t.setTextSize(11.5f);
        t.setSingleLine(true);
        t.setTextAlignment(View.TEXT_ALIGNMENT_VIEW_START);
        UiStyle.role(t, "history.summary");
        return t;
    }

    private View emptyState(String text, String hint) {
        LinearLayout box = new LinearLayout(host.ctx());
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        box.setPadding(0, Ui.gap(host.ctx(), 70), 0, Ui.gap(host.ctx(), 40));
        TextView t = new TextView(host.ctx());
        t.setText(text);
        t.setTextColor(Ui.TEXT_DIM);
        t.setTextSize(13.5f);
        t.setGravity(Gravity.CENTER);
        box.addView(t);
        if (hint != null && !hint.isEmpty()) {
            TextView h = new TextView(host.ctx());
            h.setText(hint);
            h.setTextColor(Ui.TEXT_MUTE);
            h.setTextSize(12f);
            h.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.topMargin = Ui.gap(host.ctx(), 10);
            box.addView(h, lp);
        }
        UiStyle.protect(box);
        return box;
    }

    // ---------------------------------------------------------------- group

    /** One server: header row (name, count, chevron) + horizontally scrollable rail. */
    private final class Group {
        final Server server;
        final LinearLayout root;
        final LinearLayout header;
        final TextView title;
        final TextView count;
        final android.widget.FrameLayout railHost;
        final Chevron chevron;
        HorizontalScrollView rail;
        LinearLayout strip;
        boolean expanded = true;
        boolean needsLogin, failed;
        private int renderedSignature;

        Group(Server server) {
            this.server = server;
            Context c = host.ctx();

            root = new LinearLayout(c);
            root.setOrientation(LinearLayout.VERTICAL);
            UiStyle.role(root, "history.group");

            header = new LinearLayout(c);
            header.setOrientation(LinearLayout.HORIZONTAL);
            header.setGravity(Gravity.CENTER_VERTICAL);
            header.setClickable(true);
            header.setFocusable(true);
            UiStyle.role(header, "history.header");

            title = new TextView(c);
            title.setText(ServerLabels.displayName(server));
            title.setTextColor(Ui.TEXT);
            title.setTextSize(15f);
            title.setTypeface(null, Typeface.BOLD);
            title.setSingleLine(true);
            title.setEllipsize(TextUtils.TruncateAt.END);
            UiStyle.role(title, "history.serverName");
            header.addView(title, new LinearLayout.LayoutParams(0,
                    LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

            count = new TextView(c);
            count.setTextColor(Ui.TEXT_MUTE);
            count.setTextSize(11.5f);
            count.setSingleLine(true);
            count.setGravity(Gravity.CENTER_VERTICAL);
            UiStyle.role(count, "history.count");
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            clp.leftMargin = Ui.gap(c, 8);
            header.addView(count, clp);

            // The disclosure arrow is a Drawable, so it needs an ImageView host.
            chevron = new Chevron(c);
            ImageView chevronView = new ImageView(c);
            chevronView.setImageDrawable(chevron);
            chevronView.setScaleType(ImageView.ScaleType.FIT_CENTER);
            chevronView.setContentDescription("展开或折叠");
            LinearLayout.LayoutParams vlp = new LinearLayout.LayoutParams(Ui.dp(c, 16), Ui.dp(c, 16));
            vlp.leftMargin = Ui.gap(c, 4);
            header.addView(chevronView, vlp);

            root.addView(header, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(c, 26)));

            railHost = new android.widget.FrameLayout(c);
            UiStyle.role(railHost, "history.railHost");
            LinearLayout.LayoutParams rhp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            rhp.topMargin = Ui.gap(c, 6);
            root.addView(railHost, rhp);

            header.setOnClickListener(v -> {
                if (Theme.get().style.haptic)
                    v.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP);
                setExpanded(!expanded, true);
            });
            header.setContentDescription(ServerLabels.displayName(server) + "，播放记录，点击折叠或展开");
        }

        void applyStyle() {
            if (title != null) title.setTextColor(Ui.TEXT);
            if (count != null) count.setTextColor(Ui.TEXT_MUTE);
            if (chevron != null) chevron.setInk(Ui.TEXT_MUTE);
        }

        void setExpanded(boolean next, boolean animate) {
            expanded = next;
            railHost.setVisibility(next ? View.VISIBLE : View.GONE);
            chevron.setOpen(next);
            header.setContentDescription(ServerLabels.displayName(server)
                    + "，播放记录，" + (next ? "点击折叠" : "点击展开"));
        }

        void markNeedsLogin() {
            needsLogin = true;
            renderHint("这个服务器还没有登录");
        }

        void markFailed() {
            failed = true;
            if (strip == null || strip.getChildCount() == 0) renderHint("暂时取不到播放记录");
        }

        private void renderHint(String text) {
            Context c = host.ctx();
            if (rail != null) railHost.removeAllViews();
            rail = null;
            strip = null;
            TextView t = new TextView(c);
            t.setText(text);
            t.setTextColor(Ui.TEXT_MUTE);
            t.setTextSize(12f);
            t.setPadding(0, Ui.gap(c, 4), 0, Ui.gap(c, 4));
            count.setText("");
            railHost.removeAllViews();
            railHost.addView(t, new android.widget.FrameLayout.LayoutParams(-1, -2));
            UiStyle.role(t, "history.caption");
        }

        /** Paints one server's shelf. Signature-guarded so a no-op refresh does no work. */
        void render(List<JSONObject> items, boolean live) {
            Context c = host.ctx();
            List<JSONObject> rows = items == null ? new ArrayList<>() : items;

            StringBuilder sig = new StringBuilder(live ? "L" : "C");
            for (JSONObject it : rows) {
                JSONObject ud = it.optJSONObject("UserData");
                sig.append(it.optString("Id", "")).append(':')
                   .append(ud == null ? 0L : ud.optLong("PlaybackPositionTicks", 0L)).append(',');
            }
            int signature = sig.toString().hashCode();
            if (signature == renderedSignature && strip != null) return;
            renderedSignature = signature;
            failed = false;

            count.setText(rows.isEmpty() ? "" : rows.size() + " 条");

            if (rows.isEmpty()) {
                railHost.removeAllViews();
                rail = null;
                strip = null;
                TextView t = new TextView(c);
                t.setText(needsLogin ? "这个服务器还没有登录" : "这个服务器还没有观看记录");
                t.setTextColor(Ui.TEXT_MUTE);
                t.setTextSize(12f);
                t.setPadding(0, Ui.gap(c, 4), 0, Ui.gap(c, 4));
                railHost.addView(t, new android.widget.FrameLayout.LayoutParams(-1, -2));
                UiStyle.role(t, "history.caption");
                return;
            }

            // Reuse the rail/strip across renders so a live reply does not scroll the
            // block back to its start under the user's finger.
            if (rail == null) {
                rail = new HorizontalScrollView(c);
                rail.setHorizontalScrollBarEnabled(false);
                rail.setClipToPadding(false);
                strip = new LinearLayout(c);
                strip.setOrientation(LinearLayout.HORIZONTAL);
                rail.addView(strip, new android.widget.FrameLayout.LayoutParams(
                        android.widget.FrameLayout.LayoutParams.WRAP_CONTENT,
                        android.widget.FrameLayout.LayoutParams.WRAP_CONTENT));
                railHost.removeAllViews();
                railHost.addView(rail, new android.widget.FrameLayout.LayoutParams(-1, -2));
                UiStyle.role(rail, "history.rail");
            }
            strip.removeAllViews();

            int width = Ui.dp(c, 124);
            int gap = Ui.gap(c, 9);
            for (int i = 0; i < rows.size(); i++) {
                View card = card(rows.get(i), width);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        width, LinearLayout.LayoutParams.WRAP_CONTENT);
                if (i > 0) lp.leftMargin = gap;
                strip.addView(card, lp);
            }
            // Trailing slack so the last card is not glued to the screen edge.
            //
            // Height must be an explicit 1dp, never WRAP_CONTENT: inside a horizontal
            // LinearLayout an empty View with WRAP_CONTENT height measures to the whole
            // available height, which stretched this rail into ~a full screen of blank
            // space and pushed every following server block out of sight.
            View tail = new View(c);
            strip.addView(tail, new LinearLayout.LayoutParams(Ui.dp(c, 3), Math.max(1, Ui.dp(c, 1))));
            railHost.setVisibility(expanded ? View.VISIBLE : View.GONE);
        }

        private View card(final JSONObject item, int width) {
            Context c = host.ctx();
            final String id = item.optString("Id", "");

            LinearLayout card = new LinearLayout(c);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setClickable(true);
            card.setFocusable(true);

            android.widget.FrameLayout picture = new android.widget.FrameLayout(c);
            picture.setBackground(Ui.round(Ui.CARD, Ui.dp(c, Theme.get().style.cardRadius * 0.8f)));
            picture.setClipToOutline(true);
            card.addView(picture, new LinearLayout.LayoutParams(width, Math.round(width * 9f / 16f)));

            ImageView image = new ImageView(c);
            image.setScaleType(ImageView.ScaleType.CENTER_CROP);
            picture.addView(image, new android.widget.FrameLayout.LayoutParams(-1, -1));

            ResumeData.ImageRef ref = ResumeData.image(item);
            Map<String, String> headers = new LinkedHashMap<>();
            try { headers.put("X-Emby-Authorization", EmbyApi.authHeader(server)); } catch (Exception ignored) {}
            if (ref.tag != null && !ref.tag.isEmpty()) {
                ImgLoader.load(EmbyApi.imageUrl(server, ref.id, ref.type, ref.tag, 480), headers, width, image);
            }

            float pct = ResumeData.fraction(item);
            if (pct > 0f) {
                android.widget.FrameLayout track = new android.widget.FrameLayout(c);
                track.setBackgroundColor(0x55FFFFFF);
                final View fill = new View(c);
                fill.setBackgroundColor(Ui.ACCENT);
                track.addView(fill, new android.widget.FrameLayout.LayoutParams(0, -1));
                picture.addView(track, new android.widget.FrameLayout.LayoutParams(-1, Ui.dp(c, 3), Gravity.BOTTOM));
                track.post(() -> {
                    android.widget.FrameLayout.LayoutParams p =
                            (android.widget.FrameLayout.LayoutParams) fill.getLayoutParams();
                    p.width = Math.round(track.getWidth() * Math.max(0f, Math.min(1f, pct)));
                    fill.setLayoutParams(p);
                });
            }

            TextView name = new TextView(c);
            name.setText(ResumeData.title(item));
            name.setTextColor(Ui.TEXT);
            name.setTextSize(12.5f);
            name.setTypeface(null, Typeface.BOLD);
            name.setSingleLine(true);
            name.setEllipsize(TextUtils.TruncateAt.END);
            UiStyle.role(name, "history.title");
            LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(-1, -2);
            nlp.topMargin = Ui.gap(c, 6);
            card.addView(name, nlp);

            TextView meta = new TextView(c);
            meta.setText(ResumeData.subtitle(item));
            meta.setTextColor(Ui.TEXT_DIM);
            meta.setTextSize(11f);
            meta.setSingleLine(true);
            meta.setEllipsize(TextUtils.TruncateAt.END);
            UiStyle.role(meta, "history.caption");
            LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(-1, -2);
            mlp.topMargin = Ui.gap(c, 2);
            card.addView(meta, mlp);

            card.setContentDescription(ResumeData.title(item) + "，" + ResumeData.subtitle(item)
                    + "，来自 " + ServerLabels.displayName(server));
            /*
             * Tap opens the detail page, not the player.
             *
             * Playing straight from here was both wrong and slow: Playback.start() spawns a
             * worker that resolves the playable stream against the server first, so the
             * player appeared seconds after the tap with no feedback in between. Opening the
             * detail page is a plain startActivity - instant - and it is where the source,
             * episode and track can actually be chosen.
             */
            card.setOnClickListener(v -> {
                // Immediate tactile confirmation: the detail page is a synchronous
                // startActivity, but the first frame still has to load a backdrop, and a
                // tap that produces nothing for 300ms reads as "broken".
                v.setPressed(false);
                if (Theme.get().style.haptic)
                    v.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP);
                host.openItem(server.id, id, ResumeData.title(item));
            });
            return card;
        }
    }

    /** Tiny disclosure arrow; ink follows the theme so it never freezes on one palette. */
    private static final class Chevron extends android.graphics.drawable.Drawable {
        private final android.graphics.Paint ink =
                new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        private final android.graphics.Path path = new android.graphics.Path();
        private boolean open = true;

        Chevron(Context c) {
            ink.setStyle(android.graphics.Paint.Style.STROKE);
            ink.setStrokeWidth(1.9f);
            ink.setStrokeCap(android.graphics.Paint.Cap.ROUND);
            ink.setStrokeJoin(android.graphics.Paint.Join.ROUND);
            setInk(Ui.TEXT_MUTE);
            setOpen(true);
        }

        void setInk(int color) { ink.setColor(color); invalidateSelf(); }

        void setOpen(boolean value) {
            if (open == value && !path.isEmpty()) return;
            open = value;
            path.reset();
            // 24-unit viewport, pointing down when open, right when collapsed.
            if (value) { path.moveTo(6f, 9.5f); path.lineTo(12f, 15.5f); path.lineTo(18f, 9.5f); }
            else { path.moveTo(9.5f, 6f); path.lineTo(15.5f, 12f); path.lineTo(9.5f, 18f); }
            invalidateSelf();
        }

        @Override public void draw(android.graphics.Canvas canvas) {
            android.graphics.Rect b = getBounds();
            if (b.isEmpty()) return;
            int save = canvas.save();
            canvas.translate(b.left, b.top);
            canvas.scale(b.width() / 24f, b.height() / 24f);
            canvas.drawPath(path, ink);
            canvas.restoreToCount(save);
        }

        @Override public void setAlpha(int alpha) { ink.setAlpha(alpha); invalidateSelf(); }
        @Override public void setColorFilter(android.graphics.ColorFilter filter) {
            ink.setColorFilter(filter); invalidateSelf();
        }
        @Override public int getOpacity() { return android.graphics.PixelFormat.TRANSLUCENT; }
    }
}