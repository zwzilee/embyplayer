package com.yamada.embypocket;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;

/** Search model: no Android dependency, no authentication or changes to Store. */
public final class SearchData {
    public static final int LIMIT = 50;
    public static final String TYPES = "Movie,Series";
    public static final String FIELDS = "ProviderIds,ProductionYear,ImageTags,PrimaryImageAspectRatio";
    private SearchData() {}

    public static final class Source {
        public final String serverId, serverName, itemId, name, type, tmdb, imdb, imageTag;
        public final int year;
        private final Server server;
        private Source(Server snapshot, JSONObject item) {
            server = Server.fromJson(snapshot.toJson());
            serverId = safe(snapshot.id); serverName = ServerLabels.displayName(snapshot);
            itemId = text(item, "Id"); name = text(item, "Name"); type = text(item, "Type");
            int y = item.optInt("ProductionYear", 0); year = y > 0 && y <= 9999 ? y : 0;
            JSONObject ids = item.optJSONObject("ProviderIds");
            tmdb = provider(ids, "tmdb"); imdb = provider(ids, "imdb");
            JSONObject tags = item.optJSONObject("ImageTags"); imageTag = text(tags, "Primary");
        }
        public Server serverSnapshot() { return Server.fromJson(server.toJson()); }
        private String key() { return part(serverId) + part(itemId); }
        private boolean hasProvider() { return !tmdb.isEmpty() || !imdb.isEmpty(); }
    }

    public static final class Group {
        public final String name, type;
        public final int year;
        public final List<Source> sources;
        private Group(List<Source> input) {
            sources = Collections.unmodifiableList(new ArrayList<>(input));
            Source first = sources.get(0); name = first.name; type = first.type; year = first.year;
        }
    }

    public static final class Page {
        public final String serverId, serverName, status;
        public final boolean ok, limited;
        public final int received, total;
        public final List<Source> sources;
        private Page(Server server, boolean ok, String status, int received, int total,
                     boolean limited, List<Source> sources) {
            serverId = safe(server.id); serverName = ServerLabels.displayName(server);
            this.ok = ok; this.status = status; this.received = received; this.total = total;
            this.limited = limited; this.sources = Collections.unmodifiableList(new ArrayList<>(sources));
        }
    }

    /** Calls the real recursive Emby keyword endpoint, not a filtered homepage cache. */
    public static Page search(Server snapshot, String query) { return search(snapshot, query, TYPES); }

    /** TV search rail: narrow the keyword scan to one media type. */
    public static Page search(Server snapshot, String query, String types) {
        if (query == null || query.trim().isEmpty()) return failure(snapshot, "请输入关键词");
        String scope = types == null || types.trim().isEmpty() ? TYPES : types.trim();
        return page(snapshot, EmbyApi.items(snapshot, null, scope, LIMIT, 0, "SortName", query, FIELDS));
    }

    public static Page page(Server snapshot, JSONObject envelope) {
        int http = envelope == null ? 0 : envelope.optInt("status", 0);
        if (envelope == null || !envelope.optBoolean("ok", false)) {
            String message = http == 401 || http == 403 ? "登录已失效，请重新登录"
                    : http > 0 ? "搜索失败（HTTP " + http + "）" : "连接失败或超时";
            return failure(snapshot, message); // Never surface raw error/final_url/token fields.
        }
        JSONObject body = envelope.optJSONObject("json");
        JSONArray items = body == null ? null : body.optJSONArray("Items");
        if (items == null) return failure(snapshot, "服务器返回了无效搜索结果");
        int received = Math.min(LIMIT, items.length());
        int total = body.has("TotalRecordCount") && !body.isNull("TotalRecordCount")
                ? body.optInt("TotalRecordCount", -1) : -1;
        if (total < received) total = -1;
        boolean limited = items.length() > LIMIT || (total >= 0 ? total > received : received >= LIMIT);
        List<Source> sources = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (int i = 0; i < received; i++) {
            JSONObject item = items.optJSONObject(i);
            if (item == null) continue;
            Source source = new Source(snapshot, item);
            if (source.itemId.isEmpty() || !("Movie".equals(source.type) || "Series".equals(source.type))) continue;
            if (seen.add(source.key())) sources.add(source);
        }
        return new Page(snapshot, true, "", received, total, limited, sources);
    }

    static Page failure(Server server, String message) {
        return new Page(server, false, message, 0, -1, false, Collections.<Source>emptyList());
    }

    /** Token checked against freshly collected account identities before any UI/click. */
    public static final class Ticket {
        public final long generation;
        public final String query;
        public final String types;
        public final Map<String, String> accounts;
        public Ticket(long generation, String query, Map<String, String> accounts) {
            this(generation, query, TYPES, accounts);
        }
        public Ticket(long generation, String query, String types, Map<String, String> accounts) {
            this.generation = generation; this.query = safe(query);
            this.types = types == null || types.trim().isEmpty() ? TYPES : types.trim();
            this.accounts = Collections.unmodifiableMap(new LinkedHashMap<>(accounts));
        }
        public boolean matches(long generation, String query, Map<String, String> accounts) {
            return this.generation == generation && this.query.equals(safe(query)) && this.accounts.equals(accounts);
        }
        public boolean matches(long generation, String query, String types, Map<String, String> accounts) {
            String scope = types == null || types.trim().isEmpty() ? TYPES : types.trim();
            return matches(generation, query, accounts) && this.types.equals(scope);
        }
    }

