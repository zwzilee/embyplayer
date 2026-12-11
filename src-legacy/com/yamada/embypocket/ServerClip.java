package com.yamada.embypocket;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 剪贴板服务器信息识别。
 *
 * 面向真实分享文本，例如：
 * <pre>
 * ▎↓目前线路 &amp; 用户密码：asd12300
 * 🟢线路00:
 * https://link00.okemby.org:8443
 * 🟢线路01:
 * https://link01.okemby.org:8443
 * 协议是：https
 * 服务器是：link00.okemby.org 或 link01.okemby.org
 * 端口是：8443
 * 禁止泄露地址，禁下载……
 * </pre>
 *
 * 规则：
 * - 只认「标签」后面的内容；公告里的长句、在线人数、时间戳之类不会被当成账号；
 * - 没有账号标签时用户名留空，密码只保留真正的值；
 * - 无任何标签（纯「地址 / 账号 / 密码」几行）时，按先账号、后密码的顺序识别；
 * - 多行地址：第一条是主线路，其余自动进备用线路。
 */
final class ServerClip {
    final List<String> urls = new ArrayList<>();
    String username = "";
    String password = "";
    String name = "";
    String note = "";
    /** 全文一个中文字符都没有，才允许「无标签两行 = 账号+密码」的兜底。 */
    private boolean asciiOnly = true;

    boolean reached() { return !urls.isEmpty() || !username.isEmpty() || !password.isEmpty(); }

    private static final String[] URL_LABELS = {"服务器", "地址", "线路", "网址", "域名", "主机", "url", "host", "server", "endpoint", "base"};
    private static final String[] USER_LABELS = {"用户名", "用户账号", "账号", "帐号", "账户", "user", "username", "account", "login"};
    private static final String[] PASS_LABELS = {"用户密码", "密码", "口令", "password", "passwd", "pwd", "pass"};
    private static final String[] NAME_LABELS = {"名称", "名字", "备注", "name", "note", "remark", "label"};
    private static final String[] PORT_LABELS = {"端口", "port"};
    private static final String[] IGNORE_LABELS = {"协议", "scheme", "protocol"};

