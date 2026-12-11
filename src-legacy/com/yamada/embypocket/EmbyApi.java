package com.yamada.embypocket;

import java.util.*;
import org.json.*;

/**
 * Emby REST client.
 * All calls take an explicit {@link Server} record so multiple accounts can coexist.
 */
public final class EmbyApi {

    public static final String CLIENT = "BaiPiaoPlayer";
    public static final String USER_AGENT = "BaiPiaoPlayer";
    public static final String VERSION = "1.0.0";
    public static final String DEVICE = "Android";

    private EmbyApi() {}

    /** Stable per-server device id, emby expects a hex string. */
    public static String deviceId(String seed) {
        return Util.md5("EmbyPocket|" + seed);
    }

    public static String authHeader(Server s) {
        String id = s.deviceId == null || s.deviceId.isEmpty() ? deviceId(s.url + s.username) : s.deviceId;
        String tpl = "MediaBrowser Client=\"%s\", Device=\"%s\", DeviceId=\"%s\", Version=\"%s\"";
        String base = String.format(Locale.US, tpl, PlaybackUa.client(), PlaybackUa.device(), id, PlaybackUa.version());
        if (s.token != null && !s.token.isEmpty()) {
            base += ", Token=\"" + s.token + "\"";
        }
        return base;
    }

    public static Map<String, String> headers(Server s, boolean json) {
        Map<String, String> h = new LinkedHashMap<>();
        h.put("X-Emby-Authorization", authHeader(s));
        if (s.token != null && !s.token.isEmpty()) {
            h.put("X-Emby-Token", s.token);
        }
        h.put("User-Agent",PlaybackUa.current());
        h.put("Accept", "application/json");
        if (json) h.put("Content-Type", "application/json; charset=utf-8");
        return h;
    }

    public static String base(Server s) {
        String u = s == null ? "" : s.root();
        if (u.isEmpty()) return u;
        // users paste anything: /web/index.html, /emby/, trailing slashes, ?query, #hash
        int cut = u.length();
        int qm = u.indexOf('?'); if (qm >= 0 && qm < cut) cut = qm;
        int hm = u.indexOf('#'); if (hm >= 0 && hm < cut) cut = hm;
        u = u.substring(0, cut);
        u = u.replaceAll("/+$", "");
        String lower = u.toLowerCase(Locale.US);
        // strip a trailing emby client route: /web/index.html, /web, /emby, /emby/
        String[] tails = {"/web/index.html", "/web/index.htm", "/web", "/emby"};
        for (String t : tails) {
            if (lower.endsWith(t)) {
                u = u.substring(0, u.length() - t.length());
                lower = u.toLowerCase(Locale.US);
                break;
            }
        }
        u = u.replaceAll("/+$", "");
        // always keep scheme+host intact even if the user pasted just a host
        if (!u.contains("://")) u = "http://" + u;
        return u;
    }

    /** Builds an absolute emby API url; adds api_key automatically. */
    public static String url(Server s, String path, String query) {
        StringBuilder sb = new StringBuilder(base(s)).append("/emby/");
        String p = path == null ? "" : path;
        while (p.startsWith("/")) p = p.substring(1);
        sb.append(p);
        LinkedHashMap<String, String> q = new LinkedHashMap<>();
        if (query != null && !query.isEmpty()) {
            for (String part : query.split("&")) {
                if (part.isEmpty()) continue;
                int i = part.indexOf('=');
                if (i < 0) q.put(part, "");
                else q.put(part.substring(0, i), part.substring(i + 1));
            }
        }
        if (s.token != null && !s.token.isEmpty() && !q.containsKey("api_key")) {
            q.put("api_key", s.token);
        }
        if (!q.isEmpty()) {
            sb.append('?');
            boolean first = true;
            for (Map.Entry<String, String> e : q.entrySet()) {
                if (!first) sb.append('&');
                first = false;
                sb.append(e.getKey()).append('=').append(e.getValue());
            }
        }
        return sb.toString();
    }

    // ---------------------------------------------------------------- auth

