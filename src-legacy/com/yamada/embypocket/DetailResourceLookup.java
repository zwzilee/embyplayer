package com.yamada.embypocket;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.json.JSONArray;
import org.json.JSONObject;

/** Blocking, read-only lookup on one remote account. The caller owns scheduling. */
final class DetailResourceLookup {
    private static final int CATALOG_LIMIT = 64, CATALOG_PAGES = 3, EPISODE_LIMIT = 128, EPISODE_PAGES = 4;
    private static final int SERIES_LIMIT = 8, DETAIL_LIMIT = 12, TIMEOUT_SECONDS = 12;
    private static final String[] PROVIDERS = {"tmdb", "imdb", "tvdb"};
    private static final String SEASON = "ParentIndexNumber", EPISODE = "IndexNumber";
    private static final Result NONE = new Result(Collections.<Entry>emptyList(), false);

    private DetailResourceLookup() {}

    static final class Result {
        final List<Entry> entries;
        final boolean failed;

        private Result(List<Entry> entries, boolean failed) {
            this.entries = Collections.unmodifiableList(entries);
            this.failed = failed;
        }
    }

    static final class Entry {
        final Server server;
        final JSONObject item, source;
        final String itemId, sourceId, key;

        Entry(Server server, JSONObject item, JSONObject source) {
            this.server = server;
            this.item = item;
            this.source = source;
            itemId = id(item);
            sourceId = id(source);
            String account = present(server.id) ? "id:" + server.id : "endpoint:" + UUID.nameUUIDFromBytes(
                    (part(EmbyApi.base(server)) + part(server.userId)).getBytes(StandardCharsets.UTF_8));
            key = part(account) + part(itemId) + part(sourceId);
        }
    }

    /** Keep the selected account's effective route all the way to playback/reporting. */
    static Server playbackAccount(Server target) {
        Server account = EmbyApi.playbackServer(target);
        account.url = target.root();
        if (account.deviceId == null || account.deviceId.isEmpty())
            account.deviceId = EmbyApi.deviceId(target.url + target.username);
        return account;
    }

    static Result lookup(Server target, JSONObject media, JSONObject series) {
        boolean episode = isType(media, "Episode");
        if (!episode && !isType(media, "Movie")) return NONE;
        int season = episode ? number(media, SEASON) : -1;
        int index = episode ? number(media, EPISODE) : -1;
        if (episode && (season < 0 || index < 0)) return NONE;
        Identity wanted = episode ? seriesIdentity(media, series)
                : new Identity(text(media, "Name"), year(media), ids(media, "ProviderIds"));
        if (wanted.ids.inconsistent || (wanted.providerFilter.isEmpty() && !wanted.hasTitle())) return NONE;
        if (target == null || !present(target.url) || !present(target.userId) || !present(target.token)) {
            return new Result(Collections.<Entry>emptyList(), true);
        }

        Lookup run = new Lookup(target);
        try {
            List<JSONObject> matches = run.find(wanted, episode ? "Series" : "Movie");
            if (episode) {
                Ids episodeIds = ids(media, "ProviderIds");
                if (matches.size() > SERIES_LIMIT) run.partial = true;
                for (int i = 0; i < Math.min(SERIES_LIMIT, matches.size()); i++) {
                    try {run.episodes(itemId(matches.get(i)), season, index, episodeIds);}
                    catch (IOException failed) {run.partial = true;}
                }
            } else {
                for (JSONObject item : matches) run.addAvailable(item, wanted, "", -1, -1, null);
            }
            return run.result(run.partial);
        } catch (IOException ignored) {
            return run.result(true);
        }
    }

    private static final class Lookup {
        final Server target;
        final String itemsPath;
        final Map<String, Entry> entries = new LinkedHashMap<>();
        final Set<String> detailed = new HashSet<>();
        int detailsLeft = DETAIL_LIMIT;
        boolean partial;

        Lookup(Server target) {
            this.target = target;
            itemsPath = "Users/" + EmbyApi.enc(target.userId) + "/Items";
        }

        Result result(boolean failed) {
            return new Result(new ArrayList<>(entries.values()), failed);
        }

