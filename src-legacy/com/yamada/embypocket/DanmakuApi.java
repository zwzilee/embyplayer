package com.yamada.embypocket;

import android.content.Context;
import org.json.JSONArray;
import org.json.JSONObject;
import org.json.JSONTokener;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;

/** Synchronous DATA ONLY. All search/comments/local identity/first dictionary loads
 * must be called by the player's executor, never its UI thread. No video/hash,
 * Emby token, UI, global network configuration, or background thread is involved.
 */
public final class DanmakuApi {
    public static final String DEFAULT_BASE = "https://api.dandanplay.net";
    public static final int MAX_COMMENTS = 20000;
    public static final int MAX_TEXT_LENGTH = 300;
    public static final int MAX_EPISODES = 1500;
    public static final long MAX_TIME_MS = 24L * 60 * 60 * 1000;
    public static final int MAX_RESPONSE_BYTES = 8 * 1024 * 1024;
    public static final String LOCAL_IDENTITY_FILE = "dandanplay-identity.json";
    private static final long CACHE_TTL_MS = 6L * 60 * 60 * 1000;
    private final String base;
    private final URL baseUrl;
    private volatile Credentials credentials;
    private volatile ChineseConverter converter;
    private final LinkedHashMap<Long, CacheEntry> cache = new LinkedHashMap<>(4, .75f, true);
    private static final Pattern NUMBER = Pattern.compile("^[0-9]{1,5}$");
    private static final Pattern EPISODE = Pattern.compile("^(?:第[0-9]{1,2}季\\s*)?(?:(?:第|SEASON\\s*[0-9]{1,2}\\s*[-_·]?)\\s*([0-9]{1,5})\\s*[话話集回]|(?:EP(?:ISODE)?|E)\\s*([0-9]{1,5})\\b|([0-9]{1,5})(?:\\s*[:：.、]|\\s+|$))", Pattern.CASE_INSENSITIVE);
    /** Matches only at the start of one bracketed segment, ignoring the 【source】 prefix. */
    private static final Pattern PREFIX = Pattern.compile("^[【\\[][^】\\]]*[】\\]]\\s*");

    public DanmakuApi(String base) { this(base, null); }
    public DanmakuApi(String base, ChineseConverter converter) {
        this.base = normalizeBase(base);
        try { this.baseUrl = new URL(this.base); }
        catch (Exception e) { throw new IllegalArgumentException("Invalid danmaku API base"); }
        this.converter = converter;
    }
    public String getBase() { return base; }

    /** Credentials are only attached to this API's original origin, never a CDN.
     * Use each API instance for just one identity; clear caches on identity change.
     */
    public synchronized DanmakuApi withCredentials(String appId, String appSecret) {
        credentials = new Credentials(appId, appSecret);
        clearCache();
        return this;
    }
    public DanmakuApi withConverter(ChineseConverter converter) {
        if (converter == null) throw new IllegalArgumentException("Converter is required");
        this.converter = converter;
        return this;
    }

    /** Explicit opt-in for a custom compatible server; official API reads local
     * identity automatically, only on its worker request path. First preference:
     * SharedPreferences("danmaku") keys app_id/app_secret; when both empty, use
     * app-private file JSON {"appId":"...","appSecret":"..."}. Never APK assets.
     */
    public DanmakuApi withLocalIdentity(Context context) throws Exception {
        Credentials local = readLocalIdentity(context);
        if (local == null) throw new IdentityRequiredException(0, "Missing local dandanplay app identity");
        synchronized (this) { credentials = local; clearCache(); }
        return this;
    }
    private static Credentials readLocalIdentity(Context context) throws Exception {
        if (context == null) return null;
        Context app = context.getApplicationContext();
        try {
            android.content.SharedPreferences prefs = app.getSharedPreferences("danmaku", Context.MODE_PRIVATE);
            String id = prefs.getString("app_id", ""), secret = prefs.getString("app_secret", "");
            id = id == null ? "" : id.trim();
            secret = secret == null ? "" : secret.trim();
            if (!id.isEmpty() || !secret.isEmpty()) return new Credentials(id, secret);
        } catch (Exception ignored) {
            throw new IdentityRequiredException(0, "Invalid local dandanplay identity preferences");
        }
        File file = new File(app.getFilesDir(), LOCAL_IDENTITY_FILE);
        if (!file.isFile()) return null;
        try (InputStream in = new FileInputStream(file)) {
            JSONObject json = jsonObject(readLimited(in, 8192));
            return new Credentials(json.optString("appId", ""), json.optString("appSecret", ""));
        } catch (Exception e) {
            // Do not propagate a parser exception: its message can echo secrets.
            throw new IdentityRequiredException(0, "Invalid local dandanplay identity configuration");
        }
    }

