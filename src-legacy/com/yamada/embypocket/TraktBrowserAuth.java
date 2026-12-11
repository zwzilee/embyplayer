package com.yamada.embypocket;

import android.net.Uri;
import android.util.Base64;
import org.json.JSONObject;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.HashMap;
import java.util.Map;

/** Called under the TraktSync lock. Pending material lives in the keystore-backed TraktStore. */
final class TraktBrowserAuth {
    static final String REDIRECT="https://bp-player.bp-player-app.workers.dev/trakt/callback";
    private static final String KEY="browser_pending";
    private static final long TTL=600_000L;
    private static final SecureRandom RNG=new SecureRandom();
    private final TraktStore store;
    TraktBrowserAuth(TraktStore store){this.store=store;}

    private static String encode(byte[] bytes){return Base64.encodeToString(bytes,Base64.URL_SAFE|Base64.NO_PADDING|Base64.NO_WRAP);}
    private static String nonce(){byte[] b=new byte[32];RNG.nextBytes(b);return encode(b);}
    String start(String client)throws Exception {
        String state=nonce(), verifier=nonce();
        String challenge=encode(MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII)));
        String url=Uri.parse("https://trakt.tv/oauth/authorize").buildUpon().appendQueryParameter("response_type","code")
            .appendQueryParameter("client_id",client).appendQueryParameter("redirect_uri",REDIRECT).appendQueryParameter("state",state)
            .appendQueryParameter("code_challenge_method","S256").appendQueryParameter("code_challenge",challenge).build().toString();
        store.write(KEY,new JSONObject().put("state",state).put("verifier",verifier).put("client",client).put("created",System.currentTimeMillis()).toString());
        return url;
    }
    void clear()throws Exception {if(!store.read(KEY).isEmpty())store.write(KEY,"");}
    private JSONObject pending(String client){
        try {
            JSONObject p=new JSONObject(store.read(KEY));long created=p.getLong("created"),now=System.currentTimeMillis();
            if(created<=now && created>now-TTL && client.equals(p.getString("client")) && p.getString("state").matches("[A-Za-z0-9_-]{43}") && p.getString("verifier").matches("[A-Za-z0-9_-]{43}"))return p;
        }catch(org.json.JSONException ignored){}
        return null;
    }
    boolean waiting(String client){return pending(client)!=null;}
    static final class Reply {
        final String code,verifier;
        Reply(String code,String verifier){this.code=code;this.verifier=verifier;}
    }
    Reply consume(Uri uri,String client)throws Exception {
        if(uri==null)return null;
        String raw=uri.toString();
        if(raw.length()>8192 || !raw.startsWith("bp-player://trakt/callback?") || raw.indexOf('#')>=0)return null;
        Map<String,String> params=new HashMap<>();
        try {
            String query=new URI(raw).getRawQuery();
            for(String pair:query.split("&",-1)){
                int i=pair.indexOf('=');if(i<=0)return null;
                String key=pair.substring(0,i),value=Uri.decode(pair.substring(i+1));
                if(!key.matches("[A-Za-z0-9_]+") || params.put(key,value)!=null)return null;
            }
        }catch(java.net.URISyntaxException e){return null;}
        String code=params.get("code"),error=params.get("error"),state=params.get("state");
        if((code==null)==(error==null) || state==null || !state.matches("[A-Za-z0-9_-]{43}"))return null;
        if(!(code==null?error:code).matches("[!-~]{1,4096}"))return null;
        JSONObject p=pending(client);
        if(p==null || !MessageDigest.isEqual(state.getBytes(StandardCharsets.US_ASCII),p.getString("state").getBytes(StandardCharsets.US_ASCII)))return null;
        store.write(KEY,""); // Commit before scheduling an exchange; never retry an ambiguous exchange.
        return new Reply(code,p.getString("verifier"));
    }
}
