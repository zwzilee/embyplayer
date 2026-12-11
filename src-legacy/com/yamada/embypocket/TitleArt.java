package com.yamada.embypocket;

/**
 * Last-known title wordmark URLs, keyed by server + item.
 *
 * The detail page already fetches the item with ImageTags and ParentLogo fields, so the player
 * can reuse that instead of issuing a second metadata request for every playback. The entry is a
 * fully built image URL (api_key included), so loading it needs no account lookup at all.
 */
final class TitleArt {

    /** One loaded wordmark: the url plus the width it was decoded at (ImgLoader keys on both). */
    static final class Entry {
        final String url;
        final int width;
        Entry(String url, int width) { this.url = url; this.width = width; }
    }

    private static final int LIMIT = 96;
    private static final java.util.LinkedHashMap<String, Entry> CACHE =
            new java.util.LinkedHashMap<String, Entry>(LIMIT, .75f, true) {
                @Override protected boolean removeEldestEntry(java.util.Map.Entry<String, Entry> eldest) {
                    return size() > LIMIT;
                }
            };

    private TitleArt() {
    }

    private static String key(String serverId, String itemId) {
        return (serverId == null ? "" : serverId) + "|" + (itemId == null ? "" : itemId);
    }

    static synchronized void remember(String serverId, String itemId, String url, int width) {
        if (serverId == null || itemId == null || itemId.isEmpty()) return;
        if (url == null || url.isEmpty()) {
            CACHE.remove(key(serverId, itemId));
            return;
        }
        CACHE.put(key(serverId, itemId), new Entry(url, Math.max(1, width)));
    }

    /** Null when nothing was seen for this item yet. */
    static synchronized Entry recall(String serverId, String itemId) {
        if (itemId == null || itemId.isEmpty()) return null;
        return CACHE.get(key(serverId, itemId));
    }

    static synchronized void clear() {
        CACHE.clear();
    }
}
