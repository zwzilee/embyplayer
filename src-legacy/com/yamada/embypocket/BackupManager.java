package com.yamada.embypocket;

import android.content.Context;
import android.content.SharedPreferences;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.List;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * One portable backup file for everything this app keeps on the device.
 *
 * Layout (JSON, UTF-8, extension .bpbackup):
 * {
 *   "format": "bp-player-backup", "version": 1, "createdAt": 1690000000000,
 *   "servers": [ ...Server.toJson()... ],
 *   "settings": {...Store settings...},
 *   "prefs": { "player_prefs": {...}, "mpv_prefs": {...}, "resume_hidden": {...} }
 * }
 *
 * The file carries access tokens, so it must never be shared publicly.
 */
final class BackupManager {
    /** Set by the UI right before a restore so encrypted backups can be opened. */
    static String pendingPassword = null;

    /** True when this text looks like our encrypted envelope (the UI asks for a password). */
    static boolean needsPassword(String text) {
        if (text == null) return false;
        // Cheap marker check first: the caller may hand us a truncated head, which would
        // fail JSON parsing even though the file is clearly ours.
        if (text.contains("\"bp-player-backup-enc\"")) return true;
        try { return BackupCrypto.matches(new JSONObject(text.trim())); }
        catch (Throwable t) { return false; }
    }

    static final String FORMAT = "bp-player-backup";
    static final int VERSION = 1;
    static final String EXT = ".bpbackup";

    /** Preference files worth restoring; per-device caches are deliberately excluded. */
    private static final String[] PREFS = {"player_prefs", "mpv_prefs", "resume_hidden"};

    private BackupManager() {}

    static String suggestedName() {
        java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("yyyyMMdd-HHmm", java.util.Locale.US);
        return "BP-PLAYER-" + f.format(new java.util.Date()) + EXT;
    }

    /** Builds the whole backup as one JSON document. */
    static JSONObject build(Context c) throws Exception {
        Store store = PocketApp.store();
        JSONObject root = new JSONObject();
        root.put("format", FORMAT);
        root.put("version", VERSION);
        root.put("createdAt", System.currentTimeMillis());

        JSONArray servers = new JSONArray();
        List<Server> list = store.servers();
        if (list != null) for (Server s : list) if (s != null) servers.put(s.toJson());
        root.put("servers", servers);
        root.put("settings", store.settings() == null ? new JSONObject() : store.settings());

        JSONObject prefs = new JSONObject();
        for (String name : PREFS) prefs.put(name, dumpPrefs(c, name));
        root.put("prefs", prefs);
        return root;
    }

    static void write(Context c, OutputStream out, String password) throws Exception {
        String plain = build(c).toString();
        String payload = (password == null || password.isEmpty())
                ? plain : BackupCrypto.seal(plain, password);
        out.write(payload.getBytes("UTF-8"));
        out.flush();
    }

    static byte[] readBytes(InputStream in) throws Exception {
        java.io.ByteArrayOutputStream buf = new java.io.ByteArrayOutputStream();
        byte[] b = new byte[8192];
        int n;
        while ((n = in.read(b)) > 0) buf.write(b, 0, n);
        return buf.toByteArray();
    }

    static String readText(InputStream in) throws Exception {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        byte[] b = new byte[8192];
        int n;
        while ((n = in.read(b)) > 0) buf.write(b, 0, n);
        return new String(buf.toByteArray(), "UTF-8");
    }