    /** POST /Users/AuthenticateByName. Returns {ok, token, user{...}} */
    public static JSONObject login(Server s, String username, String password) {
        JSONObject out = new JSONObject();
        try {
            JSONObject body = new JSONObject();
            body.put("Username", username);
            body.put("Pw", password);
            String u = base(s) + "/emby/Users/AuthenticateByName";
            Util.Resp r = Util.fetch("POST", u, headers(s, true), body.toString(), 15, 20, 8 * 1024 * 1024, s.insecure);
            out.put("status", r.status);
            if (r.error != null) {
                out.put("ok", false);
                out.put("error", r.error);
                return out;
            }
            JSONObject j = r.json();
            if (r.status >= 200 && r.status < 300) {
                String token = j.optString("AccessToken", "");
                JSONObject user = j.optJSONObject("User");
                out.put("ok", !token.isEmpty());
                out.put("token", token);
                if (user != null) out.put("user", user);
                out.put("server_id", j.optString("ServerId", ""));
                // persist onto the model: every later call derives api_key from s.token
                if (!token.isEmpty()) {
                    s.token = token;
                    s.username = username;
                    String sid = j.optString("ServerId", "");
                    if (!sid.isEmpty()) s.serverId = sid;
                    if (user != null) {
                        s.userId = user.optString("Id", s.userId);
                        JSONObject pol = user.optJSONObject("Policy");
                        if (pol != null) s.isAdmin = pol.optBoolean("IsAdministrator", false);
                    }
                    if (s.name == null || s.name.isEmpty()) s.name = base(s);
                }
            } else {
                out.put("ok", false);
                out.put("error", j.optString("Message", "HTTP " + r.status));
            }
        } catch (Throwable t) {
            try { out.put("ok", false); out.put("error", String.valueOf(t)); } catch (Exception ignored) {}
        }
        return out;
    }

    /** GET /System/Info/Public — no token needed, used for the "test" button. */
    public static JSONObject publicInfo(String serverUrl) {
        Server tmp = new Server();
        tmp.url = serverUrl;
        JSONObject out = new JSONObject();
        try {
            Util.Resp r = Util.get(base(tmp) + "/emby/System/Info/Public", headers(tmp, false));
            out.put("status", r.status);
            out.put("ok", r.ok());
            if (r.error != null) out.put("error", r.error);
            else {
                JSONObject j = r.json();
                out.put("server_name", j.optString("ServerName", ""));
                out.put("version", j.optString("Version", ""));
                out.put("id", j.optString("Id", ""));
            }
        } catch (Throwable t) {
            try { out.put("ok", false); out.put("error", String.valueOf(t)); } catch (Exception ignored) {}
        }
        return out;
    }

    // --------------------------------------------------------------- query

    public static JSONObject raw(Server s, String method, String path, String query, String body, int timeoutSec) {
        JSONObject out = new JSONObject();
        try {
            String u = url(s, path, query);
            Util.Resp r = timeoutSec > 0
                    ? Util.fetch(method, u, headers(s, true), body, 15, timeoutSec, 24 * 1024 * 1024, s.insecure)
                    : Util.fetch(method, u, headers(s, true), body, 15, 20, 24 * 1024 * 1024, s.insecure);
            out.put("status", r.status);
            out.put("ok", r.ok());
            if (r.error != null) out.put("error", r.error);
            String b = r.body;
            if (b != null && !b.isEmpty()) {
                if (b.charAt(0) == '{') out.put("json", Util.obj(b));
                else if (b.charAt(0) == '[') out.put("json", new JSONObject().put("Items", new JSONArray(b)));
                else out.put("text", b);
            }
            out.put("final_url", r.finalUrl);
        } catch (Throwable t) {
            try { out.put("ok", false); out.put("error", String.valueOf(t)); } catch (Exception ignored) {}
        }
        return out;
    }

    /** Views (libraries) for the signed-in user. */
    public static JSONObject views(Server s) {
        return raw(s, "GET", "Users/" + enc(s.userId) + "/Views", null, null, 20);
    }

    /** Recursive items list, newest first (feeds the home shelves). */
    public static JSONObject items(Server s, String parentId, String types, int limit, int startIndex,
                                   String sortBy, String searchTerm, String fields) {
        return items(s, parentId, types, limit, startIndex, sortBy, searchTerm, fields, true, "Descending");
    }