        List<JSONObject> find(Identity wanted, String type) throws IOException {
            String query = "Recursive=true&IncludeItemTypes=" + type + "&EnableImages=false&Fields=ProviderIds,ProductionYear"
                    + ("Movie".equals(type) ? ",MediaSources,MediaStreams,UserData&EnableUserData=true" : "");
            Exact exact = new Exact();
            List<JSONObject> byId = Collections.emptyList();
            boolean providerRejected = false;
            if (!wanted.providerFilter.isEmpty()) {
                try {
                    Page found = catalog(query + "&AnyProviderIdEquals=" + EmbyApi.enc(wanted.providerFilter), type);
                    byId = found.items;
                    exact.check(wanted.ids, byId);
                    if (!exact.hits.isEmpty()) {
                        if (!found.complete) partial = true;
                        return exact.matches();
                    }
                } catch (LookupHttpException error) {
                    // Older or customized catalogues may reject the optional provider filter.
                    if (error.status != 400 && error.status != 422 && error.status != 501) throw error;
                    providerRejected = true;
                }
            }
            if (wanted.normalized.isEmpty()) {
                if (providerRejected) partial = true;
                return Collections.emptyList();
            }
            Page titles = catalog(query + "&SearchTerm=" + EmbyApi.enc(wanted.title), type);
            // Verify returned provider IDs locally even when a server ignores its filter.
            exact.check(wanted.ids, titles.items);
            if (!exact.hits.isEmpty() || exact.disputed) {
                if (!titles.complete) partial = true;
                return exact.matches();
            }
            if (!titles.complete) {partial = true;return Collections.emptyList();}
            if (!wanted.hasTitle()) return Collections.emptyList();

            String uniqueId = null;
            JSONObject match = null;
            Ids observed = new Ids();
            // A second same-name row with missing year could also be the wanted item.
            for (List<JSONObject> candidates : Arrays.asList(titles.items, byId)) {
                for (JSONObject item : candidates) {
                    if (!wanted.normalized.equals(normalize(text(item, "Name")))) continue;
                    int otherYear = year(item);
                    if (otherYear > 0 && otherYear != wanted.year) continue;
                    Ids other = ids(item, "ProviderIds");
                    if (wanted.ids.conflicts(other)) return Collections.emptyList();
                    String id = itemId(item);
                    if (uniqueId != null && !uniqueId.equals(id)) return Collections.emptyList();
                    uniqueId = id;
                    observed.include(other);
                    if (otherYear == wanted.year && candidates == titles.items) match = item;
                }
            }
            return match == null || observed.inconsistent ? Collections.<JSONObject>emptyList()
                    : Collections.singletonList(match);
        }

        Page catalog(String query, String type) throws IOException {
            List<JSONObject> items = new ArrayList<>();
            int start = 0;
            for (int i = 0; i < CATALOG_PAGES; i++) {
                Page next = page(itemsPath, query, type, start, CATALOG_LIMIT);
                items.addAll(next.items);
                start += next.consumed;
                if (next.complete || next.consumed == 0) return new Page(items, next.complete, start);
            }
            return new Page(items, false, start);
        }

        void episodes(String seriesId, int season, int index, Ids episodeIds) throws IOException {
            String path = "Shows/" + EmbyApi.enc(seriesId) + "/Episodes";
            String query = "UserId=" + EmbyApi.enc(target.userId) + "&Season=" + season + "&IsMissing=false"
                    + "&MinIndexNumber=" + index + "&EnableImages=false&EnableUserData=true"
                    + "&Fields=SeriesId,ParentIndexNumber,IndexNumber,ProviderIds,MediaSources,MediaStreams,UserData";
            int start = 0;
            for (int i = 0; i < EPISODE_PAGES; i++) {
                Page page = page(path, query, "Episode", start, EPISODE_LIMIT);
                for (JSONObject item : page.items) {
                    if (inSeries(item, seriesId) && number(item, SEASON) == season && number(item, EPISODE) == index
                            && !episodeIds.conflicts(ids(item, "ProviderIds"))) {
                        addAvailable(item, null, seriesId, season, index, episodeIds);
                    }
                }
                if (page.complete) return;
                if (page.consumed == 0) break;
                start += page.consumed;
            }
            partial = true;
        }

        void addAvailable(JSONObject item, Identity movie, String seriesId, int season, int index, Ids episodeIds) {
            try {add(item, movie, seriesId, season, index, episodeIds);}
            catch (IOException failed) {partial = true;}
        }

        void add(JSONObject item, Identity movie, String seriesId, int season, int index, Ids episodeIds) throws IOException {
            List<JSONObject> sources = DetailData.sources(item);
            if (sources.isEmpty() && detailed.add(itemId(item))) {
                if (detailsLeft == 0) {partial = true;return;}
                --detailsLeft;
                checkInterrupted();
                JSONObject detail = body(EmbyApi.itemDetail(target, itemId(item)));
                String type = text(detail, "Type");
                if (!itemId(item).equals(itemId(detail)) || (!type.isEmpty() && !isType(detail, text(item, "Type")))) {
                    throw new IOException();
                }
                if (movie == null) {
                    if (!inSeries(detail, seriesId) || (hasValue(detail, SEASON) && number(detail, SEASON) != season)
                            || (hasValue(detail, EPISODE) && number(detail, EPISODE) != index)
                            || episodeIds.conflicts(ids(detail, "ProviderIds"))) return;
                } else if (!matchesMovieDetail(movie, item, detail)) {
                    return;
                }
                item = detail;
                sources = DetailData.sources(item);
            }
            for (JSONObject source : sources) {
                Entry entry = new Entry(target, item, source);
                if (!entry.sourceId.isEmpty() && !entries.containsKey(entry.key)) entries.put(entry.key, entry);
            }
        }

