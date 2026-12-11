package com.yamada.embypocket;

import java.util.*;
import org.json.*;

/** One Emby server / account record. Plain mutable bean for easy JSON round-trips. */
public class Server {
    public String id = "";
    public String name = "";
    public String url = "";
    public String username = "";
    public String password = "";
    /** True once a password (even the empty one an account may legitimately have) is stored,
     *  so an empty Password field is not mistaken for "credentials missing". */
    public boolean passwordStored = false;
    public String token = "";
    /** Epoch ms when this token was obtained; used to avoid re-logging in on every resume. */
    public long tokenAt = 0;
    /** Hidden servers: excluded from the server list, search and aggregation. */
public boolean vault = false;
    /** 登录/播放时对外声明的 UA（伪装客户端）；空表示用默认标识。 */
    public String userAgent = "";
    /** Skip TLS certificate validation for this server (expired / self-signed certs). */ public boolean insecure = false;
    public String userId = "";
    public String serverId = "";
    public boolean isAdmin = false;
    public String deviceId = "";
    public boolean proxyToPlayer = true;
    /** Extra path appended after the origin, for reverse proxies that front the Emby server
     *  under a sub-path (e.g. origin https://fd.example.com + path https://emby.example.com,
     *  requested as https://fd.example.com/https://emby.example.com/emby/...). Kept apart from
     *  url so the address field still shows the plain origin the user typed. */
    public String path = "";
    public String notes = "";
    public boolean autoFailover = false;
    public long lastVisitedAt = 0;
    /** Last time real playback actually advanced for this account (not just opening it). */
    public long lastPlayedAt = 0;
    /** -1 means unknown, not an empty library. */
    public long movieCount = -1, seriesCount = -1;
    public String activeLineId = "";
    public List<Line> lines = new ArrayList<>();

    /** Alternate base url (mirror / reverse proxy) for the same server. */
    public static class Line {
        public String id = "";
        public String name = "";
        public String url = "";
        public String path = "";
        /** Empty path with true means this URL is a complete proxy root; otherwise inherits. */
        public boolean reverseProxy = false;
        public long latencyMs = -1;

        public JSONObject toJson() {
            JSONObject o = new JSONObject();
            try {
                o.put("id", id);
                o.put("name", name);
                o.put("url", url);
                o.put("path", path);
                o.put("reverse_proxy", reverseProxy);
                o.put("latency_ms", latencyMs);
            } catch (Exception ignored) {}
            return o;
        }

        public static Line fromJson(JSONObject o) {
            Line l = new Line();
            l.id = o.optString("id", "");
            l.name = o.optString("name", "");
            l.url = o.optString("url", "");
            l.path = o.optString("path", "");
            l.reverseProxy = o.optBoolean("reverse_proxy", false);
            l.latencyMs = o.optLong("latency_ms", -1);
            return l;
        }
    }

    public JSONObject toJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("id", id);
            o.put("name", name);
            o.put("url", url);
            o.put("username", username);
            o.put("password", password);
            o.put("password_stored", passwordStored);
            o.put("token", token);
        o.put("token_at", tokenAt);
        o.put("vault", vault);
        o.put("user_agent", userAgent);
        o.put("insecure", insecure);
            o.put("user_id", userId);
            o.put("server_id", serverId);
            o.put("is_admin", isAdmin);
            o.put("device_id", deviceId);
            o.put("proxy_to_player", proxyToPlayer);
            o.put("path", path);
            o.put("notes", notes);
            o.put("auto_failover", autoFailover);
            o.put("last_visited_at", lastVisitedAt);
            o.put("last_played_at", lastPlayedAt);
            o.put("movie_count", movieCount);
            o.put("series_count", seriesCount);
            o.put("active_line_id", activeLineId);
            JSONArray a = new JSONArray();
            for (Line l : lines) a.put(l.toJson());
            o.put("lines", a);
        } catch (Exception ignored) {}
        return o;
    }

    public static Server fromJson(JSONObject o) {
        Server s = new Server();
        s.id = o.optString("id", "");
        s.name = o.optString("name", "");
        s.url = o.optString("url", "");
        s.username = o.optString("username", "");
        s.password = o.optString("password", "");
        // Records written before password_stored existed: a non-empty password means it was
        // stored; an empty one is ambiguous, so fall back to the legacy assumption (not stored)
        // and let the first successful edit upgrade the record.
        s.passwordStored = o.has("password_stored")
                ? o.optBoolean("password_stored", false)
                : !s.password.isEmpty();
        s.token = o.optString("token", "");
        s.tokenAt = o.optLong("token_at", 0);
        s.vault = o.optBoolean("vault", false);
        s.userAgent = o.optString("user_agent", "");
        s.insecure = o.optBoolean("insecure", false);
        s.userId = o.optString("user_id", o.optString("userId", ""));
        s.serverId = o.optString("server_id", "");
        s.isAdmin = o.optBoolean("is_admin", false);
        s.deviceId = o.optString("device_id", "");
        s.proxyToPlayer = o.optBoolean("proxy_to_player", true);
        s.path = o.optString("path", "");
        s.notes = o.optString("notes", "");
        s.autoFailover = o.optBoolean("auto_failover", false);
        s.lastVisitedAt = o.optLong("last_visited_at", 0);
        s.lastPlayedAt = o.optLong("last_played_at", 0);
        s.movieCount = o.optLong("movie_count", -1);
        s.seriesCount = o.optLong("series_count", -1);
        s.activeLineId = o.optString("active_line_id", "");
        s.lines = new ArrayList<>();
        JSONArray a = o.optJSONArray("lines");
        if (a != null) {
            for (int i = 0; i < a.length(); i++) {
                JSONObject lo = a.optJSONObject(i);
                if (lo != null) s.lines.add(Line.fromJson(lo));
            }
        }
        return s;
    }

    /** Origin plus the reverse-proxy sub-path, joined exactly as the user wrote them.
     *  "https://fd.example.com" + "https://emby.example.com" gives
     *  "https://fd.example.com/https://emby.example.com", which is what such proxies expect. */
    public String root() {
        String origin = effectiveUrl();
        if (origin == null) origin = "";
        origin = origin.trim();
        while (origin.endsWith("/")) origin = origin.substring(0, origin.length() - 1);
        String selectedPath = path;
        if (activeLineId != null && !activeLineId.isEmpty()) {
            for (Line l : lines) {
                if (activeLineId.equals(l.id) && l.url != null && !l.url.isEmpty()) {
                    if (l.reverseProxy || (l.path != null && !l.path.trim().isEmpty())) selectedPath = l.path;
                    break;
                }
            }
        }
        String p = selectedPath == null ? "" : selectedPath.trim();
        while (p.startsWith("/")) p = p.substring(1);
        while (p.endsWith("/")) p = p.substring(0, p.length() - 1);
        if (p.isEmpty()) return origin;
        if (origin.isEmpty()) return p;
        return origin + "/" + p;
    }

    /** Effective base url: active line if set, else the primary url. */
    public String effectiveUrl() {
        if (activeLineId != null && !activeLineId.isEmpty()) {
            for (Line l : lines) {
                if (activeLineId.equals(l.id) && l.url != null && !l.url.isEmpty()) return l.url;
            }
        }
        return url;
    }

    public boolean signedIn() {
        return token != null && !token.isEmpty();
    }

    public String label() {
        if (name != null && !name.isEmpty()) return name;
        try {
            String h = url.replace("https://", "").replace("http://", "");
            int slash = h.indexOf('/');
            return slash > 0 ? h.substring(0, slash) : h;
        } catch (Exception e) {
            return url == null ? "" : url;
        }
    }
}