    /**
     * Items list.
     *
     * @param recursive false browses one folder level only - a library's own
     *                  children are Series/Movies, recursively it is every
     *                  Season and Episode under them (thousands, all unplayable
     *                  as tiles). Folder browsing must pass false.
     */
    public static JSONObject items(Server s, String parentId, String types, int limit, int startIndex,
                                   String sortBy, String searchTerm, String fields,
                                   boolean recursive, String sortOrder) {
        StringBuilder q = new StringBuilder();
        q.append(recursive ? "Recursive=true" : "Recursive=false");
        if (parentId != null && !parentId.isEmpty()) q.append("&ParentId=").append(enc(parentId));
        if (types != null && !types.isEmpty()) q.append("&IncludeItemTypes=").append(enc(types));
        if (searchTerm != null && !searchTerm.isEmpty()) q.append("&SearchTerm=").append(enc(searchTerm));
        q.append("&SortBy=").append(enc(sortBy == null ? "DateCreated" : sortBy));
        q.append("&SortOrder=").append("Ascending".equalsIgnoreCase(sortOrder) ? "Ascending" : "Descending");
        if (limit > 0) q.append("&Limit=").append(limit);
        if (startIndex > 0) q.append("&StartIndex=").append(startIndex);
        q.append("&ImageTypeLimit=1&EnableImageTypes=Primary,Backdrop,Thumb,Logo");
        q.append("&Fields=").append(enc(fields == null
                ? "PrimaryImageAspectRatio,ProductionYear,RunTimeTicks,UserData,Overview,MediaSources,Path,SeriesName,IndexNumber,ParentIndexNumber,CommunityRating"
                : fields));
        return raw(s, "GET", "Users/" + enc(s.userId) + "/Items", q.toString(), null, 30);
    }

    /** Direct children of one folder, in the folder's own order (series, season, box set). */
    public static JSONObject children(Server s, String parentId, String types, int limit) {
        return items(s, parentId, types, limit, 0, "ParentIndexNumber,IndexNumber", null,
                "UserData,PrimaryImageAspectRatio,RunTimeTicks,ProductionYear,Container,IndexNumber,ParentIndexNumber,SeriesName",
                false, "Ascending");
    }

    /** Resume / next-up rows. */
    public static JSONObject resume(Server s, int limit) {
        // The image tag fields are not optional: ResumeData.image() resolves every poster
        // from ImageTags / BackdropImageTags / ParentThumbImageTag / SeriesPrimaryImageTag.
        // Without them every shelf card renders as a black rectangle, and only servers whose
        // cache happened to be written by an older build still had artwork.
        return raw(s, "GET", "Users/" + enc(s.userId) + "/Items/Resume",
                "Limit=" + limit + "&MediaTypes=Video"
                        + "&Fields=UserData,PrimaryImageAspectRatio,RunTimeTicks,ProductionYear,"
                        + "SeriesName,SeriesId,IndexNumber,ParentIndexNumber,DateLastMediaAdded,"
                        + "Type,Name,Overview,CommunityRating,Genres,ParentId,"
                        + "ImageTags,BackdropImageTags,ParentBackdropItemId,ParentBackdropImageTags,"
                        + "ParentThumbItemId,ParentThumbImageTag,ParentPrimaryImageItemId,"
                        + "ParentPrimaryImageTag,ParentPrimaryImageAspectRatio,"
                        + "SeriesPrimaryImageTag,SeriesThumbImageTag"
                        + "&EnableImages=true&EnableImageTypes=Primary,Backdrop,Thumb",
                null, 20);
    }

    public static JSONObject latest(Server s, String parentId, int limit) {
        String q = "Limit=" + limit + "&Fields=UserData,PrimaryImageAspectRatio,ProductionYear";
        if (parentId != null && !parentId.isEmpty()) q = "ParentId=" + enc(parentId) + "&" + q;
        return raw(s, "GET", "Users/" + enc(s.userId) + "/Items/Latest", q, null, 20);
    }

    public static JSONObject itemDetail(Server s, String itemId) {
        return raw(s, "GET", "Users/" + enc(s.userId) + "/Items/" + enc(itemId),
                "Fields=MediaSources,MediaStreams,Overview,People,UserData,Path,Container,Size,ProductionYear,RunTimeTicks,Genres,Taglines,Chapters,RemoteTrailers,LocalTrailerCount,SeriesId,SeriesName,SeasonName,IndexNumber,ParentIndexNumber,ParentId,ProviderIds,SeriesProviderIds,ExternalUrls,ImageTags,BackdropImageTags,PrimaryImageAspectRatio,ParentBackdropItemId,ParentBackdropImageTags,ParentLogoItemId,ParentLogoImageTag,ParentPrimaryImageItemId,ParentPrimaryImageAspectRatio,ParentPrimaryImageTag,SeriesPrimaryImageTag,ParentThumbItemId,ParentThumbImageTag", null, 20);
    }