        Page page(String path, String query, String type, int start, int limit) throws IOException {
            checkInterrupted();
            JSONObject json = body(EmbyApi.raw(target, "GET", path,
                    query + "&StartIndex=" + start + "&Limit=" + limit + "&EnableTotalRecordCount=true", null, TIMEOUT_SECONDS));
            JSONArray rows = json.optJSONArray("Items");
            if (rows == null) throw new IOException();
            int consumed = Math.min(rows.length(), limit);
            List<JSONObject> items = new ArrayList<>();
            for (int i = 0; i < consumed; i++) {
                JSONObject row = rows.optJSONObject(i);
                if (row == null) throw new IOException();
                if (isType(row, type) && !itemId(row).isEmpty()) items.add(row);
            }
            int total = number(json, "TotalRecordCount");
            boolean complete = rows.length() <= limit && (total >= 0
                    ? total == start + consumed : consumed < limit);
            return new Page(items, complete, consumed);
        }
    }

    private static final class Page {
        final List<JSONObject> items;
        final boolean complete;
        final int consumed;

        Page(List<JSONObject> items, boolean complete, int consumed) {
            this.items = items;
            this.complete = complete;
            this.consumed = consumed;
        }
    }

    private static final class Identity {
        final String title, normalized, providerFilter;
        final int year;
        final Ids ids;

        Identity(String title, int year, Ids ids) {
            this.title = title;
            normalized = normalize(title);
            this.year = year;
            this.ids = ids;
            providerFilter = ids.filter();
        }

        boolean hasTitle() { return year > 0 && !normalized.isEmpty(); }
    }

    private static Identity seriesIdentity(JSONObject episode, JSONObject series) {
        String seriesType = text(series, "Type");
        String expected = text(episode, "SeriesId"), supplied = itemId(series);
        if (series == episode || (!seriesType.isEmpty() && !isType(series, "Series"))
                || (!supplied.isEmpty() && (supplied.equals(itemId(episode))
                        || (!expected.isEmpty() && !expected.equals(supplied))))) {
            series = null;
        }
        Ids wanted = ids(series, "ProviderIds");
        wanted.include(ids(episode, "SeriesProviderIds"));
        String title = text(series, "Name");
        int y = year(series);
        if (y == 0) y = knownYear(number(episode, "SeriesProductionYear"));
        return new Identity(title.isEmpty() ? text(episode, "SeriesName") : title, y, wanted);
    }

    private static final class Exact {
        final Map<String, JSONObject> hits = new LinkedHashMap<>();
        final Ids agreed = new Ids();
        boolean disputed;

        void check(Ids wanted, List<JSONObject> items) {
            for (JSONObject item : items) {
                Ids other = ids(item, "ProviderIds");
                if (!wanted.overlaps(other)) continue;
                if (wanted.conflicts(other)) {
                    disputed = true;
                } else {
                    agreed.include(other);
                    hits.put(itemId(item), item);
                }
            }
        }

        List<JSONObject> matches() {
            // Some libraries split one verified title into multiple local items. Keep them only
            // if they don't disagree with one another on IDs absent from the original item.
            return agreed.inconsistent ? Collections.<JSONObject>emptyList() : new ArrayList<>(hits.values());
        }
    }

    private static final class Ids {
        private final String[] values = new String[PROVIDERS.length];
        boolean inconsistent;

        void put(int i, String value) {
            if (value == null || value.isEmpty()) return;
            if (values[i] == null) values[i] = value;
            else if (!values[i].equals(value)) inconsistent = true;
        }

        void include(Ids other) {
            inconsistent |= other.inconsistent;
            for (int i = 0; i < values.length; i++) put(i, other.values[i]);
        }

        boolean overlaps(Ids other) {
            for (int i = 0; i < values.length; i++)
                if (values[i] != null && values[i].equals(other.values[i])) return true;
            return false;
        }

        boolean conflicts(Ids other) {
            if (inconsistent || other.inconsistent) return true;
            for (int i = 0; i < values.length; i++)
                if (values[i] != null && other.values[i] != null && !values[i].equals(other.values[i])) return true;
            return false;
        }

