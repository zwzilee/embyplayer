package com.yamada.embypocket;

import java.net.URI;
import java.util.Locale;

/** Strict editor for NEW addresses only. Never run old stored proxy roots through URI.normalize(). */
public final class ServerAddress {
    private ServerAddress() {}
    public static final class Address {
        public final String host, path;
        public final int port;
        public final boolean https;
        private Address(String host, int port, String path, boolean https) {
            this.host=host; this.port=port; this.path=path; this.https=https;
        }
        public String origin() {
            String h=host.indexOf(':')>=0 ? "["+host+"]" : host;
            return (https?"https://":"http://")+h+(port<0?"":":"+port);
        }
        public String url() { return origin()+path; }
    }
    public static Address parse(String input) { return parse(input, false); }
    public static Address parse(String input, boolean defaultHttps) {
        String value=input==null?"":input.trim();
        if(value.isEmpty())throw new IllegalArgumentException("请输入服务器地址");
        for(int i=0;i<value.length();i++)if(Character.isWhitespace(value.charAt(i))||Character.isISOControl(value.charAt(i)))
            throw new IllegalArgumentException("地址不能包含空格或控制字符");
        if(value.indexOf('\\')>=0)throw new IllegalArgumentException("地址不能包含反斜杠");
        if(!value.contains("://")) {
            int slash=value.indexOf('/');
            String authority=slash<0?value:value.substring(0,slash);
            String suffix=slash<0?"":value.substring(slash);
            // An unbracketed IPv6 literal always denotes a host, never a host:port pair.
            if(!authority.startsWith("[")&&count(authority,':')>1) authority="["+authority+"]";
            value=(defaultHttps?"https://":"http://")+authority+suffix;
        }
        try {
            URI u=new URI(value);
            String scheme=u.getScheme()==null?"":u.getScheme().toLowerCase(Locale.US);
            if(!scheme.equals("http")&&!scheme.equals("https"))throw new IllegalArgumentException("仅支持 HTTP/HTTPS");
            if(u.getRawUserInfo()!=null||u.getRawQuery()!=null||u.getRawFragment()!=null)
                throw new IllegalArgumentException("地址不能包含账号、查询参数或片段");
            String host=u.getHost();
            if(host==null||host.isEmpty())throw new IllegalArgumentException("无效的主机或端口；IPv6 端口请使用 [地址]:端口");
            if(host.startsWith("[")&&host.endsWith("]"))host=host.substring(1,host.length()-1);
            int port=u.getPort();
            if(port==0||port>65535||port< -1||u.getRawAuthority().endsWith(":"))throw new IllegalArgumentException("端口必须为 1–65535");
            return new Address(host,port,u.getRawPath()==null?"":u.getRawPath(),scheme.equals("https"));
        } catch(IllegalArgumentException e){throw e;} catch(Exception e){throw new IllegalArgumentException("无效的服务器地址",e);}
    }
    /** Full URL is authoritative, including its scheme/port/path. Separate controls apply to bare hosts only. */
    public static String build(String host, String port, String path, boolean https) {
        String h=host==null?"":host.trim();
        if(h.contains("://"))return parse(h,https).url();
        Address base=parse(h,https);
        String p=port==null?"":port.trim();
        int n=base.port;
        if(!p.isEmpty()) {
            if(!p.matches("[0-9]{1,5}"))throw new IllegalArgumentException("端口必须为 1–65535");
            n=Integer.parseInt(p);if(n<1||n>65535)throw new IllegalArgumentException("端口必须为 1–65535");
        }
        String suffix=path==null?"":path.trim();
        if(suffix.isEmpty())suffix=base.path;
        else if(!suffix.startsWith("/"))suffix="/"+suffix;
        // Embedded http(s) proxy paths remain literal raw path segments.
        return parse(new Address(base.host,n,suffix,https).url()).url();
    }
    public static String build(String host, int port, String path, boolean https) {
        return build(host,port<0?"":String.valueOf(port),path,https);
    }
    public static boolean sameOrigin(String a,String b) {
        try {
            Address x=parse(a),y=parse(b);
            return x.https==y.https&&x.host.equalsIgnoreCase(y.host)&&effectivePort(x)==effectivePort(y);
        }catch(IllegalArgumentException e){return false;}
    }
    private static int effectivePort(Address a){return a.port<0?(a.https?443:80):a.port;}
    private static int count(String s,char c){int n=0;for(int i=0;i<s.length();i++)if(s.charAt(i)==c)n++;return n;}
}