    /** Server-computed similarities only; never substitute arbitrary library items. */
    public static JSONObject similarItems(Server s, String itemId, int limit) {
        return raw(s, "GET", "Items/" + enc(itemId) + "/Similar",
                "UserId=" + enc(s.userId) + "&Limit=" + Math.max(1, limit)
                        + "&Fields=PrimaryImageAspectRatio,ProductionYear,UserData,Overview,ProviderIds", null, 20);
    }

    /** GET /Items/{id}/Images returns a raw array; raw() exposes it as json.Items. */
    public static JSONObject itemImages(Server s, String itemId) {
        return raw(s, "GET", "Items/" + enc(itemId) + "/Images", null, null, 20);
    }

    public static JSONObject seasons(Server s, String seriesId) {
        return raw(s, "GET", "Shows/" + enc(seriesId) + "/Seasons",
                "UserId=" + enc(s.userId) + "&Fields=UserData,PrimaryImageAspectRatio", null, 20);
    }

    public static JSONObject episodes(Server s, String seriesId, String seasonId) {
        String q = "UserId=" + enc(s.userId) + "&EnableImages=true&EnableUserData=true"
                + "&Fields=UserData,PrimaryImageAspectRatio,Overview,PremiereDate,RunTimeTicks,SeriesId,IndexNumber,ParentIndexNumber,ImageTags,BackdropImageTags";
        if (seasonId != null && !seasonId.isEmpty()) q += "&SeasonId=" + enc(seasonId);
        return raw(s, "GET", "Shows/" + enc(seriesId) + "/Episodes", q, null, 25);
    }

    /** PlaybackInfo — authoritative media source list (direct play / transcode). */
    public static JSONObject playbackInfo(Server s, String itemId, String mediaSourceId) {
        return playbackInfo(s, itemId, mediaSourceId, 0);
    }

    public static JSONObject playbackInfo(Server s, String itemId, String mediaSourceId, long startTicks) {
        String query = "UserId=" + enc(s.userId);
        if (mediaSourceId != null && !mediaSourceId.isEmpty()) query += "&MediaSourceId=" + enc(mediaSourceId);
        return raw(s, "POST", "Items/" + enc(itemId) + "/PlaybackInfo", query,
                buildPlaybackBody(s.userId, mediaSourceId, startTicks), 30);
    }

    static String buildPlaybackBody(String userId, String mediaSourceId, long startTicks) {
        try {
            JSONObject deviceProfile = new JSONObject();
            JSONArray directPlay = new JSONArray();
            String[][] containers = {
                    {"mp4", "video/mp4"}, {"mkv", "video/x-matroska"}, {"webm", "video/webm"},
                    {"avi", "video/x-msvideo"}, {"ts", "video/mp2t"}, {"m4v", "video/mp4"},
                    {"mov", "video/quicktime"}, {"flv", "video/x-flv"}, {"wmv", "video/x-ms-wmv"},
                    {"mpg", "video/mpeg"}, {"m2ts", "video/mp2t"}
            };
            // Join with a literal: JSONArray.join(String) only exists from API 26, and this
            // app supports API 24, where it would throw NoSuchMethodError at playback time.
            final String vcodecList = "h264,hevc,vp8,vp9,av1,mpeg4,mpeg2video,vc1";
            final String acodecList = AudioCaps.directPlayCodecs();
            for (String[] c : containers) {
                JSONObject cp = new JSONObject();
                cp.put("Type", "Video");
                cp.put("Container", c[0]);
                cp.put("VideoCodec", vcodecList);
                cp.put("AudioCodec", acodecList);
                directPlay.put(cp);
            }
            deviceProfile.put("MaxStreamingBitrate", 120000000);
            deviceProfile.put("DirectPlayProfiles", directPlay);
            JSONArray transcode = new JSONArray();
            // HLS first: the progressive mkv remux answers every request with 200 and no
            // Accept-Ranges, so seeking inside it silently fails. HLS segments seek properly.
            for (String proto : new String[]{"hls", "http"}) {
                JSONObject tp = new JSONObject();
                tp.put("Type", "Video");
                tp.put("Container", "hls".equals(proto) ? "ts" : "mkv");
                tp.put("Protocol", proto);
                tp.put("Context", "Streaming");
                tp.put("VideoCodec", "h264,hevc");
                tp.put("AudioCodec", AudioCaps.transcodeTarget());
                tp.put("MaxAudioChannels", "6");
                tp.put("CopyTimestamps", true);
                transcode.put(tp);
            }
            deviceProfile.put("TranscodingProfiles", transcode);
            deviceProfile.put("Name", PlaybackUa.client());

            JSONObject body = new JSONObject();
            body.put("DeviceProfile", deviceProfile);
            body.put("UserId", userId == null ? "" : userId);
            if (mediaSourceId != null && !mediaSourceId.isEmpty()) body.put("MediaSourceId", mediaSourceId);
            body.put("StartTimeTicks", Math.max(0, startTicks));
            body.put("IsPlayback", true);
            body.put("AutoOpenLiveStream", true);
            body.put("MaxStreamingBitrate", 120000000);
            return body.toString();
        } catch (Exception e) {
            return "{}";
        }
    }

