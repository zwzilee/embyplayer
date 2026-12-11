package com.yamada.embypocket;

import android.content.Context;
import android.content.SharedPreferences;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.LinkedHashMap;
import java.util.Map;

import java.net.URLEncoder;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.List;

/**
 * Minimal WebDAV client: PROPFIND to list, MKCOL to create a folder, PUT to upload, GET to
 * download. The reference app uses Sardine for the same four verbs; this keeps the dependency
 * count at zero while doing exactly what the protocol needs.
 */
final class WebDav {
    private static final String PREFS = "webdav";
    private static final String K_URL = "url";
    private static final String K_USER = "user";
    private static final String K_PASS = "pass";
    private static final String K_DIR = "dir";

    private WebDav() {}

    static SharedPreferences prefs(Context c) { return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE); }

    static String url(Context c) { return prefs(c).getString(K_URL, ""); }
    static String user(Context c) { return prefs(c).getString(K_USER, ""); }
    static String pass(Context c) { return prefs(c).getString(K_PASS, ""); }
    static String dir(Context c) {
        String d = prefs(c).getString(K_DIR, "/BP-PLAYER");
        if (!d.startsWith("/")) d = "/" + d;
        if (!d.endsWith("/")) d = d + "/";
        return d;
    }

    static void save(Context c, String url, String user, String pass, String dir) {
        prefs(c).edit().putString(K_URL, url == null ? "" : url.trim())
                .putString(K_USER, user == null ? "" : user)
                .putString(K_PASS, pass == null ? "" : pass)
                .putString(K_DIR, dir == null ? "" : dir).apply();
    }

    static boolean configured(Context c) { return !url(c).isEmpty(); }

    private static String base(Context c) {
        String base = url(c).trim();
        if (base.endsWith("/")) base = base.substring(0, base.length() - 1);
        return base;
    }

    private static DavClient.Response call(Context c, String path, String method,
                                           Map<String, String> headers, byte[] body)
            throws Exception {
        return DavClient.request(base(c) + path, method, user(c), pass(c), headers, body);
    }

    /** Creates the target folder (and ignores "already exists", which WebDAV reports as 405). */
    static void ensureFolder(Context c) throws Exception { ensureFolder(c, dir(c)); }

    static void ensureFolder(Context c, String folder) throws Exception {
        String[] parts = (folder == null ? dir(c) : folder).split("/");
        StringBuilder path = new StringBuilder();
        for (String part : parts) {
            if (part.isEmpty()) continue;
            path.append('/').append(part);
            DavClient.Response r = call(c, path.toString() + "/", "MKCOL", null, null);
            if (r.status == 401 || r.status == 403) throw new java.io.IOException("WebDAV 认证失败");
            // 405 = already exists, 301 = created elsewhere; both are fine here.
        }
    }

    static void upload(Context c, String name, byte[] data) throws Exception {
        upload(c, dir(c), name, data);
    }

    static void upload(Context c, String folder, String name, byte[] data) throws Exception {
        ensureFolder(c, folder);
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Content-Type", "application/json");
        DavClient.Response r = call(c, folder + name, "PUT", headers, data);
        if (r.status / 100 != 2) throw new java.io.IOException("上传失败 HTTP " + r.status);
    }

    static byte[] download(Context c, String name) throws Exception {
        return download(c, dir(c), name);
    }

    static byte[] download(Context c, String folder, String name) throws Exception {
        DavClient.Response r = call(c, folder + name, "GET", null, null);
        if (r.status / 100 != 2) throw new java.io.IOException("下载失败 HTTP " + r.status);
        return r.body;
    }

    /** Names of the backup files in the folder, oldest first. */
    static List<String> list(Context c) throws Exception { return list(c, dir(c)); }

    static List<String> list(Context c, String folder) throws Exception {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Depth", "1");
        headers.put("Content-Type", "application/xml; charset=utf-8");
        byte[] body = ("<?xml version=\"1.0\"?><d:propfind xmlns:d=\"DAV:\"><d:prop>"
                + "<d:displayname/><d:getcontentlength/><d:getlastmodified/>"
                + "</d:prop></d:propfind>").getBytes("UTF-8");
        DavClient.Response r = call(c, folder, "PROPFIND", headers, body);
        if (r.status / 100 != 2) throw new java.io.IOException("列目录失败 HTTP " + r.status);
        String xml = r.text();
        // Each <d:response> carries one href and its getlastmodified; sort oldest first so the
        // caller can simply take the last entry.
        java.util.List<String[]> rows = new ArrayList<>();
        int at = 0;
        while (true) {
            int start = xml.indexOf("<d:response", at);
            if (start < 0) break;
            int end = xml.indexOf("</d:response>", start);
            if (end < 0) break;
            String block = xml.substring(start, end);
            at = end;
            String name = tag(block, "href");
            if (name == null || name.endsWith("/")) continue;
            int slash = name.lastIndexOf('/');
            String file = slash >= 0 ? name.substring(slash + 1) : name;
            try { file = java.net.URLDecoder.decode(file, "UTF-8"); } catch (Throwable ignored) {}
            String lower = file.toLowerCase(java.util.Locale.ROOT);
            if (!(lower.endsWith(".bpbackup") || lower.endsWith(".json") || lower.endsWith(".bak")
                    || lower.endsWith(".backup") || lower.endsWith(".hills") || lower.endsWith(".yamby"))) {
                continue;
            }
            String modified = tag(block, "getlastmodified");
            rows.add(new String[]{file, modified == null ? "" : modified});
        }
        java.util.Collections.sort(rows, (a, b) -> a[1].compareTo(b[1]));
        List<String> names = new ArrayList<>(rows.size());
        for (String[] row : rows) names.add(row[0]);
        return names;
    }

    private static String tag(String xml, String name) {
        int i = xml.indexOf(":" + name + ">");
        if (i < 0) return null;
        int start = xml.indexOf('>', i) + 1;
        int end = xml.indexOf("</", start);
        if (start <= 0 || end < 0) return null;
        return xml.substring(start, end).trim();
    }
}