    /**
     * Restores a backup. Returns a short human summary.
     * Servers are merged by id so restoring onto a device that already has them does not duplicate.
     */
    /**
     * Restores from raw bytes, unwrapping the containers the other clients use:
     * gzip, and zip archives that keep their JSON inside.
     */
    static String importAnyBytes(Context c, byte[] data, String name) throws Exception {
        if (data == null || data.length == 0) throw new IllegalArgumentException(name + " 是空文件");
        // gzip
        if (data.length > 2 && (data[0] & 0xff) == 0x1f && (data[1] & 0xff) == 0x8b) {
            java.util.zip.GZIPInputStream in = new java.util.zip.GZIPInputStream(
                    new java.io.ByteArrayInputStream(data));
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            byte[] b = new byte[8192]; int n;
            while ((n = in.read(b)) > 0) out.write(b, 0, n);
            in.close();
            return importAnyBytes(c, out.toByteArray(), name);
        }
        // zip: take the first .json entry, which is where these clients keep the manifest
        if (data.length > 4 && data[0] == 'P' && data[1] == 'K') {
            java.util.zip.ZipInputStream zin = new java.util.zip.ZipInputStream(
                    new java.io.ByteArrayInputStream(data));
            java.util.zip.ZipEntry e;
            while ((e = zin.getNextEntry()) != null) {
                if (e.isDirectory()) continue;
                String entry = e.getName().toLowerCase(java.util.Locale.ROOT);
                if (!entry.endsWith(".json")) continue;
                java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
                byte[] b = new byte[8192]; int n;
                while ((n = zin.read(b)) > 0) out.write(b, 0, n);
                zin.close();
                return importAny(c, new String(out.toByteArray(), "UTF-8"));
            }
            zin.close();
            throw new IllegalArgumentException(name + " 里没有 JSON 数据（可能是加密备份）");
        }
        String text = new String(data, "UTF-8");
        String trimmed = text.trim();
        if (!trimmed.startsWith("{") && !trimmed.startsWith("[")) {
            throw new IllegalArgumentException(name + " 不是文本备份（前 16 字节："
                    + preview(data) + "）");
        }
        try {
            return importAny(c, text);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(name + " 结构未识别（开头：" + head(trimmed) + "）");
        }
    }