    public static final class State {
        public final int revision, expected, completed, failures, limitedServers;
        public final boolean finished, partial;
        public final List<Page> pages;
        public final List<Group> groups;
        private State(int revision, int expected, List<Page> pages) {
            this.revision = revision; this.expected = expected; completed = pages.size();
            this.pages = Collections.unmodifiableList(new ArrayList<>(pages));
            List<Source> all = new ArrayList<>(); int failed = 0, limited = 0;
            for (Page page : pages) { if (!page.ok) failed++; if (page.limited) limited++; all.addAll(page.sources); }
            failures = failed; limitedServers = limited; finished = completed == expected;
            partial = !finished || failures > 0 || limitedServers > 0;
            groups = Collections.unmodifiableList(group(all));
        }
    }

    /** Three workers may complete independently; immutable revisions prevent callback reversal. */
    public static final class Batch {
        private final List<String> order;
        private final Map<String, Page> pages = new LinkedHashMap<>();
        private int revision;
        public Batch(List<Server> snapshots) {
            Set<String> ids = new LinkedHashSet<>();
            for (Server s : snapshots) ids.add(safe(s.id));
            order = new ArrayList<>(ids);
        }
        public synchronized State accept(Page page) {
            if (order.contains(page.serverId) && !pages.containsKey(page.serverId)) {
                pages.put(page.serverId, page); revision++;
            }
            return snapshot();
        }
        public synchronized State snapshot() {
            List<Page> ordered = new ArrayList<>();
            for (String id : order) if (pages.containsKey(id)) ordered.add(pages.get(id));
            return new State(revision, order.size(), ordered);
        }
    }

    public static List<Group> group(List<Source> input) {
        List<List<Source>> bins = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (Source source : input) {
            if (!seen.add(source.key())) continue;
            List<Integer> matches = new ArrayList<>();
            for (int i = 0; i < bins.size(); i++) if (matches(source, bins.get(i))) matches.add(i);
            boolean ambiguous = false;
            for (int i = 0; i < matches.size(); i++) for (int j = i + 1; j < matches.size(); j++) {
                for (Source a : bins.get(matches.get(i))) for (Source b : bins.get(matches.get(j)))
                    if (conflicts(a, b)) ambiguous = true;
            }
            if (matches.isEmpty() || ambiguous) {
                List<Source> bin = new ArrayList<>(); bin.add(source); bins.add(bin);
            } else {
                List<Source> bin = bins.get(matches.get(0)); bin.add(source);
                for (int i = matches.size() - 1; i > 0; i--) bin.addAll(bins.remove((int) matches.get(i)));
            }
        }
        List<Group> result = new ArrayList<>();
        for (List<Source> bin : bins) result.add(new Group(bin));
        return result;
    }

    private static boolean matches(Source source, List<Source> bin) {
        Source first = bin.get(0);
        if (!source.type.equals(first.type)) return false;
        if (!source.hasProvider() && !first.hasProvider())
            return source.year > 0 && source.year == first.year && !normalize(source.name).isEmpty()
                    && normalize(source.name).equals(normalize(first.name));
        if (!source.hasProvider() || !first.hasProvider()) return false;
        boolean shared = false;
        for (Source member : bin) {
            if (conflicts(source, member)) return false;
            shared |= !source.tmdb.isEmpty() && source.tmdb.equals(member.tmdb)
                    || !source.imdb.isEmpty() && source.imdb.equals(member.imdb);
        }
        return shared;
    }

    private static boolean conflicts(Source a, Source b) {
        return !a.type.equals(b.type)
                || !a.tmdb.isEmpty() && !b.tmdb.isEmpty() && !a.tmdb.equals(b.tmdb)
                || !a.imdb.isEmpty() && !b.imdb.isEmpty() && !a.imdb.equals(b.imdb);
    }

    public static String normalize(String name) {
        String value = Normalizer.normalize(safe(name), Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
        return value.replaceAll("[\\p{Z}\\s]+", " ").trim();
    }
    private static String provider(JSONObject ids, String provider) {
        if (ids == null) return "";
        Iterator<String> keys = ids.keys(); String value = "";
        while (keys.hasNext()) {
            String key = keys.next();
            if (provider.equalsIgnoreCase(key)) {
                Object raw = ids.opt(key);
                value = raw instanceof String ? (String) raw : "tmdb".equals(provider) && raw instanceof Number ? raw.toString() : "";
                break;
            }
        }
        value = value.trim().toLowerCase(Locale.ROOT);
        if ("tmdb".equals(provider)) {
            if (!value.matches("[0-9]{1,18}")) return "";
            value = value.replaceFirst("^0+", ""); return value;
        }
        return value.matches("tt[0-9]+") ? value : "";
    }
    private static String text(JSONObject object, String key) {
        Object value = object == null ? null : object.opt(key);
        return value instanceof String ? (String) value : "";
    }
    private static String part(String value) { return value.length() + ":" + value; }
    private static String safe(String value) { return value == null ? "" : value; }
}
