package com.yamada.embypocket;

import android.content.Context;
import org.json.JSONArray;
import org.json.JSONObject;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.Charset;

/**
 * Reader for a Hills backup (HillsBackup.json, version 3).
 *
 * <p>The file is a JSON envelope whose payload is AES-256-CBC(PKCS5) over UTF-8 JSON, base64
 * encoded. Hills uses one fixed key/IV pair for every installation, which is why a backup can be
 * moved between devices (and why another client can read it, provided it knows the pair).</p>
 *
 * <pre>
 * {"version":3,"data":"&lt;base64&gt;","settings":"...","serversData":"...","iconPacks":"..."}
 * </pre>
 */
final class HillsBackup {
    /** 32-byte AES key, Hills' fixed constant. */
    private static final byte[] KEY = hex("9d2729bd3afe5536669610e25b3ef6b3a7fd1efe2a065187101b144951617bce");
    /** 16-byte CBC IV, also fixed. */
    private static final byte[] IV = hex("9c6b657f033c29275ca63c9f10ae8993");

    private HillsBackup() {}

    /** True when this looks like a Hills v3 envelope rather than a plain server list. */
    static boolean matches(JSONObject root) {
        if (root == null) return false;
        if (!root.has("data")) return false;
        String data = root.optString("data", "");
        return data.length() > 64 && (root.has("serversData") || root.has("version"));
    }

    /** Decrypts the envelope and returns the server array it carries. */
    static JSONArray servers(JSONObject root) throws Exception {
        String raw = root.optString("data", "");
        byte[] cipherText = android.util.Base64.decode(normalize(raw), android.util.Base64.DEFAULT);
        Cipher cipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
        cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(KEY, "AES"), new IvParameterSpec(IV));
        byte[] plain = cipher.doFinal(cipherText);
        String text = new String(plain, Charset.forName("UTF-8")).trim();
        if (text.startsWith("[")) return new JSONArray(text);
        if (text.startsWith("{")) {
            JSONObject obj = new JSONObject(text);
            JSONArray inner = obj.optJSONArray("servers");
            if (inner != null) return inner;
            if (obj.has("data")) return servers(obj);
        }
        throw new IllegalArgumentException("Hills 备份解密后不是服务器列表");
    }

    /** Builds a Hills-compatible backup so Hills itself can restore what we upload. */
    static String write(Context c) throws Exception {
        JSONArray servers = new JSONArray();
        java.util.List<Server> list = PocketApp.store().servers();
        int index = 0;
        if (list != null) for (Server s : list) {
            if (s == null) continue;
            servers.put(toHills(s, index++));
        }
        JSONObject collection = new JSONObject();
        collection.put("schemaVersion", 1);
        collection.put("servers", servers);

        JSONObject settings = new JSONObject();
        settings.put("language", "auto");
        settings.put("themeMode", "dark");

        JSONObject root = new JSONObject();
        root.put("version", 3);
        root.put("data", encrypt(servers.toString()));
        root.put("settings", encrypt(settings.toString()));
        root.put("mpvConf", JSONObject.NULL);
        root.put("iconPacks", encrypt(new JSONArray().toString()));
        root.put("customIcons", encrypt(new JSONArray().toString()));
        root.put("enableImpeller", JSONObject.NULL);
        root.put("serversData", encrypt(collection.toString()));
        return root.toString();
    }

    /** One server in the shape Hills writes: password plus the whole login response. */
    private static JSONObject toHills(Server s, int order) throws Exception {
        JSONObject o = new JSONObject();
        o.put("id", Math.abs(s.id == null ? order + 1 : s.id.hashCode() % 100000));
        o.put("displayName", s.name == null ? "" : s.name);
        o.put("serverName", s.name == null ? "" : s.name);
        o.put("serverUrl", s.root());
        o.put("username", s.username == null ? "" : s.username);
        o.put("password", s.password == null ? "" : s.password);
        JSONObject user = new JSONObject();
        user.put("Id", s.userId == null ? "" : s.userId);
        JSONObject auth = new JSONObject();
        auth.put("User", user);
        auth.put("AccessToken", s.token == null ? "" : s.token);
        auth.put("ServerId", s.serverId == null ? "" : s.serverId);
        o.put("authenticateJson", auth.toString());
        o.put("orderIndex", order);
        o.put("hideUsername", false);
        o.put("iconUrl", JSONObject.NULL);
        o.put("protocol", "emby");
        o.put("isJellyfin", false);
        o.put("isPrivate", false);
        o.put("enableFailover", false);
        o.put("selectedServerRoutingId", "");
        JSONArray routes = new JSONArray();
        if (s.lines != null) for (Server.Line line : s.lines) {
            if (line == null || line.url == null || line.url.isEmpty()) continue;
            JSONObject r = new JSONObject();
            r.put("id", "route-" + Math.abs(line.url.hashCode() % 100000));
            r.put("name", line.name == null ? "" : line.name);
            r.put("url", line.url);
            routes.put(r);
        }
        o.put("serverRoutingList", routes);
        return o;
    }

    /** Same AES-256-CBC the file uses, base64 as Hills writes it. */
    private static String encrypt(String plain) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(KEY, "AES"), new IvParameterSpec(IV));
        byte[] out = cipher.doFinal(plain.getBytes("UTF-8"));
        return android.util.Base64.encodeToString(out, android.util.Base64.NO_WRAP);
    }

    /** Hills stores base64url in some builds; accept both alphabets and any padding. */
    private static String normalize(String value) {
        StringBuilder b = new StringBuilder(value.length() + 4);
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (Character.isWhitespace(c)) continue;
            if (c == '-') b.append('+');
            else if (c == '_') b.append('/');
            else b.append(c);
        }
        while (b.length() % 4 != 0) b.append('=');
        return b.toString();
    }

    private static byte[] hex(String value) {
        int n = value.length() / 2;
        byte[] out = new byte[n];
        for (int i = 0; i < n; i++) {
            out[i] = (byte) Integer.parseInt(value.substring(i * 2, i * 2 + 2), 16);
        }
        return out;
    }
}