    private static String preview(byte[] data) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < Math.min(16, data.length); i++) {
            b.append(String.format(java.util.Locale.US, "%02X", data[i]));
        }
        return b.toString();
    }

    private static String head(String text) {
        return text.length() > 90 ? text.substring(0, 90).replace('\n', ' ') + "…" : text;
    }

    /** Restores our own backup, or imports one from another player if it is not ours. */
    static String importAny(Context c, String text) throws Exception {
        try {
            JSONObject root = new JSONObject(text.trim());
            if (BackupCrypto.matches(root)) {
                if (pendingPassword == null || pendingPassword.isEmpty()) {
                    throw new IllegalArgumentException("这个备份已加密，请先输入密码");
                }
                return restore(c, BackupCrypto.open(root, pendingPassword));
            }
            if (FORMAT.equals(root.optString("format"))) return restore(c, text);
        } catch (Throwable ignored) {}
        return importForeign(c, text);
    }

    static String restore(Context c, String text) throws Exception {
        JSONObject root = new JSONObject(text.trim());
        if (!FORMAT.equals(root.optString("format"))) {
            throw new IllegalArgumentException("不是 BP PLAYER 的备份文件");
        }
        if (root.optInt("version", 0) > VERSION) {
            throw new IllegalArgumentException("备份来自更新的版本，请先升级 App");
        }
        Store store = PocketApp.store();
        int added = 0, updated = 0;
        JSONArray servers = root.optJSONArray("servers");
        if (servers != null) for (int i = 0; i < servers.length(); i++) {
            JSONObject o = servers.optJSONObject(i);
            if (o == null || o.optString("id").isEmpty()) continue;
            Server s = Server.fromJson(o);
            boolean exists = store.server(s.id) != null;
            store.putServer(s);
            if (exists) updated++; else added++;
        }
        JSONObject settings = root.optJSONObject("settings");
        if (settings != null) store.mergeSettings(settings);

        JSONObject prefs = root.optJSONObject("prefs");
        if (prefs != null) for (String name : PREFS) {
            JSONObject bag = prefs.optJSONObject(name);
            if (bag != null) loadPrefs(c, name, bag);
        }
        return "已还原 " + (added + updated) + " 台服务器（新增 " + added + "，更新 " + updated + "）";
    }

    /**
     * Imports a backup exported by another player. Field names follow what Yumilo accepts:
     * url/host/path/nowAddress/originalAddress for the address, user_name/username/account for
     * the user, access_token/token for the token, and CapyPlayer keeps rows under
     * tables.media_server_resources.
     */
    static String importForeign(Context c, String text) throws Exception {
        String trimmed = text.trim();
        if (trimmed.startsWith("{")) return importForeignObject(c, new JSONObject(trimmed));
        if (trimmed.startsWith("[")) return importForeignArray(c, new JSONArray(trimmed), "未知来源");
        throw new IllegalArgumentException("不是可识别的备份文件");
    }

    private static String importForeignObject(Context c, JSONObject root) throws Exception {
        // Every client nests differently, so instead of matching one shape we walk the whole
        // document and pick up any array whose entries look like a server record.
        List<JSONObject> found = new ArrayList<>();
        collectServers(root, found, 0);
        if (!found.isEmpty()) {
            JSONArray rows = new JSONArray();
            for (JSONObject o : found) rows.put(o);
            return importForeignArray(c, rows, guessSource(root));
        }
        if (YambyBackup.matches(root)) {
            try {
                JSONArray rows = YambyBackup.servers(root);
                return importForeignArray(c, rows, "Yamby");
            } catch (Exception e) {
                throw new IllegalArgumentException("Yamby 备份解密失败：" + e.getMessage());
            }
        }
        if (CapyBackup.matches(root)) {
            try {
                JSONArray rows = CapyBackup.servers(root);
                return importForeignArray(c, rows, "CapyPlayer");
            } catch (Exception e) {
                throw new IllegalArgumentException("CapyPlayer 备份读取失败：" + e.getMessage());
            }
        }
        if (HillsBackup.matches(root)) {
            try {
                JSONArray rows = HillsBackup.servers(root);
                return importForeignArray(c, rows, "Hills");
            } catch (Exception e) {
                throw new IllegalArgumentException("Hills 备份解密失败：" + e.getMessage());
            }
        }
        // Hills v3 wraps every section (serversData/settings/iconPacks) as a base64 blob whose
        // key is derived with PBKDF2 from a keyBag kept in the app's own protected storage, so
        // another app cannot read it. Say that plainly instead of "unknown structure".
        if (root.has("serversData") || (root.has("version") && root.has("data") && root.has("settings"))) {
            throw new IllegalArgumentException(
                    "Hills v3 备份是加密的（服务器数据在 serversData 里），密钥只存在 Hills 自己进程内，"
                            + "其他 App 无法解密。请在 Hills 里导出旧版(明文)备份，或直接在 Hills 中还原。");
        }
        throw new IllegalArgumentException("无法识别这个备份文件的结构（顶层字段："
                + keysOf(root) + "）");
    }

    /** Depth-limited scan for arrays of objects that carry an address field. */
    private static void collectServers(Object node, List<JSONObject> out, int depth) {
        if (node == null || depth > 4 || out.size() > 500) return;
        if (node instanceof JSONArray) {
            JSONArray arr = (JSONArray) node;
            for (int i = 0; i < arr.length(); i++) {
                Object item = arr.opt(i);
                if (item instanceof JSONObject) {
                    JSONObject o = (JSONObject) item;
                    if (looksLikeServer(o)) {
                        if (!out.contains(o)) out.add(o);
                        continue;
                    }
                }
                collectServers(item, out, depth + 1);
            }
            return;
        }
        if (node instanceof JSONObject) {
            JSONObject obj = (JSONObject) node;
            java.util.Iterator<String> it = obj.keys();
            while (it.hasNext()) collectServers(obj.opt(it.next()), out, depth + 1);
        }
    }

    private static boolean looksLikeServer(JSONObject o) {
        if (o == null) return false;
        boolean addr = !first(o, "url", "serverUrl", "nowAddress", "originalAddress",
                "host", "path", "address").isEmpty();
        boolean cred = !first(o, "user_name", "username", "account", "user", "userName").isEmpty()
                || !first(o, "access_token", "token", "accessToken").isEmpty();
        return addr && cred;
    }

    private static String keysOf(JSONObject o) {
        StringBuilder b = new StringBuilder();
        java.util.Iterator<String> it = o.keys();
        int n = 0;
        while (it.hasNext() && n < 12) {
            if (b.length() > 0) b.append(", ");
            b.append(it.next());
            n++;
        }
        return b.length() == 0 ? "（空）" : b.toString();
    }

    private static String guessSource(JSONObject root) {
        if (root.has("tables")) return "CapyPlayer";
        if (root.has("media_servers") || root.has("emby_servers") || root.has("HillsBackup")
                || root.has("nowAddress")) return "Hills";
        return "外部备份";
    }

    private static String importForeignArray(Context c, JSONArray rows, String source) throws Exception {
        Store store = PocketApp.store();
        int added = 0, updated = 0;
        final java.util.List<Server> pending = new java.util.ArrayList<>();
        for (int i = 0; i < rows.length(); i++) {
            JSONObject o = rows.optJSONObject(i);
            if (o == null) continue;
            Server s = serverFrom(o);
            if (s == null) continue;
            boolean exists = store.server(s.id) != null;
            store.putServer(s);
            if (exists) updated++; else added++;
            // 备份里只有账号密码，没有令牌：后台补一次登录，导入后就能直接用
            if (s.token.isEmpty() && s.passwordStored) pending.add(s);
        }
        if (added + updated == 0) throw new IllegalArgumentException("备份里没有可导入的服务器");
        if (!pending.isEmpty()) loginImported(pending);
        return source + "：导入 " + (added + updated) + " 台服务器（新增 " + added + "，更新 " + updated + "）";
    }

    /** 导入后逐台静默登录；失败就保留账号信息，用户之后手动点一下即可。 */
    private static void loginImported(final java.util.List<Server> targets) {
        Thread worker = new Thread(() -> {
            Store store = PocketApp.store();
            for (Server s : targets) {
                try {
                    // EmbyApi.login 会把 token / userId / serverId 直接写回这个对象
                    JSONObject result = EmbyApi.login(s, s.username, s.password);
                    if (result != null && result.optBoolean("ok", false)) {
                        if (store.server(s.id) == null) continue;
                        s.tokenAt = System.currentTimeMillis();
                        store.putServer(s);
                    }
                } catch (Throwable ignored) {}
            }
        }, "import-login");
        worker.setDaemon(true);
        worker.start();
    }

    private static Server serverFrom(JSONObject o) {
        String url = first(o, "BaseUrl", "url", "serverUrl", "nowAddress", "originalAddress",
                "address");
        if (url.isEmpty()) {
            // Capy keeps the parts apart: host + port + https + path.
            String host = first(o, "host");
            if (!host.isEmpty()) {
                boolean tls = o.optInt("https", o.optBoolean("https", true) ? 1 : 0) != 0;
                int port = o.optInt("port", 0);
                String path = o.optString("path", "");
                StringBuilder b = new StringBuilder(tls ? "https://" : "http://").append(host);
                if (port > 0 && port != (tls ? 443 : 80)) b.append(':').append(port);
                if (path != null && !path.isEmpty() && !"null".equals(path)) {
                    if (!path.startsWith("/")) b.append('/');
                    b.append(path);
                }
                url = b.toString();
            }
        }
        if (url.isEmpty()) return null;
        if (!url.startsWith("http")) url = "https://" + url;
        String name = first(o, "ServerName", "displayName", "name", "serverName", "title");
        String user = first(o, "UserName", "user_name", "username", "account", "user", "userName");
        String pass = first(o, "password", "pass");
        String token = first(o, "AccessToken", "access_token", "token", "accessToken");
        String uid = first(o, "UserId", "user_id", "userId", "uid");
        String serverUid = first(o, "ServerId", "server_id", "serverId");
        // Hills keeps the whole login response in authenticateJson: token and user id live there.
        String authJson = o.optString("authenticateJson", "");
        if (authJson != null && authJson.trim().startsWith("{")) {
            try {
                JSONObject auth = new JSONObject(authJson);
                if (token.isEmpty()) token = auth.optString("AccessToken", "");
                if (uid.isEmpty()) {
                    JSONObject authUser = auth.optJSONObject("User");
                    if (authUser != null) uid = authUser.optString("Id", "");
                }
                if (serverUid.isEmpty()) serverUid = auth.optString("ServerId", "");
            } catch (Throwable ignored) {}
        }

        Server s = new Server();
        String id = first(o, "id", "serverId", "server_id", "uuid");
        s.id = id.isEmpty() ? "imp-" + Integer.toHexString((url + user).hashCode()) : id;
        s.name = name.isEmpty() ? url.replaceFirst("^https?://", "") : name;
        s.url = url;
        s.username = user;
        s.password = pass;
        s.passwordStored = !pass.isEmpty();
        s.token = token;
        s.userId = uid;
        s.serverId = serverUid;
        s.tokenAt = System.currentTimeMillis();

        // Extra routes are optional; keep them as lines so failover still works.
        JSONArray lines = arrayOf(o, "serverRoutingList");
        if (lines == null) lines = arrayOf(o, "lines");
        if (lines == null) lines = arrayOf(o, "backup_routes");
        if (lines != null) for (int j = 0; j < lines.length(); j++) {
            JSONObject line = lines.optJSONObject(j);
            if (line == null) continue;
            String lu = first(line, "url", "address");
            // Capy 的线路是 host/port/https/path 分开存的，拼回完整地址
            if (lu.isEmpty()) lu = assemble(first(line, "host"), line.optInt("port", 0),
                    optBool(line, "https", true), nullText(line, "path"));
            if (lu.isEmpty() || lu.equals(url)) continue;
            Server.Line l = new Server.Line();
            l.id = "imp-" + Integer.toHexString(lu.hashCode());
            l.url = lu;
            l.name = first(line, "name", "remark");
            s.lines.add(l);
            if (optBool(line, "isUse", false)) s.activeLineId = l.id;
        }

        // Capy 的隐藏服务器 / 备注也一起带过来
        if (optBool(o, "is_hidden", false)) s.vault = true;
        String remark = nullText(o, "remark");
        if (!remark.isEmpty()) s.notes = remark;
        if (s.activeLineId == null) s.activeLineId = "";
        return s;
    }

    /** 字段可能是 JSON 数组，也可能是被转义过一次的字符串（Capy 就是后者）。 */
    private static JSONArray arrayOf(JSONObject o, String key) {
        if (o == null || !o.has(key)) return null;
        Object raw = o.opt(key);
        if (raw instanceof JSONArray) return (JSONArray) raw;
        if (raw instanceof String) {
            String text = ((String) raw).trim();
            if (text.startsWith("[")) {
                try { return new JSONArray(text); } catch (Throwable ignored) {}
            }
        }
        return null;
    }

    /** "null" 字符串与 JSON null 都当成空。 */
    private static String nullText(JSONObject o, String key) {
        if (o == null || !o.has(key)) return "";
        String v = o.optString(key, "").trim();
        return "null".equalsIgnoreCase(v) ? "" : v;
    }

    private static boolean optBool(JSONObject o, String key, boolean fallback) {
        if (o == null || !o.has(key)) return fallback;
        Object v = o.opt(key);
        if (v instanceof Boolean) return (Boolean) v;
        if (v instanceof Number) return ((Number) v).intValue() != 0;
        String t = String.valueOf(v).trim();
        return "1".equals(t) || "true".equalsIgnoreCase(t);
    }

    /** host + port + https + path → 完整地址。 */
    static String assemble(String host, int port, boolean tls, String path) {
        if (host == null || host.trim().isEmpty() || "null".equalsIgnoreCase(host.trim())) return "";
        String h = host.trim();
        if (h.contains("://")) return h;
        StringBuilder b = new StringBuilder(tls ? "https://" : "http://").append(h);
        int defaultPort = tls ? 443 : 80;
        if (port > 0 && port != defaultPort) b.append(':').append(port);
        if (path != null && !path.isEmpty() && !"null".equalsIgnoreCase(path)) {
            if (!path.startsWith("/")) b.append('/');
            b.append(path);
        }
        return b.toString();
    }

    private static String first(JSONObject o, String... keys) {
        for (String k : keys) {
            String v = o.optString(k, "");
            if (v != null && !v.isEmpty() && !"null".equals(v)) return v;
        }
        return "";
    }

    private static JSONObject dumpPrefs(Context c, String name) throws Exception {
        JSONObject bag = new JSONObject();
        SharedPreferences p = c.getSharedPreferences(name, Context.MODE_PRIVATE);
        for (Map.Entry<String, ?> e : p.getAll().entrySet()) {
            Object v = e.getValue();
            if (v == null) continue;
            JSONObject item = new JSONObject();
            if (v instanceof Boolean) { item.put("b", v); }
            else if (v instanceof Integer) { item.put("i", v); }
            else if (v instanceof Long) { item.put("l", v); }
            else if (v instanceof Float) { item.put("f", v); }
            else if (v instanceof String) { item.put("s", v); }
            else if (v instanceof java.util.Set) {
                JSONArray arr = new JSONArray();
                for (Object o : (java.util.Set<?>) v) arr.put(String.valueOf(o));
                item.put("set", arr);
            } else continue;
            bag.put(e.getKey(), item);
        }
        return bag;
    }

    private static void loadPrefs(Context c, String name, JSONObject bag) {
        SharedPreferences p = c.getSharedPreferences(name, Context.MODE_PRIVATE);
        SharedPreferences.Editor ed = p.edit();
        java.util.Iterator<String> keys = bag.keys();
        while (keys.hasNext()) {
            String k = keys.next();
            JSONObject item = bag.optJSONObject(k);
            if (item == null) continue;
            if (item.has("b")) ed.putBoolean(k, item.optBoolean("b"));
            else if (item.has("i")) ed.putInt(k, item.optInt("i"));
            else if (item.has("l")) ed.putLong(k, item.optLong("l"));
            else if (item.has("f")) ed.putFloat(k, (float) item.optDouble("f"));
            else if (item.has("s")) ed.putString(k, item.optString("s"));
            else if (item.has("set")) {
                JSONArray arr = item.optJSONArray("set");
                java.util.Set<String> set = new java.util.HashSet<>();
                if (arr != null) for (int i = 0; i < arr.length(); i++) set.add(arr.optString(i));
                ed.putStringSet(k, set);
            }
        }
        ed.apply();
    }
}
