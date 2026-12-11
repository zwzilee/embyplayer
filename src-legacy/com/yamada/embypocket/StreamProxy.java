package com.yamada.embypocket;

import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Tiny loopback HTTP server that re-serves an absolute stream url with the Emby
 * auth headers attached. External players (mpv / VLC / MX) get a plain
 * http://127.0.0.1:PORT/s/<token>/<name> url and never see the api_key.
 *
 * Range requests are forwarded verbatim so seeking works.
 */
public final class StreamProxy {

    public static final StreamProxy I = new StreamProxy();
    /** Tail is fetched in windows instead of one long-lived ranged connection. */
    private static final long CHUNK = 16L * 1024 * 1024;

    private volatile ServerSocket socket;
    private volatile int port = 0;
    private final Map<String, Entry> entries = new ConcurrentHashMap<>();
    private final AtomicLong counter = new AtomicLong(1);
    private final ExecutorService pool = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "stream-proxy");
        t.setDaemon(true);
        return t;
    });

    public static final class Entry {
        public final String url;
        public final Map<String, String> headers;
        public final String mime;
        public final String name;
        /** Preloaded head of this stream, or null. Both Exo and mpv read it through this proxy. */
        final File preload;
        final long preloadLength;
        final long totalLength;

        Entry(String url, Map<String, String> headers, String mime, String name,
              File preload, long preloadLength, long totalLength) {
            this.url = url;
            this.headers = headers;
            this.mime = mime;
            this.name = name;
            this.preload = preload;
            this.preloadLength = preload == null ? 0 : preloadLength;
            this.totalLength = totalLength;
        }
        boolean hasPreload() { return preload != null && preload.isFile() && preloadLength > 0; }
    }

    public synchronized int ensureStarted() {
        if (socket != null && !socket.isClosed()) return port;
        try {
            ServerSocket ss = new ServerSocket(0, 64, InetAddress.getByName("127.0.0.1"));
            ss.setReuseAddress(true);
            socket = ss;
            port = ss.getLocalPort();
            Thread acc = new Thread(() -> acceptLoop(ss), "stream-proxy-accept");
            acc.setDaemon(true);
            acc.start();
        } catch (Exception e) {
            port = 0;
        }
        return port;
    }

    public int port() {
        return port;
    }

    /** Register a stream and return a loopback url for the player. */
    public String publish(String url, Map<String, String> headers, String mime, String name) {
        return publish(url, headers, mime, name, null, 0, -1);
    }

    /** Same as publish, but serves the preloaded head from disk before touching the network. */
    public String publish(String url, Map<String, String> headers, String mime, String name,
                          File preload, long preloadLength, long totalLength) {
        int p = ensureStarted();
        if (p == 0) return url;
        String id = Long.toString(counter.getAndIncrement(), 36) + Integer.toString(url.hashCode() & 0xffff, 36);
        entries.put(id, new Entry(url, headers, mime == null ? "video/mp4" : mime,
                sanitize(name == null ? "video" : name), preload, preloadLength, totalLength));
        return "http://127.0.0.1:" + p + "/s/" + id + "/" + sanitize(name == null ? "video" : name);
    }

    public void forget(String url) {
        if (url == null) return;
        for (Map.Entry<String, Entry> e : new ArrayList<>(entries.entrySet())) {
            if (url.equals(e.getValue().url)) entries.remove(e.getKey());
        }
    }

    private static String sanitize(String s) {
        StringBuilder sb = new StringBuilder();
        for (char c : s.toCharArray()) {
            if (Character.isLetterOrDigit(c) || c == '.' || c == '-' || c == '_') sb.append(c);
            else if (c == ' ') sb.append('_');
        }
        if (sb.length() == 0) sb.append("video");
        if (sb.length() > 96) sb.setLength(96);
        return sb.toString();
    }

    /** Parses "bytes=start-end"; end may be -1 for open-ended. Returns null when unparsable. */
    private static long[] parseRange(String header, long cached) {
        if (header == null || !header.toLowerCase(Locale.US).startsWith("bytes=")) return new long[]{0,-1};
        String spec = header.substring(6).trim();
        int dash = spec.indexOf('-');
        if (dash < 0) return null;
        try {
            String a = spec.substring(0, dash).trim(), b = spec.substring(dash + 1).trim();
            long start = a.isEmpty() ? -1 : Long.parseLong(a);
            long end = b.isEmpty() ? -1 : Long.parseLong(b);
            return new long[]{start, end};
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * Writes the cached prefix for [start,end] and, when the range runs past the cache,
     * continues with an upstream request from exactly where the file ends.
     */
    private boolean servePreload(Entry e, long start, long end, boolean headOnly, OutputStream out) {
        long total = e.totalLength > 0 ? e.totalLength : -1;
        long last = end >= 0 ? end : (total > 0 ? total - 1 : e.preloadLength - 1);
        long fromCache = Math.min(last, e.preloadLength - 1) - start + 1;
        if (fromCache <= 0) return false;
        boolean reachesBeyond = total > 0 ? last > e.preloadLength - 1 : false;

        // Open the upstream continuation FIRST: its status line discloses the real total size,
        // and the response headers must be written before a single body byte.
        HttpURLConnection tailConn = null;
        long upstreamTotal = total;
        if (reachesBeyond && !headOnly) {
            tailConn = openTail(e, e.preloadLength, last);
            if (tailConn != null && upstreamTotal <= 0) {
                String cr = tailConn.getHeaderField("Content-Range");
                if (cr != null) {
                    int slash = cr.lastIndexOf('/');
                    if (slash > 0) upstreamTotal = parseLong(cr.substring(slash + 1), -1);
                }
            }
        }
        if (upstreamTotal > 0) {
            total = upstreamTotal;
            if (end < 0) last = total - 1;
        }
        long contentLength = (last >= start ? last - start + 1 : fromCache);
        try {
            StringBuilder hd = new StringBuilder();
            boolean partial = !(start == 0 && total > 0 && last == total - 1);
            hd.append("HTTP/1.1 ").append(partial ? 206 : 200).append(partial ? " Partial Content" : " OK").append("\r\n");
            hd.append("Content-Type: ").append(e.mime).append("\r\n");
            hd.append("Accept-Ranges: bytes\r\n");
            hd.append("Content-Length: ").append(contentLength).append("\r\n");
            if (total > 0) hd.append("Content-Range: bytes ").append(start).append('-')
                    .append(start + contentLength - 1).append('/').append(total).append("\r\n");
            hd.append("Connection: close\r\n\r\n");
            out.write(hd.toString().getBytes("UTF-8"));
            out.flush();
            if (headOnly) return true;

            try (RandomAccessFile raf = new RandomAccessFile(e.preload, "r")) {
                raf.seek(start);
                byte[] buf = new byte[65536];
                long left = fromCache;
                while (left > 0) {
                    int n = raf.read(buf, 0, (int) Math.min(buf.length, left));
                    if (n <= 0) break;
                    out.write(buf, 0, n);
                    left -= n;
                }
            }
            out.flush();
            if (!reachesBeyond) return true;
            // Switch to the network for everything past the cached head.
            HttpURLConnection c = tailConn;
            try {
                long cursor = e.preloadLength;
                while (cursor <= last) {
                    long chunkEnd = Math.min(last, cursor + CHUNK - 1);
                    HttpURLConnection conn = (c != null && cursor == e.preloadLength) ? c : openTail(e, cursor, chunkEnd);
                    c = null;
                    if (conn == null) break;
                    long moved = 0;
                    try (InputStream in = conn.getInputStream()) {
                        byte[] buf = new byte[65536];
                        int n;
                        while ((n = in.read(buf)) > 0) { out.write(buf, 0, n); moved += n; }
                        out.flush();
                    } catch (Exception ignored) {
                        break;
                    } finally {
                        conn.disconnect();
                    }
                    if (moved <= 0) break;
                    cursor += moved;
                }
            } catch (Exception ignored) {
            } finally {
                if (c != null) c.disconnect();
            }
            return true;
        } catch (Exception error) {
            return false;
        }
    }

    /** Upstream request for the bytes after the cached head. Caller disconnects. */
    private HttpURLConnection openTail(Entry e, long from, long to) {
        try {
            HttpURLConnection c = (HttpURLConnection) new URL(e.url.replace(" ", "%20")).openConnection(Proxy.NO_PROXY);
            c.setConnectTimeout(15000);
            c.setReadTimeout(45000);
            c.setInstanceFollowRedirects(true);
            for (Map.Entry<String, String> h : e.headers.entrySet()) {
                if (h.getKey() == null || h.getValue() == null) continue;
                if (h.getKey().equalsIgnoreCase("Host") || h.getKey().equalsIgnoreCase("Connection")) continue;
                c.setRequestProperty(h.getKey(), h.getValue());
            }
            c.setRequestProperty("Range", "bytes=" + from + "-" + to);
            c.setRequestProperty("Accept-Encoding", "identity");
            if (c.getResponseCode() >= 400) { c.disconnect(); return null; }
            return c;
        } catch (Exception error) {
            return null;
        }
    }

    private void acceptLoop(ServerSocket ss) {
        while (!ss.isClosed()) {
            try {
                Socket s = ss.accept();
                pool.submit(() -> handle(s));
            } catch (Exception e) {
                if (ss.isClosed()) return;
            }
        }
    }

    private void handle(Socket s) {
        try {
            s.setSoTimeout(60_000);
            InputStream in = new BufferedInputStream(s.getInputStream(), 32768);
            OutputStream out = new BufferedOutputStream(s.getOutputStream(), 65536);

            String requestLine = readLine(in);
            if (requestLine == null) { s.close(); return; }
            String[] parts = requestLine.split(" ");
            if (parts.length < 2) { s.close(); return; }
            String method = parts[0];
            String target = parts[1];

            Map<String, String> reqHeaders = new LinkedHashMap<>();
            String line;
            while ((line = readLine(in)) != null && !line.isEmpty()) {
                int c = line.indexOf(':');
                if (c > 0) reqHeaders.put(line.substring(0, c).trim().toLowerCase(Locale.US),
                        line.substring(c + 1).trim());
            }

            if (target.equals("/health") || target.equals("/")) {
                respond(out, 200, "text/plain", "ok".getBytes("UTF-8"), null);
                s.close();
                return;
            }

            String id = null;
            if (target.startsWith("/s/")) {
                String rest = target.substring(3);
                int slash = rest.indexOf('/');
                id = slash > 0 ? rest.substring(0, slash) : rest;
            }
            Entry e = id == null ? null : entries.get(id);
            if (e == null) {
                respond(out, 404, "text/plain", "not found".getBytes("UTF-8"), null);
                s.close();
                return;
            }

            boolean isHead = "HEAD".equals(method);

            // Requests that begin inside the preloaded head are answered from disk: that is
            // what makes the next episode start instantly on either player core.
            if (e.hasPreload()) {
                long[] range = parseRange(reqHeaders.get("range"), e.preloadLength);
                if (range != null && range[0] >= 0 && range[0] < e.preloadLength) {
                    if (servePreload(e, range[0], range[1], isHead, out)) { s.close(); return; }
                }
            }
            // Upstream fetch with the player's Range header forwarded.
            HttpURLConnection c = null;
            int status = 0;
            String ctype = e.mime;
            long contentLength = -1;
            String contentRange = null;
            long totalLength = -1;
            try {
                c = (HttpURLConnection) new URL(e.url.replace(" ", "%20")).openConnection(Proxy.NO_PROXY);
                c.setRequestMethod(isHead ? "HEAD" : "GET");
                c.setConnectTimeout(15000);
                c.setReadTimeout(45000);
                c.setInstanceFollowRedirects(true);
                for (Map.Entry<String, String> h : e.headers.entrySet()) {
                    if (h.getKey() == null || h.getValue() == null) continue;
                    String k = h.getKey();
                    if (k.equalsIgnoreCase("Host") || k.equalsIgnoreCase("Connection")) continue;
                    c.setRequestProperty(k, h.getValue());
                }
                boolean hasUa=false;for(String hk:e.headers.keySet()){if(hk!=null&&hk.equalsIgnoreCase("User-Agent")){hasUa=true;break;}}
                if(!hasUa)c.setRequestProperty("User-Agent",PlaybackUa.current());
                String range = reqHeaders.get("range");
                if (range != null && !range.isEmpty()) c.setRequestProperty("Range", range);
                c.setRequestProperty("Accept-Encoding", "identity");
                status = c.getResponseCode();
                String ct = c.getContentType();
                if (ct != null && !ct.isEmpty()) ctype = ct;
                contentLength = c.getContentLengthLong();
                contentRange = c.getHeaderField("Content-Range");
                String cl = c.getHeaderField("Content-Length");
                if (cl != null && totalLength < 0) totalLength = parseLong(cl, -1);
                if (contentRange != null) {
                    int slash = contentRange.lastIndexOf('/');
                    if (slash > 0) totalLength = parseLong(contentRange.substring(slash + 1), -1);
                }
                if (status >= 400) {
                    respond(out, status, "text/plain", ("upstream " + status).getBytes("UTF-8"), null);
                    s.close();
                    return;
                }
            } catch (Exception ex) {
                respond(out, 502, "text/plain", ("proxy error: " + ex).getBytes("UTF-8"), null);
                s.close();
                return;
            }

            StringBuilder hd = new StringBuilder();
            hd.append("HTTP/1.1 ").append(status).append(" ").append(status == 206 ? "Partial Content" : "OK").append("\r\n");
            hd.append("Content-Type: ").append(ctype).append("\r\n");
            hd.append("Accept-Ranges: bytes\r\n");
            if (contentLength >= 0) hd.append("Content-Length: ").append(contentLength).append("\r\n");
            if (contentRange != null) hd.append("Content-Range: ").append(contentRange).append("\r\n");
            hd.append("Connection: close\r\n\r\n");
            out.write(hd.toString().getBytes("UTF-8"));
            out.flush();

            if (isHead) { out.flush(); s.close(); if (c != null) c.disconnect(); return; }

            InputStream up = null;
            try {
                up = c.getInputStream();
            } catch (IOException ioe) {
                up = c.getErrorStream();
            }
            if (up != null) {
                byte[] buf = new byte[65536];
                int n;
                try {
                    while ((n = up.read(buf)) > 0) {
                        out.write(buf, 0, n);
                    }
                } catch (IOException ignored) {
                }
                Util.close(up);
            }
            out.flush();
            if (c != null) c.disconnect();
            s.close();
        } catch (Exception ignored) {
        } finally {
            try { s.close(); } catch (Exception ignored) {}
        }
    }

    private static long parseLong(String s, long def) {
        try { return Long.parseLong(s.trim()); } catch (Exception e) { return def; }
    }

    private static void respond(OutputStream out, int status, String type, byte[] body, String extra) throws IOException {
        StringBuilder sb = new StringBuilder();
        sb.append("HTTP/1.1 ").append(status).append(" X\r\n");
        sb.append("Content-Type: ").append(type).append("\r\n");
        sb.append("Content-Length: ").append(body.length).append("\r\n");
        sb.append("Access-Control-Allow-Origin: *\r\n");
        if (extra != null) sb.append(extra);
        sb.append("Connection: close\r\n\r\n");
        out.write(sb.toString().getBytes("UTF-8"));
        out.write(body);
        out.flush();
    }

    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        int c;
        while ((c = in.read()) >= 0) {
            if (c == '\n') break;
            if (c != '\r') bos.write(c);
            if (bos.size() > 8192) break;
        }
        if (c < 0 && bos.size() == 0) return null;
        return new String(bos.toByteArray(), "UTF-8");
    }
}