    public static final class Episode {
        public final long id;
        public final String animeTitle, episodeTitle;
        public final int episodeNumber;
        public Episode(long id, String animeTitle, String episodeTitle, int episodeNumber) {
            this.id = id;
            this.animeTitle = animeTitle == null ? "" : animeTitle;
            this.episodeTitle = episodeTitle == null ? "" : episodeTitle;
            this.episodeNumber = episodeNumber > 0 ? episodeNumber : 0;
        }
        @Override public String toString() { return animeTitle + " · " + episodeTitle; }
    }
    public static final class Comment {
        public final long timeMs;
        public final int mode, color; // color is 0xRRGGBB, renderer supplies alpha
        public final String text, rawText;
        public Comment(long timeMs, int mode, int color, String text) {
            this(timeMs, mode, color, text, text);
        }
        public Comment(long timeMs, int mode, int color, String text, String rawText) {
            this.timeMs = timeMs; this.mode = mode; this.color = color;
            this.text = text; this.rawText = rawText;
        }
    }
    public static class ApiException extends IOException {
        public final int httpStatus;
        public ApiException(int status, String safeMessage) { super(safeMessage); httpStatus = status; }
    }
    public static final class IdentityRequiredException extends ApiException {
        public IdentityRequiredException(int status, String message) { super(status, message); }
    }
    public static final class SearchResult {
        public final List<Episode> episodes;
        public final boolean hasMore;
        public SearchResult(List<Episode> episodes, boolean hasMore) {
            this.episodes = Collections.unmodifiableList(new ArrayList<>(episodes));
            this.hasMore = hasMore;
        }
    }
    public static final class Anime {
        public final long id;
        public final String title;
        public Anime(long id, String title) { this.id = id; this.title = title; }
        @Override public String toString() { return title; }
    }

    public List<Episode> search(String keyword) throws Exception {
        return searchDetailed(keyword, null).episodes;
    }
    /** Pass episode e.g. "1", "S1"/"O1"; do not silently turn specials into ep1.
     * SearchResult.hasMore is essential: NEVER auto-match an incomplete result.
     */
    public SearchResult searchDetailed(String keyword, String episode) throws Exception {
        String query = "anime=" + encode(validKeyword(keyword));
        if (episode != null && !episode.trim().isEmpty()) {
            String ep = episode.trim();
            if (!ep.matches("(?i)([1-9][0-9]{0,4}|[CSO][1-9][0-9]{0,4})"))
                throw new IllegalArgumentException("Invalid episode search number");
            query += "&episode=" + encode(ep);
        }
        return parseSearch(request("search/episodes?" + query));
    }
    /** Optional title-only first step; unlike search/episodes this has no episodes. */
    public List<Anime> searchAnime(String keyword) throws Exception {
        JSONObject root = jsonObject(request("search/anime?keyword=" + encode(validKeyword(keyword))));
        checkSuccess(root);
        JSONArray array = root.optJSONArray("animes");
        if (array == null) throw new ApiException(200, "Invalid anime-search response structure");
        List<Anime> result = new ArrayList<>();
        for (int i = 0; i < array.length() && result.size() < 200; i++) {
            JSONObject item = array.optJSONObject(i);
            if (item == null) continue;
            long id = item.optLong("animeId", 0);
            String title = safeTitle(item, "animeTitle");
            if (id > 0 && !title.isEmpty()) result.add(new Anime(id, title));
        }
        return Collections.unmodifiableList(result);
    }