    static ServerClip parse(String raw) {
        ServerClip out = new ServerClip();
        if (raw == null) return out;

        String text = raw.replace('\u00A0', ' ').replace('\u3000', ' ')
                .replace("\r\n", "\n").replace('\r', '\n');
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) > 0x2E80) { out.asciiOnly = false; break; }
        }

        String[] lines = text.split("\n");
        String pendingKind = "";       // 上一行只有标签没有值："线路00:" → 下一行是地址
        String pendingPort = "";
        List<String> bareTokens = new ArrayList<>();

        for (String line : lines) {
            String s = clean(line);
            if (s.isEmpty()) continue;

            // 一行里可能用 | & 、 · 分隔多段
            String[] chunks = s.split("\\s*[|&•·、，,]\\s*");
            for (String chunk : chunks) {
                String piece = clean(chunk);
                if (piece.isEmpty()) continue;

                String[] hit = scanAll(piece);
                String kind = hit[0];
                String value = hit[1];

                if (!kind.isEmpty()) {
                    if (kind.equals("ignore")) { pendingKind = ""; continue; }
                    if (kind.equals("port")) {
                        String digits = value.replaceAll("[^0-9]", "");
                        if (!digits.isEmpty()) pendingPort = digits;
                        else pendingKind = "port";
                        continue;
                    }
                    if (kind.equals("url")) {
                        if (value.isEmpty()) { pendingKind = "url"; continue; }
                        pendingKind = "";
                        for (String candidate : value.split("\\s+|或|、|/|；|;")) {
                            String normalized = normalize(candidate);
                            if (normalized != null) out.urls.add(normalized);
                        }
                        continue;
                    }
                    if (value.isEmpty()) { pendingKind = kind; continue; }
                    pendingKind = "";
                    if (kind.equals("user")) { if (out.username.isEmpty()) out.username = value; }
                    else if (kind.equals("pass")) { if (out.password.isEmpty()) out.password = value; }
                    else if (kind.equals("name")) { if (out.name.isEmpty()) out.name = value; }
                    continue;
                }

                // 没有标签：先看是不是地址 / 端口（单段英文词不当作域名）
                String asUrl = looksLikeAddress(piece) ? normalize(piece) : null;
                if (asUrl != null) {
                    out.urls.add(asUrl);
                    pendingKind = "";
                    continue;
                }
                if (piece.matches("[0-9]{1,5}")) {
                    if (!pendingKind.equals("port") && !out.urls.isEmpty() && !hasPort(out.urls.get(out.urls.size() - 1))) {
                        String withPort = addPort(out.urls.get(out.urls.size() - 1), piece);
                        if (withPort != null) { out.urls.set(out.urls.size() - 1, withPort); continue; }
                    }
                    pendingPort = piece;
                    continue;
                }
                // 上一行是 "线路00:" 这类只有标签的：这一行就是它的值
                if (pendingKind.equals("url")) {
                    String pendingUrl = looksLikeAddress(piece) ? normalize(piece) : null;
                    if (pendingUrl != null) out.urls.add(pendingUrl);
                    pendingKind = "";
                    continue;
                }
                if (pendingKind.equals("port")) {
                    String digits = piece.replaceAll("[^0-9]", "");
                    if (!digits.isEmpty()) { pendingPort = digits; pendingKind = ""; continue; }
                }
                // 其余只当作「可能的账号密码」候选，最后再严格筛选
                for (String tok : piece.split("\\s+")) {
                    if (looksLikeCredential(tok)) bareTokens.add(tok);
                }
            }
        }

        if (!pendingPort.isEmpty()) {
            for (int i = 0; i < out.urls.size(); i++) {
                if (!hasPort(out.urls.get(i))) {
                    String withPort = addPort(out.urls.get(i), pendingPort);
                    if (withPort != null) out.urls.set(i, withPort);
                }
            }
        }
        // 同一地址在公告里可能被重复提到，按完整 URL 去重
        List<String> unique = new ArrayList<>();
        for (String url : out.urls) {
            boolean seen = false;
            for (String old : unique) if (old.equalsIgnoreCase(url)) { seen = true; break; }
            if (!seen) unique.add(url);
        }
        out.urls.clear();
        out.urls.addAll(unique);

        // 兜底：整篇没有中文、且没有任何账号标签时，才把干净的两段文本当作「账号 密码」
        if (out.asciiOnly && out.username.isEmpty() && out.password.isEmpty()) {
            List<String> pool = new ArrayList<>();
            for (String token : bareTokens) {
                for (String part : token.split("\\s+")) {
                    if (looksLikeCredential(part)) pool.add(part);
                }
            }
            if (pool.size() >= 2) {
                out.username = pool.get(0);
                out.password = pool.get(1);
            } else if (pool.size() == 1 && pool.get(0).contains(":")) {
                String one = pool.get(0);
                int sep = one.indexOf(':');
                out.username = one.substring(0, sep).trim();
                out.password = one.substring(sep + 1).trim();
            }
        }
        return out;
    }

    /** 去掉行首的装饰符号（▎🟢⚠️·•-—>↓ 等），保留第一个字母/数字/中文。 */
    private static String clean(String s) {
        if (s == null) return "";
        String t = s.trim();
        int i = 0;
        while (i < t.length()) {
            char c = t.charAt(i);
            if (Character.isLetterOrDigit(c) || c == '@') break;
            i++;
        }
        t = t.substring(i).trim();
        // 去掉行尾的装饰
        int end = t.length();
        while (end > 0) {
            char c = t.charAt(end - 1);
            if (Character.isLetterOrDigit(c) || c == '/' || c == ']' || c == ':') break;
            end--;
        }
        return t.substring(0, end).trim();
    }

    /** 返回 {kind, value}；没命中返回 {"",""}。 */
    private static String[] scanAll(String piece) {
        String lower = piece.toLowerCase(Locale.ROOT);
        String[] kinds = {"url", "user", "pass", "name", "port", "ignore"};
        String[][] table = {URL_LABELS, USER_LABELS, PASS_LABELS, NAME_LABELS, PORT_LABELS, IGNORE_LABELS};
        int bestIndex = Integer.MAX_VALUE, bestLength = -1;
        String bestKind = "";
        for (int t = 0; t < table.length; t++) {
            for (String label : table[t]) {
                int idx = lower.indexOf(label);
                if (idx < 0) continue;
                if (idx > 0 && Character.isLetterOrDigit(lower.charAt(idx - 1))) continue;
                // 纯英文标签后面必须是冒号/等号，否则 "user pass" 这种无标签账号密码
                // 行会被误判成 "user:" 标签
                int after = idx + label.length();
                if (!isCjk(label)) {
                    if (after >= lower.length()) continue;
                    char n = lower.charAt(after);
                    if (n != ':' && n != '=' && n != '＝') continue;
                }
                // 越靠前越优先；同位置取更长的标签（「用户密码」优先于「密码」）
                if (idx < bestIndex || (idx == bestIndex && label.length() > bestLength)) {
                    bestIndex = idx;
                    bestLength = label.length();
                    bestKind = kinds[t];
                }
            }
        }
        if (bestKind.isEmpty()) return new String[]{"", ""};
        int from = bestIndex + bestLength;
        // 标签后面可能跟编号（线路00）与连接符（是/为/：/=/空格）
        while (from < piece.length() && Character.isDigit(piece.charAt(from))) from++;
        while (from < piece.length()) {
            char c = piece.charAt(from);
            if (c == ' ' || c == '：' || c == ':' || c == '=' || c == '＝' || c == '是' || c == '为'
                    || c == '-' || c == '_' || c == '—') from++;
            else break;
        }
        String value = piece.substring(Math.min(from, piece.length())).trim();
        return new String[]{bestKind, value};
    }


    private static boolean isCjk(String label) {
        for (int i = 0; i < label.length(); i++) if (label.charAt(i) > 0x2E80) return true;
        return false;
    }

    /** 像地址的 token：带协议、含点、带端口、localhost 或 IPv6 方括号。 */
    private static boolean looksLikeAddress(String piece) {
        if (piece == null) return false;
        String s = piece.trim();
        if (s.isEmpty()) return false;
        if (s.contains("://")) return true;
        String host = s;
        int slash = host.indexOf('/');
        if (slash > 0) host = host.substring(0, slash);
        if (host.startsWith("[")) return true;
        int colon = host.lastIndexOf(':');
        if (colon > 0 && host.substring(colon + 1).matches("[0-9]{1,5}")) return true;
        return host.contains(".") || host.equalsIgnoreCase("localhost");
    }

    /** 账号密码候选：短、无标点、含字母，排除时间戳/URL 片段。 */
    private static boolean looksLikeCredential(String token) {
        if (token == null) return false;
        String t = token.trim();
        if (t.isEmpty() || t.length() > 40) return false;
        if (!t.matches("[\\p{L}\\p{N}_.@:\\-]+")) return false;
        if (t.contains("://") || t.contains("/")) return false;
        if (!t.matches(".*[\\p{L}].*")) return false;
        return true;
    }

    private static boolean hasPort(String url) {
        try {
            ServerAddress.Address a = ServerAddress.parse(url, true);
            return a.port >= 0;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private static String addPort(String url, String port) {
        try {
            ServerAddress.Address a = ServerAddress.parse(url, true);
            if (a.port >= 0) return url;
            return ServerAddress.build(a.host, port, a.path, a.https);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /** 补全协议并校验；不是合法地址返回 null。 */
    private static String normalize(String value) {
        String v = value == null ? "" : value.trim();
        if (v.isEmpty()) return null;
        while (v.endsWith("。") || v.endsWith("，") || v.endsWith(")") || v.endsWith("）")
                || v.endsWith("、") || v.endsWith(";") || v.endsWith("；")) {
            v = v.substring(0, v.length() - 1).trim();
        }
        if (v.isEmpty() || v.length() > 300) return null;
        if (v.contains(" ") || v.contains("\t")) return null;
        try {
            ServerAddress.Address a = ServerAddress.parse(v, true);
            return a.url();
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