    /** Direct-play url for a media source, falling back to the generic stream endpoint. */
    public static String directStreamUrl(Server s, JSONObject source, String itemId, String container) {
        String msid = source == null ? "" : source.optString("Id", "");
        String direct = source == null ? "" : source.optString("DirectStreamUrl", "");
        if (!direct.isEmpty()) return abs(s, direct, msid);
        String path = source == null ? "" : source.optString("Path", "");
        if (!path.isEmpty()) return abs(s, path, msid);
        String c = container == null || container.isEmpty() ? "mp4" : container;
        String q = "Static=true&MediaSourceId=" + Util.enc(msid);
        return url(s, "Videos/" + itemId + "/stream." + c, q);
    }

    private static String abs(Server s, String urlOrPath, String mediaSourceId) {
        String u = urlOrPath;
        if (u.startsWith("http://") || u.startsWith("https://")) {
            if (!u.contains("api_key=") && s.token != null && !s.token.isEmpty()) {
                u += (u.contains("?") ? "&" : "?") + "api_key=" + Util.enc(s.token);
            }
            return u;
        }
        String q = "Static=true";
        if (mediaSourceId != null && !mediaSourceId.isEmpty()) q += "&MediaSourceId=" + Util.enc(mediaSourceId);
        if (u.startsWith("/")) u = u.substring(1);
        if (u.startsWith("emby/")) u = u.substring(5);
        return url(s, u, q);
    }

    /** Poster / backdrop url. */
    public static String imageUrl(Server s, String itemId, String type, String tag, int maxWidth) {
        if (itemId == null || itemId.isEmpty()) return "";
        StringBuilder sb = new StringBuilder(base(s)).append("/emby/Items/").append(itemId)
                .append("/Images/").append(type == null || type.isEmpty() ? "Primary" : type);
        if (maxWidth > 0) sb.append("?MaxWidth=").append(maxWidth).append("&Quality=90");
        if (tag != null && !tag.isEmpty()) sb.append(maxWidth > 0 ? "&" : "?").append("tag=").append(Util.enc(tag));
        if (s.token != null && !s.token.isEmpty()) sb.append("&api_key=").append(Util.enc(s.token));
        return sb.toString();
    }

    /** Indexed image URL; the legacy five-argument implementation stays unchanged. */
    public static String imageUrl(Server s, String itemId, String type, String tag, int maxWidth, int index) {
        if (itemId == null || itemId.isEmpty()) return "";
        String imageType = type == null || type.isEmpty() ? "Primary" : type;
        StringBuilder path = new StringBuilder("Items/").append(enc(itemId))
                .append("/Images/").append(enc(imageType)).append('/').append(Math.max(0, index));
        StringBuilder query = new StringBuilder();
        if (maxWidth > 0) query.append("MaxWidth=").append(maxWidth).append("&Quality=90");
        if (tag != null && !tag.isEmpty()) {
            if (query.length() > 0) query.append('&');
            query.append("tag=").append(enc(tag));
        }
        return url(s, path.toString(), query.toString());
    }

    public static String enc(String s) {
        return Util.enc(s == null ? "" : s);
    }

    // ------------------------------------------------------------ progress

