package com.yamada.embypocket;

import java.io.*;
import java.net.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.zip.GZIPInputStream;
import org.json.*;

/** Small helpers: JSON, hashing, URL encoding, HTTP. */
public final class Util {

    private Util() {}

    public static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder(b.length * 2);
        for (byte x : b) sb.append(String.format("%02x", x & 0xff));
        return sb.toString();
    }

    public static String md5(String s) {
        try {
            return hex(MessageDigest.getInstance("MD5").digest(s.getBytes("UTF-8")));
        } catch (Exception e) {
            return Integer.toHexString(s.hashCode());
        }
    }

    public static String sha1(String s) {
        try {
            return hex(MessageDigest.getInstance("SHA-1").digest(s.getBytes("UTF-8")));
        } catch (Exception e) {
            return Integer.toHexString(s.hashCode());
        }
    }

    /** Percent-encode a query value (space as %20). */
    public static String enc(String s) {
        if (s == null) return "";
        try {
            return URLEncoder.encode(s, "UTF-8").replace("+", "%20");
        } catch (UnsupportedEncodingException e) {
            return s;
        }
    }

    public static JSONObject obj(String s, JSONObject fallback) {
        if (s == null || s.trim().isEmpty()) return fallback;
        try {
            return new JSONObject(s);
        } catch (JSONException e) {
            return fallback;
        }
    }

    public static JSONObject obj(String s) {
        return obj(s, new JSONObject());
    }

    public static JSONArray arr(JSONObject o, String key) {
        JSONArray a = o.optJSONArray(key);
        return a == null ? new JSONArray() : a;
    }

    public static String str(JSONObject o, String key, String def) {
        if (o == null) return def;
        String v = o.optString(key, "");
        return v.isEmpty() ? def : v;
    }

    public static long lng(JSONObject o, String key, long def) {
        return o == null ? def : o.optLong(key, def);
    }

    public static int integer(JSONObject o, String key, int def) {
        return o == null ? def : o.optInt(key, def);
    }

    public static boolean bool(JSONObject o, String key, boolean def) {
        return o == null ? def : o.optBoolean(key, def);
    }

    public static void close(Closeable c) {
        if (c != null) try { c.close(); } catch (Exception ignored) {}
    }

    public static String human(long bytes) {
        if (bytes < 1024) return bytes + " B";
        double v = bytes;
        String[] u = {"KB", "MB", "GB", "TB"};
        int i = -1;
        while (v >= 1024 && i < u.length - 1) { v /= 1024.0; i++; }
        return String.format(Locale.US, "%.1f %s", v, u[i]);
    }

    /** A minimal HTTP result. */
    public static final class Resp {
        public int status;
        public String body = "";
        public String finalUrl = "";
        public String error;
        public Map<String, String> headers = new LinkedHashMap<>();

        public boolean ok() { return status >= 200 && status < 400 && error == null; }

        public JSONObject json() { return Util.obj(body); }

        public String toString() {
            return "Resp{status=" + status + ", err=" + error + ", len=" + body.length() + "}";
        }
    }

    /**
     * Blocking HTTP request. Never throws: failures come back in {@link Resp#error}.
     * Bodies over maxBody bytes are truncated (JSON payloads are far below that).
     */
    /**
     * Trust manager that accepts any certificate.
     *
     * Self-hosted Emby boxes routinely serve expired or self-signed certificates (the reference
     * client accepts them too). This is NOT applied globally: it is switched on per server, only
     * after a TLS handshake failure or when the user marks that server as lenient in its editor.
     */
    private static javax.net.ssl.SSLSocketFactory lenientFactory;
    private static javax.net.ssl.HostnameVerifier lenientVerifier;

    public static javax.net.ssl.SSLSocketFactory lenientSocketFactory() { return lenientFactory(); }
    public static javax.net.ssl.HostnameVerifier lenientHostnameVerifier() { lenientFactory(); return lenientVerifier; }

    private static synchronized javax.net.ssl.SSLSocketFactory lenientFactory() {
        if (lenientFactory != null) return lenientFactory;
        try {
            javax.net.ssl.TrustManager[] trust = new javax.net.ssl.TrustManager[]{
                    new javax.net.ssl.X509TrustManager() {
                        public void checkClientTrusted(java.security.cert.X509Certificate[] c, String a) {}
                        public void checkServerTrusted(java.security.cert.X509Certificate[] c, String a) {}
                        public java.security.cert.X509Certificate[] getAcceptedIssuers() {
                            return new java.security.cert.X509Certificate[0];
                        }
                    }
            };
            javax.net.ssl.SSLContext ctx = javax.net.ssl.SSLContext.getInstance("TLS");
            ctx.init(null, trust, new java.security.SecureRandom());
            lenientFactory = ctx.getSocketFactory();
            lenientVerifier = (hostname, session) -> true;
        } catch (Exception e) {
            lenientFactory = null;
        }
        return lenientFactory;
    }

    /** True when a failure looks like an untrusted/expired certificate rather than a network error. */
    public static boolean isTlsProblem(String error) {
        if (error == null) return false;
        String e = error.toLowerCase(java.util.Locale.ROOT);
        return e.contains("cert") || e.contains("ssl") || e.contains("handshake")
                || e.contains("trust") || e.contains("hostname");
    }

    /** Host -> the address that answered last time. Front-ends with several A records usually
     *  have a few dead ones; remembering the winner avoids paying the retry cost every request. */
    private static final Map<String, String> GOOD_IP = new java.util.concurrent.ConcurrentHashMap<>();

    /** Swap the authority of an http(s) URL for a literal IP; keep host:port for the Host header. */
    private static String urlWithIp(String url, String ip, String[] originalHostOut) {
        try {
            URL u = new URL(url);
            int port = u.getPort();
            String host = u.getHost();
            originalHostOut[0] = port == -1 ? host : host + ":" + port;
            String authority = ip + (port == -1 ? "" : ":" + port);
            return u.getProtocol() + "://" + authority + u.getFile();
        } catch (Exception e) {
            return null;
        }
    }

    private static List<String> addresses(String host) {
        List<String> out = new ArrayList<>();
        try {
            for (InetAddress a : InetAddress.getAllByName(host)) {
                String ip = a.getHostAddress();
                if (ip != null && !out.contains(ip)) out.add(ip);
            }
        } catch (Exception ignored) {}
        return out;
    }

    /** Validate the certificate against the real hostname although we dialled a bare IP. */
    private static javax.net.ssl.HostnameVerifier verifierFor(final String originalHost) {
        return (hostname, session) -> {
            try {
                return javax.net.ssl.HttpsURLConnection.getDefaultHostnameVerifier()
                        .verify(originalHost.split(":")[0], session);
            } catch (Exception e) {
                return false;
            }
        };
    }

    public static Resp fetch(String method, String url, Map<String, String> headers,
                             String body, int connectSec, int readSec, int maxBody) {
        return fetch(method, url, headers, body, connectSec, readSec, maxBody, false);
    }

    /**
     * Normal path first; if that fails, walk every A record.
     *
     * Self-hosted Emby front-ends commonly publish several addresses where only one or two still
     * answer. Dialling the first address and giving up makes a working server look unreachable.
     */
    public static Resp fetch(String method, String url, Map<String, String> headers,
                             String body, int connectSec, int readSec, int maxBody,
                             boolean lenientTls) {
        Resp first = fetchOnce(method, url, headers, body, connectSec, readSec, maxBody, lenientTls, null);
        if (first.ok()) return first;
        if (!(url.startsWith("http://") || url.startsWith("https://"))) return first;

        String host;
        try { host = new URL(url).getHost(); } catch (Exception e) { return first; }
        if (host == null || host.isEmpty()) return first;
        if (host.matches("[0-9.]+") || host.contains(":")) return first;

        List<String> ips = addresses(host);
        if (ips.size() <= 1) return first;

        String good = GOOD_IP.get(host);
        if (good != null && ips.remove(good)) ips.add(0, good);

        Resp last = first;
        for (String ip : ips) {
            String[] original = new String[1];
            String rewritten = urlWithIp(url, ip, original);
            if (rewritten == null) continue;
            Resp r = fetchOnce(method, rewritten, headers, body, connectSec, readSec, maxBody,
                    lenientTls, original[0]);
            if (r.ok()) {
                GOOD_IP.put(host, ip);
                return r;
            }
            last = r;
        }
        return last;
    }

    private static Resp fetchOnce(String method, String url, Map<String, String> headers,
                                  String body, int connectSec, int readSec, int maxBody,
                                  boolean lenientTls, String hostHeader) {
        Resp r = new Resp();
        HttpURLConnection c = null;
        try {
            String escaped = url.replace(" ", "%20");
            URL u = new URL(escaped);
            Proxy p = Proxy.NO_PROXY;
            c = (HttpURLConnection) u.openConnection(p);
            if (c instanceof javax.net.ssl.HttpsURLConnection) {
                javax.net.ssl.HttpsURLConnection h = (javax.net.ssl.HttpsURLConnection) c;
                if (lenientTls) {
                    javax.net.ssl.SSLSocketFactory f = lenientFactory();
                    if (f != null) {
                        h.setSSLSocketFactory(f);
                        h.setHostnameVerifier(lenientVerifier);
                    }
                } else if (hostHeader != null) {
                    h.setHostnameVerifier(verifierFor(hostHeader));
                }
            }
            if (hostHeader != null) c.setRequestProperty("Host", hostHeader);
            c.setRequestMethod(method);
            c.setConnectTimeout(connectSec * 1000);
            c.setReadTimeout(readSec * 1000);
            c.setInstanceFollowRedirects(true);
            c.setRequestProperty("Accept-Encoding", "gzip");
            if (headers != null) {
                for (Map.Entry<String, String> e : headers.entrySet()) {
                    if (e.getKey() == null || e.getValue() == null) continue;
                    try { c.setRequestProperty(e.getKey(), e.getValue()); } catch (Exception ignored) {}
                }
            }
            if(c.getRequestProperty("User-Agent")==null)c.setRequestProperty("User-Agent",EmbyApi.USER_AGENT);
            if (body != null && !method.equals("GET") && !method.equals("HEAD")) {
                byte[] raw = body.getBytes("UTF-8");
                c.setDoOutput(true);
                if (c.getRequestProperty("Content-Type") == null) {
                    c.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                }
                c.setFixedLengthStreamingMode(raw.length);
                OutputStream os = c.getOutputStream();
                os.write(raw);
                os.flush();
                close(os);
            }
            r.status = c.getResponseCode();
            for (Map.Entry<String, List<String>> e : c.getHeaderFields().entrySet()) {
                if (e.getKey() == null || e.getValue() == null || e.getValue().isEmpty()) continue;
                r.headers.put(e.getKey().toLowerCase(Locale.US), e.getValue().get(0));
            }
            InputStream is;
            try {
                is = c.getInputStream();
            } catch (IOException ioe) {
                is = c.getErrorStream();
            }
            if (is != null) {
                String enc = r.headers.get("content-encoding");
                if (enc != null && enc.toLowerCase(Locale.US).contains("gzip")) {
                    is = new GZIPInputStream(is);
                }
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                byte[] buf = new byte[16384];
                int n, total = 0;
                while ((n = is.read(buf)) > 0) {
                    int keep = Math.min(n, maxBody - total);
                    if (keep > 0) { bos.write(buf, 0, keep); total += keep; }
                    if (total >= maxBody) break;
                }
                close(is);
                r.body = new String(bos.toByteArray(), "UTF-8");
            }
            r.finalUrl = c.getURL().toString();
        } catch (Throwable t) {
            r.error = t.getClass().getSimpleName() + ": " + String.valueOf(t.getMessage());
        } finally {
            if (c != null) try { c.disconnect(); } catch (Exception ignored) {}
        }
        return r;
    }

    public static Resp fetch(String method, String url, Map<String, String> headers, String body) {
        return fetch(method, url, headers, body, 15, 45, 24 * 1024 * 1024);
    }

    public static Resp get(String url, Map<String, String> headers) {
        return fetch("GET", url, headers, null);
    }
}
