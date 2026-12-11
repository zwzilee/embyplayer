package com.yamada.embypocket;

import android.content.*;
import java.util.*;
import org.json.*;

/** JSON-file-backed store for servers + settings + favorites. */
public final class Store {

    private static final String FILE = "embypocket.json";
    private final Context ctx;
    private JSONObject root;

    public Store(Context c) {
        this.ctx = c.getApplicationContext();
        this.root = new JSONObject();
        load();
    }

    private java.io.File file() {
        return new java.io.File(ctx.getFilesDir(), FILE);
    }

    public synchronized void load() {
        try {
            java.io.File f = file();
            if (!f.exists()) { root = new JSONObject(); return; }
            byte[] buf = new byte[(int) f.length()];
            java.io.FileInputStream in = new java.io.FileInputStream(f);
            int off = 0;
            while (off < buf.length) {
                int n = in.read(buf, off, buf.length - off);
                if (n <= 0) break;
                off += n;
            }
            in.close();
            root = new JSONObject(new String(buf, 0, off, "UTF-8"));
        } catch (Exception e) {
            root = new JSONObject();
        }
    }

    public synchronized void save() {
        try {
            java.io.FileOutputStream out = new java.io.FileOutputStream(file());
            out.write(root.toString().getBytes("UTF-8"));
            out.flush();
            out.close();
        } catch (Exception ignored) {}
    }

    // ------------------------------------------------------------- servers

    public synchronized List<Server> servers() {
        List<Server> list = new ArrayList<>();
        JSONArray a = root.optJSONArray("servers");
        if (a == null) return list;
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            if (o != null) list.add(Server.fromJson(o));
        }
        return list;
    }

    public synchronized Server server(String id) {
        if (id == null) return null;
        for (Server s : servers()) if (id.equals(s.id)) return s;
        return null;
    }

    public synchronized void putServer(Server s) {
        List<Server> list = servers();
        boolean replaced = false;
        if (ServerBlock.blocked(s)) {
            // Already known? Leave the record alone. New import? Refuse - every path funnels here.
            for (Server existing : list) if (existing.id.equals(s.id)) replaced = true;
            if (replaced) { for (int i = 0; i < list.size(); i++) if (list.get(i).id.equals(s.id)) list.set(i, s); saveServers(list); }
            return;
        }
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i).id.equals(s.id)) { list.set(i, s); replaced = true; break; }
        }
        if (!replaced) list.add(s);
        saveServers(list);
    }

    public synchronized void removeServer(String id) {
        List<Server> list = servers();
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i).id.equals(id)) { list.remove(i); break; }
        }
        saveServers(list);
    }

    public synchronized void saveServers(List<Server> list) {
        try {
            JSONArray a = new JSONArray();
            for (Server s : list) a.put(s.toJson());
            root.put("servers", a);
            save();
        } catch (Exception ignored) {}
    }

    public synchronized void reorder(List<String> ids) {
        List<Server> list = servers();
        List<Server> out = new ArrayList<>();
        for (String id : ids) {
            for (Server s : list) if (s.id.equals(id)) { out.add(s); break; }
        }
        for (Server s : list) {
            boolean seen = false;
            for (Server o : out) if (o.id.equals(s.id)) { seen = true; break; }
            if (!seen) out.add(s);
        }
        saveServers(out);
    }

    // ------------------------------------------------------------ settings

    public synchronized JSONObject settings() {
        JSONObject o = root.optJSONObject("settings");
        if (o == null) {
            o = new JSONObject();
            try { root.put("settings", o); } catch (Exception ignored) {}
        }
        // Built-in cores are the default: the app ships ExoPlayer and libmpv, so there
        // is no reason to hand playback to another package unless the user asks for it.
        if (!o.has("play_mode")) putQuiet(o, "play_mode", "internal");
        if (!o.has("player_core")) putQuiet(o, "player_core", "exo");
        return o;
    }

    private static void putQuiet(JSONObject o, String k, Object v) {
        try { o.put(k, v); } catch (Exception ignored) {}
    }

    public synchronized void mergeSettings(JSONObject patch) {
        try {
            JSONObject cur = settings();
            Iterator<String> it = patch.keys();
            while (it.hasNext()) {
                String k = it.next();
                cur.put(k, patch.get(k));
            }
            root.put("settings", cur);
            save();
        } catch (Exception ignored) {}
    }

    public synchronized String setting(String key, String def) {
        return settings().optString(key, def);
    }

    // ----------------------------------------------------------- favorites

    public synchronized JSONObject favorites() {
        JSONObject o = root.optJSONObject("favorites");
        return o == null ? new JSONObject() : o;
    }

    public synchronized void toggleFavorite(String serverId, String itemId, JSONObject item, boolean on) {
        try {
            JSONObject favs = favorites();
            JSONArray a = favs.optJSONArray(serverId);
            if (a == null) a = new JSONArray();
            JSONArray out = new JSONArray();
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.optJSONObject(i);
                if (o != null && !itemId.equals(o.optString("Id"))) out.put(o);
            }
            if (on && item != null) {
                item.put("_server_id", serverId);
                item.put("_fav_at", System.currentTimeMillis());
                out.put(item);
            }
            favs.put(serverId, out);
            root.put("favorites", favs);
            save();
        } catch (Exception ignored) {}
    }

    // ------------------------------------------------------------- export

    public synchronized String dump() {
        return root.toString();
    }

    public synchronized void replaceAll(String json) throws JSONException {
        root = new JSONObject(json);
        save();
    }
}
