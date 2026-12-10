package com.yamada.embypocket;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * 采集模块的持久化。模块是一段跑在 Rhino 里的 JS，元数据由模块自己写进
 * {@code Widget.metadata}；这里只管存地址和最近一次读到的标题，内容不缓存。
 */
final class ModuleStore {

    private static final String PREF = "bp_modules";

    static final class Item {
        String id = "";
        String url = "";
        String name = "";
        String version = "";
        String description = "";
        boolean enabled = true;
        long checkedAt;

        JSONObject toJson() throws Exception {
            JSONObject o = new JSONObject();
            o.put("id", id);
            o.put("url", url);
            o.put("name", name);
            o.put("version", version);
            o.put("description", description);
            o.put("enabled", enabled);
            o.put("checkedAt", checkedAt);
            return o;
        }

        static Item fromJson(JSONObject o) {
            Item it = new Item();
            it.id = o.optString("id", UUID.randomUUID().toString());
            it.url = o.optString("url", "");
            it.name = o.optString("name", "");
            it.version = o.optString("version", "");
            it.description = o.optString("description", "");
            it.enabled = o.optBoolean("enabled", true);
            it.checkedAt = o.optLong("checkedAt", 0L);
            return it;
        }

        String label() {
            if (name != null && !name.isEmpty()) return name;
            String u = url == null ? "" : url;
            int slash = u.lastIndexOf('/');
            return slash >= 0 && slash + 1 < u.length() ? u.substring(slash + 1) : u;
        }
    }

    private ModuleStore() {}

    private static SharedPreferences prefs(Context c) {
        return c.getApplicationContext().getSharedPreferences(PREF, Context.MODE_PRIVATE);
    }

    static List<Item> list(Context c) {
        List<Item> out = new ArrayList<>();
        String raw = prefs(c).getString("items", "[]");
        try {
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o != null) out.add(Item.fromJson(o));
            }
        } catch (Exception ignored) {}
        return out;
    }

    static void save(Context c, List<Item> items) {
        JSONArray arr = new JSONArray();
        for (Item it : items) {
            try { arr.put(it.toJson()); } catch (Exception ignored) {}
        }
        prefs(c).edit().putString("items", arr.toString()).apply();
    }

    static void upsert(Context c, Item item) {
        List<Item> items = list(c);
        if (item.id == null || item.id.isEmpty()) item.id = UUID.randomUUID().toString();
        boolean replaced = false;
        for (int i = 0; i < items.size(); i++) {
            if (items.get(i).id.equals(item.id)) { items.set(i, item); replaced = true; break; }
        }
        if (!replaced) items.add(item);
        save(c, items);
    }

    static void remove(Context c, String id) {
        List<Item> items = list(c);
        for (int i = items.size() - 1; i >= 0; i--) {
            if (items.get(i).id.equals(id)) items.remove(i);
        }
        save(c, items);
    }

    static boolean hasUrl(Context c, String url) {
        for (Item it : list(c)) {
            if (it.url != null && it.url.equals(url)) return true;
        }
        return false;
    }
}
