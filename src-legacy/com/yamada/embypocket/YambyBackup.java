package com.yamada.embypocket;

import android.content.Context;
import org.json.JSONArray;
import org.json.JSONObject;

import javax.crypto.Cipher;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.Charset;

/**
 * Reader/writer for a Yamby backup (YambyBackup-yyyyMMdd-HHmm.json).
 *
 * <p>Unlike Hills, Yamby uses AES/ECB/PKCS7 with one fixed 16-byte ASCII key, so the payload is
 * not chained and needs no IV. The key was recovered at runtime from the app itself
 * (SecretKeySpec "Yamby12345678901"); it is a constant, not device-derived.</p>
 *
 * <pre>
 * {"servers":"&lt;base64 AES-ECB&gt;","prefs":"","prefsNew":{...},
 *  "from":"Yamby","version":"1.0","export_time":123,"configs":[...]}
 * </pre>
 */
final class YambyBackup {
    private static final byte[] KEY = "Yamby12345678901".getBytes(Charset.forName("UTF-8"));

    private YambyBackup() {}

    static boolean matches(JSONObject root) {
        if (root == null) return false;
        if ("Yamby".equalsIgnoreCase(root.optString("from", ""))) return true;
        // Older exports omit "from" but still carry an encrypted "servers" string.
        return root.optString("servers", "").length() > 64 && root.has("prefsNew");
    }

    /** Server records carried by the backup. */
    static JSONArray servers(JSONObject root) throws Exception {
        String raw = root.optString("servers", "");
        if (raw.isEmpty()) throw new IllegalArgumentException("备份里没有 servers 字段");
        byte[] cipherText = android.util.Base64.decode(compact(raw), android.util.Base64.DEFAULT);
        Cipher cipher = Cipher.getInstance("AES/ECB/PKCS5Padding");
        cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(KEY, "AES"));
        String text = new String(cipher.doFinal(cipherText), Charset.forName("UTF-8")).trim();
        return new JSONArray(text);
    }

    /** Rewrites the same envelope shape so Yamby itself can restore what we upload. */
    static String write(Context c) throws Exception {
        JSONArray servers = new JSONArray();
        java.util.List<Server> list = PocketApp.store().servers();
        if (list != null) for (Server s : list) {
            if (s == null) continue;
            servers.put(toYamby(s));
        }
        JSONObject root = new JSONObject();
        root.put("servers", encrypt(servers.toString()));
        root.put("prefs", "");
        root.put("prefsNew", new JSONObject());
        root.put("from", "Yamby");
        root.put("version", "1.0");
        root.put("export_time", System.currentTimeMillis() / 1000L);
        root.put("configs", new JSONArray());
        return root.toString();
    }

    private static JSONObject toYamby(Server s) throws Exception {
        JSONObject o = new JSONObject();
        o.put("id", s.id == null ? java.util.UUID.randomUUID().toString() : s.id);
        o.put("BaseUrl", s.root());
        o.put("ServerId", s.serverId == null ? "" : s.serverId);
        o.put("ServerName", s.name == null ? "" : s.name);
        o.put("AccessToken", s.token == null ? "" : s.token);
        o.put("UserName", s.username == null ? "" : s.username);
        o.put("UserId", s.userId == null ? "" : s.userId);
        o.put("ServerVersion", "");
        o.put("isAdmin", false);
        o.put("canDownload", true);
        o.put("parallelUpdate", false);
        o.put("showUserId", true);
        o.put("isJellyFin", false);
        o.put("altIndex", 0);
        o.put("lastPlayTime", 0L);
        o.put("showLastPlay", true);
        return o;
    }

    private static String encrypt(String plain) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/ECB/PKCS5Padding");
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(KEY, "AES"));
        return android.util.Base64.encodeToString(
                cipher.doFinal(plain.getBytes("UTF-8")), android.util.Base64.NO_WRAP);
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
}