    /** Raw cache (max 3 episodes, 6h). Always request chConvert=0 so toggling
     * conversion reuses the untouched source text instead of lossy reconversion.
     */
    public List<Comment> comments(long episodeId, int conversion) throws Exception {
        ChineseConverter.checkMode(conversion);
        if (episodeId <= 0) throw new IllegalArgumentException("Positive episodeId required");
        List<Comment> raw;
        synchronized (cache) {
            CacheEntry entry = cache.get(episodeId);
            raw = entry != null && System.nanoTime() - entry.createdNanos < CACHE_TTL_MS * 1000000L ? entry.raw : null;
        }
        if (raw == null) {
            raw = parseComments(request("comment/" + episodeId + "?withRelated=true&chConvert=0"));
            synchronized (cache) {
                cache.put(episodeId, new CacheEntry(raw));
                while (cache.size() > 3) cache.remove(cache.keySet().iterator().next());
            }
        }
        return converted(raw, conversion);
    }
    public void clearCache() { synchronized (cache) { cache.clear(); } }
    /** Reconvert any held list from rawText, with no HTTP. */
    public List<Comment> converted(List<Comment> original, int mode) throws Exception {
        ChineseConverter.checkMode(mode);
        if (original == null) throw new IllegalArgumentException("Comments are required");
        List<Comment> result = new ArrayList<>(original.size());
        ChineseConverter cc = converter;
        Context context = mode != 0 && cc == null ? PocketApp.ctx() : null;
        for (Comment comment : original) {
            String text = cc != null ? cc.convert(comment.rawText, mode)
                    : ChineseConverter.convert(context, comment.rawText, mode);
            result.add(new Comment(comment.timeMs, comment.mode, comment.color, text, comment.rawText));
        }
        return Collections.unmodifiableList(result);
    }
    private static final class CacheEntry {
        final List<Comment> raw;
        final long createdNanos = System.nanoTime();
        CacheEntry(List<Comment> raw) { this.raw = raw; }
    }

    /** Pure parsing: no Context, no Android runtime calls, no network. */
    public static SearchResult parseSearch(String json) throws Exception {
        JSONObject root = jsonObject(json);
        checkSuccess(root);
        JSONArray animes = root.optJSONArray("animes");
        if (animes == null) throw new ApiException(200, "Invalid episode-search response structure");
        List<Episode> result = new ArrayList<>();
        Set<Long> seen = new HashSet<>();
        boolean truncated = root.optBoolean("hasMore", false);
        int inspected = 0;
        outer: for (int i = 0; i < animes.length(); i++) {
            JSONObject anime = animes.optJSONObject(i);
            if (anime == null) continue;
            String title = safeTitle(anime, "animeTitle");
            JSONArray episodes = anime.optJSONArray("episodes");
            if (title.isEmpty() || episodes == null) continue;
            for (int j = 0; j < episodes.length(); j++) {
                if (++inspected > 10000 || result.size() >= MAX_EPISODES) { truncated = true; break outer; }
                JSONObject episode = episodes.optJSONObject(j);
                if (episode == null) continue;
                long id = episode.optLong("episodeId", 0);
                String epTitle = safeTitle(episode, "episodeTitle");
                if (id <= 0 || epTitle.isEmpty() || !seen.add(id)) continue;
                result.add(new Episode(id, title, epTitle, episodeNumber(epTitle)));
            }
        }
        return new SearchResult(result, truncated);
    }
    public static int episodeNumber(String title) {
        if (title == null) return 0;
        String clean = java.text.Normalizer.normalize(title.trim(), java.text.Normalizer.Form.NFKC);
        clean = PREFIX.matcher(clean).replaceAll("").trim();
        if (clean.matches("(?i)^(?:(?:EP(?:ISODE)?|E)\\s*)?[0-9]+\\.[0-9].*")) return 0;
        Matcher match = EPISODE.matcher(clean);
        if (!match.find()) return 0;
        for (int i = 1; i <= 3; i++) {
            String number = match.group(i);
            if (number != null) {
                try { int value = Integer.parseInt(number); return value > 0 ? value : 0; }
                catch (NumberFormatException ignored) { return 0; }
            }
        }
        return 0;
    }