        String filter() {
            StringBuilder query = new StringBuilder();
            for (int i = 0; i < values.length; i++) {
                if (values[i] == null) continue;
                if (query.length() > 0) query.append(',');
                query.append(PROVIDERS[i]).append('.').append(values[i]);
            }
            return query.toString();
        }
    }

    private static Ids ids(JSONObject item, String field) {
        Ids ids = new Ids();
        JSONObject map = item == null ? null : item.optJSONObject(field);
        if (map == null) return ids;
        Iterator<String> keys = map.keys();
        while (keys.hasNext()) {
            String key = keys.next();
            for (int i = 0; i < PROVIDERS.length; i++) {
                if (PROVIDERS[i].equalsIgnoreCase(key)) ids.put(i, providerId(map.opt(key), i == 1));
            }
        }
        return ids;
    }

    private static String providerId(Object raw, boolean imdb) {
        if (!(raw instanceof String) && (imdb || !(raw instanceof Number))) return "";
        String id = raw.toString().trim().toLowerCase(Locale.ROOT);
        if (imdb && !id.startsWith("tt")) return "";
        String digits = imdb ? id.substring(2) : id;
        if (!digits.matches("[0-9]{1,18}")) return "";
        String significant = digits.replaceFirst("^0+", "");
        return significant.isEmpty() ? "" : (imdb ? id : significant);
    }

    private static boolean matchesMovieDetail(Identity wanted, JSONObject item, JSONObject detail) {
        Ids listed = ids(item, "ProviderIds"), hydrated = ids(detail, "ProviderIds");
        if (wanted.ids.conflicts(hydrated) || listed.conflicts(hydrated)) return false;
        if (wanted.ids.overlaps(listed) || wanted.ids.overlaps(hydrated)) return true;
        String title = normalize(text(detail, "Name"));
        int y = year(detail);
        return (title.isEmpty() || wanted.normalized.equals(title)) && (y == 0 || y == wanted.year);
    }

    private static boolean inSeries(JSONObject item, String seriesId) {
        String claimed = text(item, "SeriesId");
        // The Shows/{id}/Episodes route provides the scope when SeriesId is not projected.
        return !item.optBoolean("IsMissing", false) && (claimed.isEmpty() || seriesId.equals(claimed));
    }

    private static final class LookupHttpException extends IOException {
        final int status;
        LookupHttpException(int status) {this.status = status;}
    }

    private static JSONObject body(JSONObject envelope) throws IOException {
        if (envelope == null) throw new IOException();
        int status = number(envelope, "status");
        if (hasValue(envelope, "status") && (status < 200 || status >= 300)) throw new LookupHttpException(status);
        if (!envelope.optBoolean("ok", false) || hasValue(envelope, "error")) throw new IOException();
        JSONObject json = envelope.optJSONObject("json");
        if (json == null) throw new IOException();
        return json;
    }

    private static void checkInterrupted() throws IOException {
        if (Thread.currentThread().isInterrupted()) throw new IOException();
    }

    private static boolean isType(JSONObject item, String type) { return type.equalsIgnoreCase(text(item, "Type")); }
    private static String itemId(JSONObject item) { return id(item); }
    private static String id(JSONObject item) {
        String value = text(item, "Id");
        return "null".equalsIgnoreCase(value) ? "" : value;
    }
    private static int year(JSONObject item) { return knownYear(number(item, "ProductionYear")); }
    private static int knownYear(int year) { return year > 0 && year <= 9999 ? year : 0; }

    private static int number(JSONObject json, String key) {
        Object raw = json == null ? null : json.opt(key);
        if (raw instanceof Number) {
            double value = ((Number) raw).doubleValue();
            return value >= 0 && value <= Integer.MAX_VALUE && value == (int) value ? (int) value : -1;
        }
        if (!(raw instanceof String)) return -1;
        String string = ((String) raw).trim();
        if (!string.matches("[0-9]{1,10}")) return -1;
        try { return Integer.parseInt(string); } catch (NumberFormatException ignored) { return -1; }
    }

    private static boolean hasValue(JSONObject item, String key) { return item.has(key) && !item.isNull(key); }
    private static boolean present(String value) { return value != null && !value.trim().isEmpty(); }
    private static String text(JSONObject item, String key) {
        Object value = item == null ? null : item.opt(key);
        return value instanceof String ? ((String) value).trim() : "";
    }
    private static String normalize(String title) {
        return Normalizer.normalize(title, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT)
                .replaceAll("[\\p{Z}\\s]+", " ").trim();
    }
    private static String part(String value) { return value == null ? "0:" : value.length() + ":" + value; }
}
