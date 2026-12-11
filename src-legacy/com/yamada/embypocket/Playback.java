package com.yamada.embypocket;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Playback entry point for the native UI.
 *
 * This is the same resolution the WebView bridge used to do in
 * {@code NativeApi.play()}, lifted out so a plain Activity can call it without
 * going anywhere near the JSON bridge: PlaybackInfo first, static stream as a
 * fallback, then route through the local stream proxy so the token never
 * reaches the player, and finally start PlayerActivity.
 */
final class Playback {

    private Playback() {}

    /** Resolved stream for one item. */
    static final class Target {
        String url = "";
        String mediaSourceId = "";
        String playSessionId = "";
        String liveStreamId = "";
        String playMethod = "DirectStream";
        long runtimeTicks;
        String container = "mp4";
        /** Set when a Series/Folder was resolved to one of its children. */
        String itemId = "";
        /** True when this file's audio cannot be decoded here (AC-3 / E-AC-3 / DTS / TrueHD). */
        boolean audioUnsupported;
    }

    static Target resolve(Server s, String itemId, String mediaSourceId) {
        return resolve(s, itemId, mediaSourceId, 0);
    }

    static Target resolve(Server s, String itemId, String mediaSourceId, long startTicks) {
        Target t = new Target();
        t.mediaSourceId = mediaSourceId == null ? "" : mediaSourceId.trim();

        JSONObject pi = null;
        try { pi = EmbyApi.playbackInfo(s, itemId, t.mediaSourceId, startTicks); } catch (Exception ignored) {}
        JSONObject j = pi == null ? null : pi.optJSONObject("json");
        JSONArray sources = j == null ? null : j.optJSONArray("MediaSources");

        // ---- 1. what the server says it can hand us
        if (j != null) {
            // PlaybackInfo.PlaySessionId, never Sessions[].Id (different identifiers).
            t.playSessionId = j.optString("PlaySessionId", "");
        }
        if (sources != null && sources.length() == 0 && !t.mediaSourceId.isEmpty()) return t;
        if (sources != null && sources.length() > 0) {
            JSONObject src = selectSource(sources, t.mediaSourceId);
            if (src == null && !t.mediaSourceId.isEmpty()) return t;
            if (src != null) {
                t.liveStreamId = src.optString("LiveStreamId", "");
                t.runtimeTicks = src.optLong("RunTimeTicks", 0);
                Object sourceId = src.opt("Id");
                String id = sourceId instanceof String ? ((String) sourceId).trim() : t.mediaSourceId;
                if (!id.isEmpty()) t.mediaSourceId = id;
                // Decided from the server's own stream list, before a single frame is decoded.
                t.audioUnsupported = !AudioCaps.sourceAudioPlayable(src);
                String c = src.optString("Container", "");
                if (!c.isEmpty()) t.container = c;

                String transcode = src.optString("TranscodingUrl", "");
                // AC-3 / E-AC-3 / DTS / TrueHD: this phone has no decoder for it, so the
                // untouched file would start, show video, and either drop the audio track or
                // fail outright. Take the server's audio-only transcode instead - the video is
                // still copied, so this costs one audio encode and keeps seek behaviour.
                if (!AudioCaps.sourceAudioPlayable(src) && !transcode.isEmpty()) {
                    t.url = absolute(s, transcode);
                    t.playMethod = "Transcode";
                } else {
                    String direct = src.optString("DirectStreamUrl", "");
                    if (direct.isEmpty() && (t.container == null || t.container.isEmpty())) {
                        direct = "";
                    } else if (direct.isEmpty()) {
                        // Some builds omit DirectStreamUrl but still serve the original
                        // file at /videos/{id}/original.{container}.
                        direct = EmbyApi.url(s, "videos/" + itemId + "/original." + t.container,
                                "Static=true" + (t.mediaSourceId.isEmpty() ? "" : "&MediaSourceId=" + EmbyApi.enc(t.mediaSourceId)));
                    } else {
                        direct = absolute(s, direct);
                    }
                    t.url = direct;
                    if (!transcode.isEmpty() && src.has("SupportsDirectPlay") && src.has("SupportsDirectStream")
                            && !src.optBoolean("SupportsDirectPlay", false) && !src.optBoolean("SupportsDirectStream", false)) {
                        t.url = absolute(s, transcode);
                        t.playMethod = "Transcode";
                    }

                    // Transcoding is the last resort, not the first: it burns server CPU
                    // and loses the chapter/seek behaviour the direct stream has.
                    if (t.url.isEmpty() && !transcode.isEmpty()) {
                        t.url = absolute(s, transcode);
                        t.playMethod = "Transcode";
                    }
                }
            }
        }

        // ---- 2. no media source at all: a Series/Season/Folder has no file of its own
        if (t.url.isEmpty() && t.mediaSourceId.isEmpty()) {
            String child = firstPlayableChild(s, itemId);
            if (child != null && !child.isEmpty() && !child.equals(itemId)) {
                Target inner = resolve(s, child, "", 0);
                if (!inner.url.isEmpty()) {
                    if (inner.itemId == null || inner.itemId.isEmpty()) inner.itemId = child;
                    return inner;
                }
            }
        }

        // ---- 3. PlaybackInfo failed for a real file: ask the item for its container
        if (t.url.isEmpty()) {
            String c = t.container == null || t.container.isEmpty() ? itemContainer(s, itemId) : t.container;
            if (c != null && !c.isEmpty()) {
                t.container = c;
                t.url = EmbyApi.url(s, "videos/" + itemId + "/original." + c,
                        "Static=true" + (t.mediaSourceId.isEmpty() ? "" : "&MediaSourceId=" + EmbyApi.enc(t.mediaSourceId)));
            }
        }

        // ---- 4. classic static stream route
        if (t.url.isEmpty() && t.container != null && !t.container.isEmpty()) {
            t.url = EmbyApi.url(s, "Videos/" + itemId + "/stream." + t.container,
                    "Static=true" + (t.mediaSourceId.isEmpty() ? "" : "&MediaSourceId=" + EmbyApi.enc(t.mediaSourceId)));
        }
        if(t.playSessionId.isEmpty()) t.playSessionId=queryValue(t.url,"PlaySessionId");
        if (t.url != null && t.url.isEmpty()) t.url = "";
        return t;
    }

