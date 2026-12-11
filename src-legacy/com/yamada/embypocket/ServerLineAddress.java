package com.yamada.embypocket;

import java.net.URI;
import java.net.URISyntaxException;

/** Strict address form parser. Pure Java; never resolves DNS or exposes URL credentials. */
final class ServerLineAddress {
    final String origin;
    final String path;
    final boolean https;
    final String hostPort;

    private ServerLineAddress(String origin, String path, boolean https, String hostPort) {
        this.origin = origin; this.path = path; this.https = https; this.hostPort = hostPort;
    }

    static ServerLineAddress parse(String address, String explicitPath, boolean https) {
        String raw = address == null ? "" : address.trim();
        if (raw.isEmpty()) throw new IllegalArgumentException("请填写主机或完整 HTTP(S) 地址");
        if (!raw.contains("://")) raw = (https ? "https://" : "http://") + raw;
        try {
            URI u = new URI(raw);
            String scheme = u.getScheme();
            if (!"https".equalsIgnoreCase(scheme) && !"http".equalsIgnoreCase(scheme))
                throw new IllegalArgumentException("仅支持 HTTP / HTTPS");
            if (u.getRawUserInfo() != null || u.getRawQuery() != null || u.getRawFragment() != null)
                throw new IllegalArgumentException("地址不能包含账号、密码、查询参数或片段");
            String host = u.getHost();
            if (host == null || host.isEmpty()) throw new IllegalArgumentException("主机无效；IPv6 请使用 [地址]:端口");
            String authority = u.getRawAuthority();
            int port = u.getPort();
            if (port == 0 || port > 65535 || authority.endsWith(":"))
                throw new IllegalArgumentException("端口必须为 1–65535");
            String embedded = cleanPath(u.getRawPath());
            String supplied = cleanPath(explicitPath);
            if (!embedded.isEmpty() && !supplied.isEmpty() && !embedded.equals(supplied))
                throw new IllegalArgumentException("完整地址已带路径，请清空独立路径或保持两者一致");
            String path = supplied.isEmpty() ? embedded : supplied;
            String origin = scheme.toLowerCase(java.util.Locale.US) + "://" + authority;
            return new ServerLineAddress(origin, path, "https".equalsIgnoreCase(scheme), authority);
        } catch (URISyntaxException e) {
            throw new IllegalArgumentException("地址格式无效（空格需编码，IPv6 需加方括号）");
        }
    }

    static String cleanPath(String value) {
        String p = value == null ? "" : value.trim();
        while (p.startsWith("/")) p = p.substring(1);
        while (p.endsWith("/")) p = p.substring(0, p.length() - 1);
        if (p.indexOf('?') >= 0 || p.indexOf('#') >= 0 || p.indexOf('\\') >= 0)
            throw new IllegalArgumentException("路径不能包含查询参数、片段或反斜杠");
        try { if (!p.isEmpty()) new URI("https://validation.invalid/" + p); }
        catch (URISyntaxException e) { throw new IllegalArgumentException("路径格式无效"); }
        return p;
    }

    static String join(String origin, String path) {
        String o = origin == null ? "" : origin.trim();
        while (o.endsWith("/")) o = o.substring(0, o.length() - 1);
        String p = cleanPath(path);
        return p.isEmpty() ? o : o + "/" + p;
    }
}
