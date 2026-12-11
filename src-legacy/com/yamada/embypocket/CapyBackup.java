package com.yamada.embypocket;

import android.content.Context;
import org.json.JSONArray;
import org.json.JSONObject;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.Charset;

/**
 * Reader for a CapyPlayer backup.
 *
 * <p>Two shapes exist in the wild:</p>
 * <ul>
 *   <li>{@code {"tables":{"media_server_resources":[...]}}} - plaintext, older exports</li>
 *   <li>{@code {"encrypted_data":"&lt;base64&gt;"}} - AES/GCM, nonce prepended</li>
 * </ul>
 *
 * <p>The keys below were recovered at runtime from the app (SecretKeySpec hooks): one 16-byte and
 * two 32-byte values. Candidates are tried in order because the app rotates which key protects
 * the backup; the first one that yields JSON wins.</p>
 */
final class CapyBackup {
    private static final byte[][] KEYS = {
            // The one Yumilo uses for this format (recovered from its own key material).
            hex("3059ec04e726ad0fc27808d4dfec227bedb21c930165bf3534a8eca89665f928"),
            hex("c25e1563a935bf7be1a556438537bc91"),
            hex("c2331b201e307aba9abdfce1cda18ac455d07d78ef48f2e70e536ddc3dd20961"),
            hex("197022e432b77c3aea4f9e8c9e49e89f91c663dcbd2f7e56c3fd1511fd68a954")
    };

    private CapyBackup() {}

    static boolean matches(JSONObject root) {
        if (root == null) return false;
        if (root.has("encrypted_data")) return true;
        JSONObject tables = root.optJSONObject("tables");
        return tables != null && tables.has("media_server_resources");
    }

    /** Server rows carried by the backup, whatever shape it uses. */
    static JSONArray servers(JSONObject root) throws Exception {
        JSONObject tables = root.optJSONObject("tables");
        if (tables != null) {
            JSONArray rows = tables.optJSONArray("media_server_resources");
            if (rows != null) return rows;
        }
        String blob = root.optString("encrypted_data", "");
        if (blob.isEmpty()) throw new IllegalArgumentException("备份里没有 encrypted_data");
        String text = null;
        int colon = blob.indexOf(':');
        if (colon > 0) {
            // Capy writes "<base64 nonce>:<base64 ciphertext>".
            byte[] nonce = android.util.Base64.decode(compact(blob.substring(0, colon)),
                    android.util.Base64.DEFAULT);
            byte[] body = android.util.Base64.decode(compact(blob.substring(colon + 1)),
                    android.util.Base64.DEFAULT);
            text = decryptWith(nonce, body);
        }
        if (text == null) {
            byte[] raw = android.util.Base64.decode(compact(blob), android.util.Base64.DEFAULT);
            text = decryptAny(raw);
        }
        if (text == null) throw new IllegalArgumentException("无法解密（密钥不匹配）");
        text = text.trim();
        if (text.startsWith("[")) return new JSONArray(text);
        JSONObject obj = new JSONObject(text);
        JSONObject inner = obj.optJSONObject("tables");
        if (inner != null && inner.optJSONArray("media_server_resources") != null) {
            return inner.optJSONArray("media_server_resources");
        }
        JSONArray rows = obj.optJSONArray("servers");
        if (rows != null) return rows;
        throw new IllegalArgumentException("解密后不是服务器列表");
    }

    /**
     * 生成 Capy 1.1.3 / database_version 16 能直接还原的备份。
     *
     * 之前写的是 1.1.8 / db 23 的格式，Capy 端会报
     * `BackupException: Failed to restore backup`（库版本比自己新，不敢降级）。
     * 另外 preferences 必须带 Capy 自己的那 17 个键，空对象也会被拒。
     */
    static String write(Context c) throws Exception {
        org.json.JSONArray rows = new org.json.JSONArray();
        java.util.List<Server> list = PocketApp.store().servers();
        int order = 0;
        if (list != null) for (Server s : list) {
            if (s == null) continue;
            rows.put(toCapy(s, order++));
        }

        org.json.JSONObject tables = new org.json.JSONObject();
        tables.put("media_server_resources", rows);
        tables.put("media_item_settings", new org.json.JSONArray());
        tables.put("icon_packs", new org.json.JSONArray());
        tables.put("icon_items", new org.json.JSONArray());

        org.json.JSONObject payload = new org.json.JSONObject();
        payload.put("tables", tables);
        payload.put("preferences", preferences(c));

        byte[] nonce = new byte[16];
        new java.security.SecureRandom().nextBytes(nonce);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(KEYS[0], "AES"),
                new GCMParameterSpec(128, nonce));
        byte[] sealed = cipher.doFinal(payload.toString().getBytes("UTF-8"));