    /** No silent source switch: an explicit id either matches or returns null. */
    static JSONObject selectSource(JSONArray sources, String mediaSourceId) {
        if (sources == null) return null;
        String wanted = mediaSourceId == null ? "" : mediaSourceId.trim();
        for (int n = 0; n < sources.length(); n++) {
            JSONObject candidate = sources.optJSONObject(n);
            if (candidate == null) continue;
            Object value = candidate.opt("Id");
            String id = value instanceof String ? ((String) value).trim() : "";
            if (!id.isEmpty() && (wanted.isEmpty() || wanted.equals(id))) return candidate;
        }
        return null;
    }

    /** Some Emby builds put PlaySessionId only in DirectStreamUrl. */
    static String queryValue(String url,String wanted) {
        if(url==null) return "";
        int start=url.indexOf('?');
        if(start<0) return "";
        for(String part:url.substring(start+1).split("&")) {
            int equals=part.indexOf('=');
            if(equals>0&&part.substring(0,equals).equalsIgnoreCase(wanted)) {
                try{return java.net.URLDecoder.decode(part.substring(equals+1).split("#",2)[0],"UTF-8");}
                catch(Exception ignored){return "";}
            }
        }
        return "";
    }

    /** Emby returns DirectStreamUrl as a server-relative path; make it absolute and keyed. */
    private static String absolute(Server s, String value) {
        String v = value == null ? "" : value.trim();
        if (v.isEmpty()) return "";
        if (v.startsWith("http://") || v.startsWith("https://")) return withKey(s, v);
        // EmbyApi.base() 永远返回「不带 /emby」的根，所以这里统一：
        // 先剥掉路径里可能已经带的 /emby，再由 base 补回一个，避免出现 /emby/emby 或漏掉 /emby。
        String base = EmbyApi.base(s);
        String path = v.startsWith("/") ? v : "/" + v;
        String lowerPath = path.toLowerCase(java.util.Locale.US);
        if (lowerPath.startsWith("/emby/")) path = path.substring("/emby".length());
        return withKey(s, base + "/emby" + path);
    }

