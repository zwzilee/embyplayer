package com.yamada.embypocket;

import java.net.URI;
import java.util.Locale;

/** Exact official origins, not arbitrary subdomains or string suffix matches. */
final class TraktAuthUrl {
    static String validate(String value) {
        try {
            URI uri=new URI(value.trim());
            String host=uri.getHost()==null?"":uri.getHost().toLowerCase(Locale.US);
            if(!"https".equalsIgnoreCase(uri.getScheme()) || uri.getRawUserInfo()!=null
                    || uri.getRawFragment()!=null || (uri.getPort()!=-1&&uri.getPort()!=443)
                    || !(host.equals("trakt.tv")||host.equals("www.trakt.tv")||host.equals("auth.trakt.tv")))
                throw new IllegalArgumentException();
            return uri.toASCIIString();
        } catch(Exception e) {throw new IllegalArgumentException("Trakt 授权地址无效");}
    }
}