    public static List<Comment> parseComments(String json) throws Exception {
        JSONObject root = jsonObject(json);
        checkSuccess(root);
        JSONArray array = root.optJSONArray("comments");
        if (array == null) throw new ApiException(200, "Invalid comment response structure");
        Comparator<Comment> order = new Comparator<Comment>() {
            @Override public int compare(Comment a, Comment b) {
                int time = Long.compare(a.timeMs, b.timeMs);
                if (time != 0) return time;
                int mode = Integer.compare(a.mode, b.mode);
                if (mode != 0) return mode;
                int color = Integer.compare(a.color, b.color);
                return color != 0 ? color : a.rawText.compareTo(b.rawText);
            }
        };
        // Bounded heap keeps earliest comments even for unordered server responses.
        java.util.PriorityQueue<Comment> earliest = new java.util.PriorityQueue<>(MAX_COMMENTS, Collections.reverseOrder(order));
        for (int i = 0; i < array.length() && i < 100000; i++) {
            JSONObject item = array.optJSONObject(i);
            if (item == null) continue;
            Object packed = item.opt("p"), message = item.opt("m");
            if (!(packed instanceof String) || !(message instanceof String)) continue;
            String p = (String) packed, raw = (String) message;
            if (p.length() > 256 || raw.length() > MAX_TEXT_LENGTH || raw.trim().isEmpty() || invalidText(raw)) continue;
            String[] parts = p.split(",", -1);
            if (parts.length != 4 || parts[3].trim().isEmpty() || parts[3].length() > 128) continue;
            try {
                String secondsText = parts[0].trim();
                if (secondsText.length() > 16 || !secondsText.matches("[0-9]{1,6}(?:\\.[0-9]{1,6})?")) continue;
                double seconds = Double.parseDouble(secondsText);
                if (Double.isNaN(seconds) || Double.isInfinite(seconds) || seconds < 0 || seconds > MAX_TIME_MS / 1000.0) continue;
                String modeText = parts[1].trim(), colorText = parts[2].trim();
                if (!NUMBER.matcher(modeText).matches() || !colorText.matches("[0-9]{1,8}")) continue;
                int mode = Integer.parseInt(modeText);
                long color = Long.parseLong(colorText);
                if ((mode != 1 && mode != 4 && mode != 5) || color > 0xffffffL) continue;
                Comment comment = new Comment(Math.round(seconds * 1000), mode, (int) color, raw);
                if (earliest.size() < MAX_COMMENTS) earliest.add(comment);
                else if (order.compare(comment, earliest.peek()) < 0) { earliest.poll(); earliest.add(comment); }
            } catch (NumberFormatException ignored) { /* reject individual bad entry */ }
        }
        List<Comment> result = new ArrayList<>(earliest);
        Collections.sort(result, order);
        return Collections.unmodifiableList(result);
    }
    private static boolean invalidText(String text) {
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if ((c < 32 && c != '\n' && c != '\r' && c != '\t') || c == 127) return true;
            if (Character.isHighSurrogate(c)) {
                if (++i >= text.length() || !Character.isLowSurrogate(text.charAt(i))) return true;
            } else if (Character.isLowSurrogate(c)) return true;
        }
        return false;
    }
    private static String safeTitle(JSONObject object, String key) {
        Object value = object.opt(key);
        if (!(value instanceof String)) return "";
        String title = ((String) value).trim();
        return title.length() > 512 || invalidText(title) ? "" : title;
    }
    private static JSONObject jsonObject(String json) throws ApiException {
        if (json == null || json.length() > MAX_RESPONSE_BYTES) throw new ApiException(200, "JSON response exceeds safety limit");
        // Bound nesting before org.json recursive descent, respecting quoted strings.
        int depth = 0; boolean quoted = false, escaped = false;
        for (int i = 0; i < json.length(); i++) {
            char c = json.charAt(i);
            if (quoted) {
                if (escaped) escaped = false;
                else if (c == '\\') escaped = true;
                else if (c == '"') quoted = false;
            } else if (c == '"') quoted = true;
            else if (c == '{' || c == '[') { if (++depth > 32) throw new ApiException(200, "JSON nesting exceeds safety limit"); }
            else if (c == '}' || c == ']') depth--;
        }
        try {
            JSONTokener tokener = new JSONTokener(json.startsWith("\ufeff") ? json.substring(1) : json);
            Object value = tokener.nextValue();
            if (!(value instanceof JSONObject) || tokener.nextClean() != 0)
                throw new ApiException(200, "Invalid JSON response");
            return (JSONObject) value;
        } catch (Exception ignored) {
            // Parser messages and HTTP bodies can include credentials: never echo.
            throw new ApiException(200, "Invalid JSON response");
        }
    }
    private static void checkSuccess(JSONObject root) throws ApiException {
        int code = root.optInt("errorCode", 0);
        if ((root.has("success") && !root.optBoolean("success", false)) || code != 0)
            throw new ApiException(200, "Danmaku API reported failure (code " + code + ")");
    }
    private static String validKeyword(String keyword) {
        String clean = keyword == null ? "" : keyword.trim();
        if (clean.codePointCount(0, clean.length()) < 2 || clean.length() > 200 || invalidText(clean))
            throw new IllegalArgumentException("Search keyword must contain 2-200 characters");
        return clean;
    }
    private static String encode(String text) throws Exception { return URLEncoder.encode(text, "UTF-8"); }

    public static String normalizeBase(String input) {
        String value = input == null || input.trim().isEmpty() ? DEFAULT_BASE : input.trim();
        if (!value.contains("://")) value = "https://" + value;
        try {
            URL url = new URL(value);
            if ((!"http".equalsIgnoreCase(url.getProtocol()) && !"https".equalsIgnoreCase(url.getProtocol()))
                    || url.getHost().isEmpty() || url.getUserInfo() != null || url.getQuery() != null || url.getRef() != null)
                throw new IllegalArgumentException();
            String path = url.getPath();
            while (path.endsWith("/")) path = path.substring(0, path.length() - 1);
            if (!path.toLowerCase(Locale.ROOT).endsWith("/api/v2")) path += "/api/v2";
            // Preserve reverse-proxy prefix and caller-supplied host/port.
            return new URL(url.getProtocol().toLowerCase(Locale.ROOT), url.getHost(), url.getPort(), path).toExternalForm();
        } catch (Exception e) { throw new IllegalArgumentException("Use an HTTP(S) API root or /api/v2 base, without credentials/query/fragment"); }
    }
    private boolean official() { return "api.dandanplay.net".equalsIgnoreCase(baseUrl.getHost()); }
    private static boolean sameOrigin(URL a, URL b) {
        return a.getProtocol().equalsIgnoreCase(b.getProtocol()) && a.getHost().equalsIgnoreCase(b.getHost())
                && effectivePort(a) == effectivePort(b);
    }
    private static int effectivePort(URL url) { return url.getPort() >= 0 ? url.getPort() : url.getDefaultPort(); }
    private static void checkUrl(URL url) throws ApiException {
        if ((!"http".equalsIgnoreCase(url.getProtocol()) && !"https".equalsIgnoreCase(url.getProtocol())) || url.getUserInfo() != null)
            throw new ApiException(0, "Unsafe API redirect URL");
    }
    private static final class Credentials {
        final String appId, secret;
        Credentials(String appId, String secret) {
            if (appId == null || !appId.matches("[A-Za-z0-9_.-]{1,128}") || secret == null || secret.isEmpty()
                    || secret.length() > 512 || secret.indexOf('\n') >= 0 || secret.indexOf('\r') >= 0)
                throw new IllegalArgumentException("Invalid app identity configuration");
            this.appId = appId; this.secret = secret;
        }
    }
    /** Official signature, NOT HMAC; pure JVM, no java.util.Base64 API26 dependency. */
    public static String signature(String appId, long timestamp, String path, String appSecret) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest((appId + timestamp + path + appSecret).getBytes(StandardCharsets.UTF_8));
        final char[] alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/".toCharArray();
        StringBuilder encoded = new StringBuilder(44);
        for (int i = 0; i < digest.length; i += 3) {
            int a = digest[i] & 255, b = i + 1 < digest.length ? digest[i + 1] & 255 : 0;
            int c = i + 2 < digest.length ? digest[i + 2] & 255 : 0;
            encoded.append(alphabet[a >>> 2]).append(alphabet[((a & 3) << 4) | (b >>> 4)]);
            encoded.append(i + 1 < digest.length ? alphabet[((b & 15) << 2) | (c >>> 6)] : '=');
            encoded.append(i + 2 < digest.length ? alphabet[c & 63] : '=');
        }
        return encoded.toString();
    }

    private String request(String suffix) throws Exception {
        if (Thread.currentThread().isInterrupted()) throw new IOException("Danmaku request cancelled");
        Credentials identity = credentials;
        if (official()) {
            if (!"https".equalsIgnoreCase(baseUrl.getProtocol())) throw new ApiException(0, "Official danmaku API requires HTTPS");
            if (identity == null) {
                identity = readLocalIdentity(PocketApp.ctx());
                if (identity != null) credentials = identity;
            }
            if (identity == null) throw new IdentityRequiredException(0,
                    "Official dandanplay API requires registered AppId/AppSecret; configure local identity or a compatible self-hosted API");
        }
        URL current = new URL(base + "/" + suffix);
        final long deadline = System.nanoTime() + 45L * 1000000000L;
        for (int redirects = 0; redirects <= 4; redirects++) {
            checkUrl(current);
            boolean attachIdentity = identity != null && sameOrigin(baseUrl, current);
            if (attachIdentity && !"https".equalsIgnoreCase(current.getProtocol()))
                throw new ApiException(0, "Refusing to send app identity over cleartext HTTP");
            HttpURLConnection connection = (HttpURLConnection) current.openConnection();
            try {
                int left = remainingMs(deadline);
                connection.setConnectTimeout(Math.min(10000, left));
                connection.setReadTimeout(Math.min(15000, left));
                connection.setInstanceFollowRedirects(false);
                connection.setRequestMethod("GET");
                connection.setUseCaches(false);
                connection.setRequestProperty("User-Agent", "BaiPiaoPlayer");
                connection.setRequestProperty("Accept", "application/json");
                connection.setRequestProperty("Accept-Encoding", "gzip");
                if (attachIdentity) {
                    long timestamp = System.currentTimeMillis() / 1000;
                    connection.setRequestProperty("X-AppId", identity.appId);
                    connection.setRequestProperty("X-Timestamp", Long.toString(timestamp));
                    connection.setRequestProperty("X-Signature", signature(identity.appId, timestamp, current.getPath(), identity.secret));
                }
                int status = connection.getResponseCode();
                if (status == 301 || status == 302 || status == 303 || status == 307 || status == 308) {
                    if (redirects == 4) throw new ApiException(status, "Too many danmaku API redirects");
                    String location = connection.getHeaderField("Location");
                    if (location == null || location.length() > 4096) throw new ApiException(status, "Invalid danmaku redirect");
                    URL next = new URL(current, location);
                    checkUrl(next);
                    if ("https".equalsIgnoreCase(current.getProtocol()) && !"https".equalsIgnoreCase(next.getProtocol()))
                        throw new ApiException(status, "Refusing HTTPS downgrade redirect");
                    current = next;
                    continue;
                }
                if (status == 401 || status == 403) {
                    String reason = connection.getHeaderField("X-Error-Message");
                    String safe = "Danmaku API rejected authentication or permissions";
                    if ("Missing Authentication Headers".equals(reason)) safe = "Danmaku API requires AppId/AppSecret identity";
                    else if ("Invalid Timestamp".equals(reason)) safe = "Danmaku API rejected timestamp; check device clock";
                    else if ("Invalid AppId".equals(reason) || "Invalid AppSecret".equals(reason) || "Invalid Signature".equals(reason))
                        safe = "Danmaku API rejected app identity or signature";
                    throw new IdentityRequiredException(status, safe);
                }
                if (status == 429) throw new ApiException(status, "Danmaku API rate/usage quota exceeded; retry later");
                if (status < 200 || status >= 300) throw new ApiException(status, "Danmaku API HTTP " + status);
                if (connection.getContentLengthLong() > MAX_RESPONSE_BYTES)
                    throw new ApiException(status, "Danmaku response exceeds 8 MiB limit");
                byte[] wire;
                try (InputStream input = connection.getInputStream()) {
                    wire = readBytesLimited(input, MAX_RESPONSE_BYTES, deadline);
                }
                String encoding = connection.getHeaderField("Content-Encoding");
                if (encoding != null && encoding.equalsIgnoreCase("gzip")) {
                    try (GZIPInputStream gzip = new GZIPInputStream(new java.io.ByteArrayInputStream(wire))) {
                        return new String(readBytesLimited(gzip, MAX_RESPONSE_BYTES, deadline), StandardCharsets.UTF_8);
                    }
                }
                if (encoding != null && !encoding.trim().isEmpty() && !encoding.equalsIgnoreCase("identity"))
                    throw new ApiException(status, "Unsupported danmaku response encoding");
                return new String(wire, StandardCharsets.UTF_8);
            } catch (ApiException e) { throw e; }
            catch (IOException e) {
                if (Thread.currentThread().isInterrupted()) throw new ApiException(0, "Danmaku request cancelled");
                if (e instanceof java.net.SocketTimeoutException) throw new ApiException(0, "Danmaku API request timed out");
                // Never expose a redirect URL, query, response body, or raw credential.
                throw new ApiException(0, "Danmaku network or response read failed");
            } finally { connection.disconnect(); }
        }
        throw new ApiException(0, "Danmaku API redirect limit exceeded");
    }
    private static int remainingMs(long deadline) throws IOException {
        if (Thread.currentThread().isInterrupted()) throw new IOException("Danmaku request cancelled");
        long left = (deadline - System.nanoTime()) / 1000000;
        if (left <= 0) throw new java.net.SocketTimeoutException("Request deadline exceeded");
        return (int) Math.min(Integer.MAX_VALUE, left);
    }
    private static String readLimited(InputStream input, int limit) throws IOException {
        return new String(readBytesLimited(input, limit, System.nanoTime() + 45L * 1000000000L), StandardCharsets.UTF_8);
    }
    private static byte[] readBytesLimited(InputStream input, int limit, long deadline) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream(Math.min(limit, 16384));
        byte[] buffer = new byte[8192];
        int count;
        while (true) {
            remainingMs(deadline);
            count = input.read(buffer);
            if (count == -1) break;
            if (count > limit - output.size()) throw new ApiException(0, "Danmaku response exceeds safety limit");
            output.write(buffer, 0, count);
        }
        return output.toByteArray();
    }
}