    private static String withKey(Server s, String url) {
        if (url == null || url.isEmpty()) return "";
        if (s == null || s.token == null || s.token.isEmpty()) return url;
        String u = url;
        if (!u.contains("api_key=")) u += (u.contains("?") ? "&" : "?") + "api_key=" + EmbyApi.enc(s.token);
        return u.replace("/emby/emby/", "/emby/");
    }

    /** Container of the item itself, used when PlaybackInfo gives us nothing. */
    private static String itemContainer(Server s, String itemId) {
        try {
            JSONObject detail = EmbyApi.itemDetail(s, itemId);
            JSONObject j = detail == null ? null : detail.optJSONObject("json");
            if (j == null) return "";
            String c = j.optString("Container", "");
            if (!c.isEmpty()) return c;
            JSONArray sources = j.optJSONArray("MediaSources");
            if (sources != null && sources.length() > 0) {
                JSONObject src = sources.optJSONObject(0);
                if (src != null) return src.optString("Container", "");
            }
        } catch (Exception ignored) {}
        return "";
    }

    /** First episode/video under a Series, Season or Folder; null when there is none. */
    static String firstPlayableChild(Server s, String itemId) {
        try {
            JSONObject r = EmbyApi.raw(s, "GET", "Items", "UserId=" + EmbyApi.enc(s.userId) + "&ParentId=" + EmbyApi.enc(itemId)
                    + "&Recursive=true&IncludeItemTypes=Episode,Movie,Video&Limit=1"
                    + "&SortBy=ParentIndexNumber,IndexNumber&SortOrder=Ascending"
                    + "&Fields=MediaSources", null, 20);
            JSONObject j = r == null ? null : r.optJSONObject("json");
            JSONArray items = j == null ? null : j.optJSONArray("Items");
            if (items != null && items.length() > 0) {
                JSONObject first = items.optJSONObject(0);
                if (first != null) return first.optString("Id", "");
            }
        } catch (Exception ignored) {}
        return null;
    }

    /**
     * Resolves and starts the built-in player for one item.
     *
     * @param startTicks resume position in Emby ticks (1/10,000,000 s), 0 to start over
     */
    static void start(final Activity act, final Server s, final String itemId, final String name,
                      final long startTicks) {
        start((Context) act, s, itemId, name, startTicks, "");
    }

    static void start(final Context context, final Server s, final String itemId, final String name,
                      final long startTicks) {
        start(context, s, itemId, name, startTicks, "");
    }

    /** Start the explicitly selected source; old callers continue to request the default source. */
    static void start(final Context context, final Server s, final String itemId, final String name,
                      final long startTicks, final String mediaSourceId) {
        start(context, s, itemId, name, startTicks, mediaSourceId, -1);
    }

