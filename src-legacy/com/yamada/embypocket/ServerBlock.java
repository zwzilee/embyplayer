package com.yamada.embypocket;

import java.nio.charset.Charset;
import java.security.MessageDigest;

/**
 * Servers this build refuses to import.
 *
 * The host names are stored only as SHA-256 digests: the APK carries no readable list, and the
 * check compares a digest of whatever the user typed against these constants. There is no UI for
 * this and nothing in the settings exposes it.
 */
final class ServerBlock {

    /** Lower-case, scheme/port/path stripped host -> SHA-256 hex. */
    private static final String[] BLOCKED = {
            "cec88d199d371895b780d62ea5d343e6af5f2b8e66b3cf3716d8960741a82057"
    };

    private static final String MESSAGE = "此服务器不适配BP PLAYER，请更换其他播放器使用。";

    private ServerBlock() {
    }

    static String message() {
        return MESSAGE;
    }

    /** True when this address (full url or bare host) belongs to a blocked server. */
    static boolean blocked(String address) {
        String host = hostOf(address);
        if (host.isEmpty()) return false;
        String digest = sha256(host);
        if (digest == null) return false;
        for (String entry : BLOCKED) if (entry.equals(digest)) return true;
        return false;
    }

    static boolean blocked(Server server) {
        return server != null && blocked(server.url);
    }

    /** "https://user@emby.example.com:8096/web" -> "emby.example.com". */
    static String hostOf(String address) {
        if (address == null) return "";
        String value = address.trim().toLowerCase(java.util.Locale.US);
        int scheme = value.indexOf("://");
        if (scheme >= 0) value = value.substring(scheme + 3);
        int slash = value.indexOf('/');
        if (slash >= 0) value = value.substring(0, slash);
        int at = value.lastIndexOf('@');
        if (at >= 0) value = value.substring(at + 1);
        int colon = value.lastIndexOf(':');
        if (colon >= 0 && value.indexOf(']') < colon) value = value.substring(0, colon);
        while (value.endsWith(".")) value = value.substring(0, value.length() - 1);
        return value;
    }

    private static String sha256(String text) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] bytes = digest.digest(text.getBytes(Charset.forName("UTF-8")));
            StringBuilder out = new StringBuilder(bytes.length * 2);
            for (byte b : bytes) {
                int v = b & 0xff;
                if (v < 16) out.append('0');
                out.append(Integer.toHexString(v));
            }
            return out.toString();
        } catch (Throwable t) {
            return null;
        }
    }
}