        org.json.JSONObject root = new org.json.JSONObject();
        root.put("version", "1.0");
        root.put("created_at", System.currentTimeMillis());
        root.put("app_version", "1.1.3");
        root.put("database_version", 16);
        root.put("device_name", android.os.Build.MODEL == null ? "Android" : android.os.Build.MODEL);
        root.put("encrypted_data",
                android.util.Base64.encodeToString(nonce, android.util.Base64.NO_WRAP) + ":"
                        + android.util.Base64.encodeToString(sealed, android.util.Base64.NO_WRAP));
        return root.toString();
    }

    /** Capy 的 17 个偏好键；模板放在 assets 里，WebDAV 四项用本机配置覆盖。 */
    private static org.json.JSONObject preferences(Context c) {
        org.json.JSONObject prefs = null;
        try (java.io.InputStream in = c.getAssets().open("capy_prefs.json")) {
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int n;
            while ((n = in.read(buffer)) > 0) out.write(buffer, 0, n);
            prefs = new org.json.JSONObject(new String(out.toByteArray(), "UTF-8"));
        } catch (Throwable ignored) {}
        if (prefs == null) prefs = new org.json.JSONObject();
        try {
            String url = WebDav.url(c);
            if (url != null && !url.isEmpty()) {
                prefs.put("webdav_url", url);
                prefs.put("webdav_username", WebDav.user(c));
                prefs.put("webdav_password", WebDav.pass(c));
                prefs.put("webdav_path", WebDav.dir(c));
                prefs.put("webdav_enabled", true);
            }
        } catch (Throwable ignored) {}
        return prefs;
    }

    /** One server row in Capy's shape: address split into host/port/path plus credentials. */
    private static org.json.JSONObject toCapy(Server s, int order) throws Exception {
        java.net.URL u;
        try { u = new java.net.URL(s.root()); } catch (Exception e) { u = new java.net.URL("https://localhost"); }
        boolean tls = "https".equalsIgnoreCase(u.getProtocol());
        int port = u.getPort() > 0 ? u.getPort() : (tls ? 443 : 80);
        String path = u.getPath();

        org.json.JSONObject o = new org.json.JSONObject();
        o.put("id", s.id == null ? java.util.UUID.randomUUID().toString() : s.id);
        o.put("name", s.name == null ? "" : s.name);
        o.put("type", "emby");
        o.put("resource_type", "media_server");
        o.put("created_at", System.currentTimeMillis());
        o.put("last_accessed", System.currentTimeMillis());
        o.put("host", u.getHost());
        o.put("port", port);
        o.put("path", path == null || path.isEmpty() ? org.json.JSONObject.NULL : path);
        o.put("username", s.username == null ? "" : s.username);
        o.put("password", s.password == null ? "" : s.password);
        o.put("https", tls ? 1 : 0);
        o.put("user_id", s.userId == null ? "" : s.userId);
        // Capy 把备用线路存成「字符串形式的 JSON 数组」，写成数组它读不了
        org.json.JSONArray routes = new org.json.JSONArray();
        if (s.lines != null) for (Server.Line line : s.lines) {
            if (line == null || line.url == null || line.url.isEmpty()) continue;
            try {
                java.net.URL lu = new java.net.URL(line.url);
                boolean ltls = "https".equalsIgnoreCase(lu.getProtocol());
                org.json.JSONObject r = new org.json.JSONObject();
                r.put("name", line.name == null || line.name.isEmpty() ? "备用线路" : line.name);
                r.put("host", lu.getHost());
                r.put("port", lu.getPort() > 0 ? lu.getPort() : (ltls ? 443 : 80));
                r.put("https", ltls);
                r.put("isUse", line.id != null && line.id.equals(s.activeLineId));
                r.put("path", lu.getPath() == null || lu.getPath().isEmpty()
                        ? org.json.JSONObject.NULL : lu.getPath());
                r.put("isProxy", false);
                routes.put(r);
            } catch (Throwable ignored) {}
        }
        o.put("backup_routes", routes.length() == 0 ? org.json.JSONObject.NULL : routes.toString());
        o.put("route_order", new org.json.JSONArray().put("main"));
        o.put("remark", s.notes == null || s.notes.isEmpty() ? org.json.JSONObject.NULL : s.notes);
        o.put("is_hidden", s.vault ? 1 : 0);
        o.put("show_resource_aggregation", 0);
        o.put("disable_aggregation", 0);
        o.put("use_strm_direct_link", 0);
        o.put("sort_order", order);
        o.put("auto_failover_enabled", 0);
        o.put("auto_fetch_backup_routes", 0);
        o.put("show_carousel", 1);
        o.put("aggregation_match_mode", "externalId");
        o.put("unplayed_reminder_days", 5);
        return o;
    }

    /** Tries every known key against an explicit nonce. */
    private static String decryptWith(byte[] nonce, byte[] body) {
        if (nonce == null || nonce.length < 12 || body == null || body.length <= 16) return null;
        for (byte[] key : KEYS) {
            try {
                Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
                cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"),
                        new GCMParameterSpec(128, nonce));
                byte[] plain = cipher.doFinal(body);
                String text = new String(plain, Charset.forName("UTF-8")).trim();
                if (text.startsWith("{") || text.startsWith("[")) return text;
            } catch (Throwable ignored) { }
        }
        return null;
    }

    /** GCM with the nonce prepended; 12 and 16-byte nonces are both accepted by the app. */
    private static String decryptAny(byte[] raw) {
        for (byte[] key : KEYS) {
            for (int nonceLen : new int[]{12, 16}) {
                if (raw.length <= nonceLen + 16) continue;
                try {
                    Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
                    cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"),
                            new GCMParameterSpec(128, java.util.Arrays.copyOfRange(raw, 0, nonceLen)));
                    byte[] plain = cipher.doFinal(raw, nonceLen, raw.length - nonceLen);
                    String text = new String(plain, Charset.forName("UTF-8")).trim();
                    if (text.startsWith("{") || text.startsWith("[")) return text;
                } catch (Throwable ignored) { }
            }
        }
        return null;
    }

    private static String compact(String value) {
        StringBuilder b = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            if (!Character.isWhitespace(ch)) b.append(ch);
        }
        while (b.length() % 4 != 0) b.append('=');
        return b.toString();
    }

    private static byte[] hex(String value) {
        int n = value.length() / 2;
        byte[] out = new byte[n];
        for (int i = 0; i < n; i++) out[i] = (byte) Integer.parseInt(value.substring(i * 2, i * 2 + 2), 16);
        return out;
    }
}