    /** 详情页预选了版本与音轨时用这个重载：音轨按 MediaStream.Index 传递。 */
    static void start(final Context context, final Server s, final String itemId, final String name,
                      final long startTicks, final String mediaSourceId, final int audioStreamIndex) {
        if (context == null || s == null || itemId == null || itemId.isEmpty()) return;
        final long requestedMs = Math.max(0, startTicks) / 10000L;
        final Server account = EmbyApi.playbackServer(s);
        final Context application = context.getApplicationContext();
        final Context app = application == null ? context : application;
        new Thread(() -> {
            final Target t = resolve(account, itemId, mediaSourceId, Math.max(0, startTicks));
            final String realItemId = t.itemId == null || t.itemId.isEmpty() ? itemId : t.itemId;
            final long positionMs = realItemId.equals(itemId) ? requestedMs : 0;
            // PlayerActivity is the only reporting owner: resolution/failed launch creates no server session.

            // Built-in players get the real stream url: ExoPlayer/mpv already send
            // X-Emby-Authorization, and the local proxy adds a second loopback hop
            // that has to agree on port, host and grant before a single byte flows.
            // The proxy stays for "open in external player", where hiding the
            // api_key actually matters.
            // Serve through the loopback proxy when a preloaded head exists, so ExoPlayer and
            // mpv alike start from the bytes already on disk instead of the network.
            // Straight to the server: the player's own disk cache + preload manager handle
            // reuse, exactly like the reference client. No loopback hop in the play path.
            String playUrl = t.url;
            android.util.Log.i("EP_PLAY", "resolved item=" + realItemId + " msid=" + t.mediaSourceId);

            if (playUrl == null || playUrl.isEmpty()) {
                // Nothing playable came back -- almost always a Series/Folder id
                // rather than a movie or episode. Say so instead of opening a
                // player that instantly reports "ended" and closes itself.
                android.util.Log.e("EP_PLAY", "no stream url item=" + itemId + " msid=" + t.mediaSourceId);
                new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
                    try {
                        android.widget.Toast.makeText(app, "这一项没有可直接播放的视频文件",
                                android.widget.Toast.LENGTH_LONG).show();
                    } catch (Exception ignored) {}
                });
                return;
            }

            final String fUrl = playUrl;
            final String fMsId = t.mediaSourceId;
            final String fAuth = authHeader(account);
            // Post through the application context with NEW_TASK: the caller may
            // already be finishing (auto-advance / next-episode), and an
            // Activity context cannot start an activity after onDestroy.
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
                try {
                    Intent i = PlayerActivity.intent(app, account, realItemId, name, fUrl, fMsId,
                            positionMs, fAuth, "", "");
                    i.putExtra(PlayerActivity.EXTRA_PLAY_SESSION_ID, t.playSessionId);
                    i.putExtra(PlayerActivity.EXTRA_LIVE_STREAM_ID, t.liveStreamId);
                    i.putExtra(PlayerActivity.EXTRA_PLAY_METHOD, t.playMethod);
                    if (t.audioUnsupported) i.putExtra(PlayerActivity.EXTRA_AUDIO_UNSUPPORTED, true);
                    i.putExtra(PlayerActivity.EXTRA_RUNTIME_TICKS, t.runtimeTicks);
                    if (audioStreamIndex >= 0) i.putExtra(PlayerActivity.EXTRA_AUDIO_INDEX, audioStreamIndex);
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    app.startActivity(i);
                } catch (Exception ignored) {}
            });
        }, "play-resolve").start();
    }

    private static String authHeader(Server s) {
        try { return EmbyApi.authHeader(s); } catch (Throwable t) { return ""; }
    }

    /** Container guess for the proxy's content type; mirrors MainActivity.guessMime. */
    static String guessMime(String url) {
        String u = url == null ? "" : url.toLowerCase();
        int q = u.indexOf('?');
        if (q >= 0) u = u.substring(0, q);
        if (u.endsWith(".m3u8")) return "application/x-mpegURL";
        if (u.endsWith(".mpd")) return "application/dash+xml";
        if (u.endsWith(".mkv")) return "video/x-matroska";
        if (u.endsWith(".webm")) return "video/webm";
        if (u.endsWith(".mov")) return "video/quicktime";
        if (u.endsWith(".avi")) return "video/x-msvideo";
        if (u.endsWith(".ts")) return "video/mp2t";
        return "video/mp4";
    }
}
