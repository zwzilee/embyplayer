package com.yamada.embypocket;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URL;
import java.nio.charset.Charset;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/**
 * Tiny HTTP/1.1 client that can send PROPFIND and MKCOL.
 *
 * <p>{@link java.net.HttpURLConnection#setRequestMethod} only accepts the methods listed in the
 * HTTP spec it implements, so WebDAV's two extra verbs throw
 * "Expected one of [OPTIONS, GET, HEAD, POST, PUT, DELETE, TRACE, PATCH]". Talking to the socket
 * directly sidesteps that limit, and it is the only reason this class exists.</p>
 */
final class DavClient {

    static final class Response {
        final int status;
        final Map<String, String> headers;
        final byte[] body;
        Response(int status, Map<String, String> headers, byte[] body) {
            this.status = status; this.headers = headers; this.body = body;
        }
        String text() { return new String(body, Charset.forName("UTF-8")); }
    }

    private DavClient() {}

    static Response request(String url, String method, String user, String pass,
                            Map<String, String> extraHeaders, byte[] body) throws IOException {
        String current = url;
        for (int hop = 0; hop < 4; hop++) {
            Response r = once(current, method, user, pass, extraHeaders, body);
            if (r.status == 301 || r.status == 302 || r.status == 307 || r.status == 308) {
                String location = r.headers.get("location");
                if (location == null || location.isEmpty()) return r;
                current = location.startsWith("http") ? location
                        : resolve(current, location);
                if (r.status == 307 || r.status == 308) continue;   // keep method and body
                if (r.status == 301 || r.status == 302) continue;   // WebDAV expects the same verb
            }
            return r;
        }
        throw new IOException("重定向过多");
    }

    private static String resolve(String base, String location) {
        try {
            URL b = new URL(base);
            if (location.startsWith("/")) {
                return b.getProtocol() + "://" + b.getHost()
                        + (b.getPort() > 0 ? ":" + b.getPort() : "") + location;
            }
            int slash = base.lastIndexOf('/');
            return base.substring(0, slash + 1) + location;
        } catch (Throwable t) { return location; }
    }

    private static Response once(String url, String method, String user, String pass,
                                 Map<String, String> extraHeaders, byte[] body) throws IOException {
        URL u = new URL(url);
        boolean tls = "https".equalsIgnoreCase(u.getProtocol());
        String host = u.getHost();
        int port = u.getPort() > 0 ? u.getPort() : (tls ? 443 : 80);
        String path = (u.getPath() == null || u.getPath().isEmpty()) ? "/" : u.getPath();
        if (u.getQuery() != null) path += "?" + u.getQuery();

        Socket socket = null;
        try {
            if (tls) {
                SSLSocket ssl = (SSLSocket) SSLSocketFactory.getDefault()
                        .createSocket(host, port);
                SSLParameters params = ssl.getSSLParameters();
                params.setEndpointIdentificationAlgorithm("HTTPS");
                ssl.setSSLParameters(params);
                ssl.startHandshake();
                socket = ssl;
            } else {
                socket = new Socket();
                socket.connect(new InetSocketAddress(host, port), 15000);
            }
            socket.setSoTimeout(30000);

            OutputStream out = socket.getOutputStream();
            StringBuilder head = new StringBuilder();
            head.append(method).append(' ').append(path).append(" HTTP/1.1\r\n");
            head.append("Host: ").append(host)
                    .append(port == (tls ? 443 : 80) ? "" : ":" + port).append("\r\n");
            head.append("User-Agent: BP-PLAYER\r\n");
            head.append("Accept: */*\r\n");
            head.append("Connection: close\r\n");
            if (user != null && !user.isEmpty()) {
                String token = android.util.Base64.encodeToString(
                        (user + ":" + (pass == null ? "" : pass)).getBytes("UTF-8"),
                        android.util.Base64.NO_WRAP);
                head.append("Authorization: Basic ").append(token).append("\r\n");
            }
            if (extraHeaders != null) {
                for (Map.Entry<String, String> e : extraHeaders.entrySet()) {
                    if (e.getKey() == null || e.getValue() == null) continue;
                    head.append(e.getKey()).append(": ").append(e.getValue()).append("\r\n");
                }
            }
            if (body != null) head.append("Content-Length: ").append(body.length).append("\r\n");
            else if ("PUT".equals(method) || "PROPFIND".equals(method)) head.append("Content-Length: 0\r\n");
            head.append("\r\n");
            out.write(head.toString().getBytes("UTF-8"));
            if (body != null) out.write(body);
            out.flush();

            InputStream in = new BufferedInputStream(socket.getInputStream());
            String statusLine = readLine(in);
            if (statusLine == null) throw new IOException("服务器没有响应");
            int status = 0;
            try {
                String[] parts = statusLine.split(" ");
                if (parts.length > 1) status = Integer.parseInt(parts[1]);
            } catch (Throwable ignored) {}

            Map<String, String> headers = new LinkedHashMap<>();
            String line;
            while ((line = readLine(in)) != null && !line.isEmpty()) {
                int colon = line.indexOf(':');
                if (colon > 0) {
                    headers.put(line.substring(0, colon).trim().toLowerCase(Locale.ROOT),
                            line.substring(colon + 1).trim());
                }
            }

            byte[] payload;
            String nonce = headers.get("transfer-encoding");
            if (nonce != null && nonce.toLowerCase(Locale.ROOT).contains("chunked")) {
                payload = readChunked(in);
            } else {
                String len = headers.get("content-length");
                int n = -1;
                try { if (len != null) n = Integer.parseInt(len.trim()); } catch (Throwable ignored) {}
                ByteArrayOutputStream buf = new ByteArrayOutputStream();
                byte[] b = new byte[8192];
                int read;
                if (n >= 0) {
                    int left = n;
                    while (left > 0 && (read = in.read(b, 0, Math.min(b.length, left))) > 0) {
                        buf.write(b, 0, read); left -= read;
                    }
                } else {
                    while ((read = in.read(b)) > 0) buf.write(b, 0, read);
                }
                payload = buf.toByteArray();
            }
            return new Response(status, headers, payload);
        } finally {
            try { if (socket != null) socket.close(); } catch (Throwable ignored) {}
        }
    }

    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        int c;
        while ((c = in.read()) >= 0) {
            if (c == '\n') break;
            if (c != '\r') buf.write(c);
        }
        if (c < 0 && buf.size() == 0) return null;
        return new String(buf.toByteArray(), Charset.forName("UTF-8"));
    }

    private static byte[] readChunked(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        while (true) {
            String sizeLine = readLine(in);
            if (sizeLine == null) break;
            int semi = sizeLine.indexOf(';');
            if (semi > 0) sizeLine = sizeLine.substring(0, semi);
            int size;
            try { size = Integer.parseInt(sizeLine.trim(), 16); } catch (Throwable t) { break; }
            if (size <= 0) { readLine(in); break; }
            byte[] b = new byte[size];
            int read = 0;
            while (read < size) {
                int n = in.read(b, read, size - read);
                if (n <= 0) break;
                read += n;
            }
            out.write(b, 0, read);
            readLine(in);
        }
        return out.toByteArray();
    }
}