    /** Freeze only connection/account fields: queued events must never migrate after account edits. */
    static Server playbackServer(Server s) {
        if (s == null) return null;
        Server copy = new Server();
        copy.userAgent = PlaybackUa.current();
        copy.id = s.id; copy.url = s.url; copy.username = s.username;
        copy.token = s.token; copy.userId = s.userId; copy.deviceId = s.deviceId;
        return copy;
    }

    static PlaybackReport reporter(Server s, String auth, String itemId, String mediaSourceId,
                                   String playSessionId, String liveStreamId, String method) {
        final Server account = playbackServer(s);
        if (account == null || auth == null || auth.isEmpty() || account.userId == null || account.userId.isEmpty()) return null;
        account.token = ""; // explicit launch-time auth; never reload a newly selected account's token
        return new PlaybackReport(PlaybackReport.PROCESS,
                (endpoint, body) -> sendPlaybackReport(account, auth, endpoint, body),
                account.userId, itemId, mediaSourceId, playSessionId, liveStreamId, method);
    }

    private static void sendPlaybackReport(Server s, String auth, String endpoint, Map<String, Object> body) {
        // HTTP is synchronous here, but ONLY the process-wide playback-report worker calls this.
        // No blind retry: a timeout can already have committed Playing/Stopped on the server.
        try {
            Map<String, String> h = headers(s, true);
            h.put("X-Emby-Authorization", auth);
            Util.Resp r = Util.fetch("POST", url(s, endpoint, null), h,
                    new JSONObject(body).toString(), 5, 8, 65536);
            android.util.Log.i("EP_REPORT", endpoint + " HTTP " + r.status);
            if (r.ok() && (endpoint.endsWith("Sessions/Playing")
                    || endpoint.endsWith("Sessions/Playing/Progress"))) {
                ServerStamp.confirmPlayback(s.id);
            }
        } catch (Exception ignored) {
            android.util.Log.w("EP_REPORT", endpoint + " transport failed");
        }
    }

    public static void setPlayed(Server s, String itemId, boolean played) {
        try {
            Util.fetch(played ? "POST" : "DELETE",
                    url(s, "Users/" + enc(s.userId) + "/PlayedItems/" + enc(itemId), null),
                    headers(s, true), played ? "{}" : null, 10, 15, 65536);
        } catch (Exception ignored) {}
    }

    /**
     * Drop an item from Continue Watching without touching its watched flag.
     *
     * Emby has no dedicated "hide from resume" endpoint; the position is what puts an item
     * in that shelf, so zeroing it is the supported way (the web UI does the same).
     */
    public static boolean clearResume(Server s, String itemId) {
        if (s == null || itemId == null || itemId.isEmpty()) return false;
        try {
            // 1) zero the position — that alone removes the item from Continue Watching
            JSONObject body = new JSONObject();
            body.put("PlaybackPositionTicks", 0);
            body.put("Played", false);
            JSONObject r = raw(s, "POST", "Users/" + enc(s.userId) + "/Items/" + enc(itemId) + "/UserData",
                    null, body.toString(), 15);
            boolean ok = r != null && r.optBoolean("ok", false);
            // 2) drop the watched flag / last-played stamp so the server record goes too
            try {
                Util.fetch("DELETE", url(s, "Users/" + enc(s.userId) + "/PlayedItems/" + enc(itemId), null),
                        headers(s, true), null, 10, 15, 65536);
                ok = true;
            } catch (Exception ignored) {}
            return ok;
        } catch (Throwable t) {
            return false;
        }
    }

    /** Zero the resume position only — used for the parent series/season，避免误清整部的已看标记。 */
    public static boolean clearPosition(Server s, String itemId) {
        if (s == null || itemId == null || itemId.isEmpty()) return false;
        try {
            JSONObject body = new JSONObject();
            body.put("PlaybackPositionTicks", 0);
            JSONObject r = raw(s, "POST", "Users/" + enc(s.userId) + "/Items/" + enc(itemId) + "/UserData",
                    null, body.toString(), 15);
            return r != null && r.optBoolean("ok", false);
        } catch (Throwable t) {
            return false;
        }
    }

    public static void setFavorite(Server s, String itemId, boolean fav) {
        try {
            Util.fetch(fav ? "POST" : "DELETE",
                    url(s, "Users/" + enc(s.userId) + "/FavoriteItems/" + enc(itemId), null),
                    headers(s, true), fav ? "{}" : null, 10, 15, 65536);
        } catch (Exception ignored) {}
    }
}
