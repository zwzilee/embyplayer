package com.yamada.embypocket;

import java.io.*;
import java.net.*;
import java.util.*;
import org.json.*;

/** Bounded metadata discovery. Never guesses mirrors, follows redirects, or probes advertised off-site URLs. */
public final class ServerDiscovery {
    private ServerDiscovery() {}
    public interface Transport {
        JSONObject request(Server server, String method, String endpoint, String query, String body, boolean authenticated);
    }
    public static final Transport NETWORK = new Transport() {
        public JSONObject request(Server server,String method,String endpoint,String query,String body,boolean authenticated) {
            JSONObject result=new JSONObject();HttpURLConnection c=null;
            try {
                Server request=Server.fromJson(server.toJson());
                if(!authenticated){request.token="";request.username="";request.password="";request.userId="";request.deviceId="public-probe";}
                String address=EmbyApi.url(request,endpoint,query);
                ServerAddress.parse(address.substring(0,address.indexOf('?')<0?address.length():address.indexOf('?')));
                c=(HttpURLConnection)new URL(address).openConnection();
                if(request.insecure&&c instanceof javax.net.ssl.HttpsURLConnection){
                    javax.net.ssl.SSLSocketFactory f=Util.lenientSocketFactory();
                    if(f!=null){javax.net.ssl.HttpsURLConnection h=(javax.net.ssl.HttpsURLConnection)c;
                        h.setSSLSocketFactory(f);h.setHostnameVerifier(Util.lenientHostnameVerifier());}
                }
                c.setInstanceFollowRedirects(false);c.setConnectTimeout(5000);c.setReadTimeout(5000);c.setRequestMethod(method);
                for(Map.Entry<String,String> e:EmbyApi.headers(request,body!=null).entrySet())c.setRequestProperty(e.getKey(),e.getValue());
                if(body!=null){c.setDoOutput(true);try(OutputStream out=c.getOutputStream()){out.write(body.getBytes("UTF-8"));}}
                int status=c.getResponseCode();result.put("status",status);result.put("ok",status>=200&&status<300);
                InputStream in=status>=400?c.getErrorStream():c.getInputStream();
                if(in!=null)try(InputStream input=in;ByteArrayOutputStream bytes=new ByteArrayOutputStream()){
                    byte[] buffer=new byte[4096];int n;long deadline=System.nanoTime()+8000000000L;
                    while((n=input.read(buffer))!=-1){
                        if(bytes.size()+n>1024*1024||System.nanoTime()>deadline)throw new IOException("Metadata response limit exceeded");
                        bytes.write(buffer,0,n);
                    }
                    String text=new String(bytes.toByteArray(),"UTF-8").trim();
                    if(text.startsWith("{"))result.put("json",new JSONObject(text));
                }
            }catch(Exception e){try{result.put("ok",false);result.put("error",e.getClass().getSimpleName());result.put("network_error",e instanceof java.net.SocketException||e instanceof java.net.SocketTimeoutException||e instanceof java.net.UnknownHostException||e instanceof javax.net.ssl.SSLException||e instanceof java.io.InterruptedIOException);}catch(Exception ignored){}}
            finally{if(c!=null)c.disconnect();}
            return result;
        }
    };
    public static boolean networkFailure(JSONObject response) {
        return response!=null&&!response.optBoolean("ok",false)&&response.optInt("status",0)<=0&&response.optBoolean("network_error",false);
    }
    /** Public identity check carries NO account token/password. ID is a consistency check, not cryptographic trust. */
    public static boolean verify(Server candidate,String expectedId,Transport transport) {
        if(expectedId==null||expectedId.isEmpty())return false;
        try{ServerAddress.parse(candidate.root());}catch(IllegalArgumentException e){return false;}
        JSONObject result=transport.request(candidate,"GET","System/Info/Public",null,null,false);
        JSONObject info=result.optJSONObject("json");
        return result.optBoolean("ok",false)&&info!=null&&expectedId.equals(info.optString("Id",""));
    }
    /** Run only after authentication; mutates snapshot, caller owns persistence/threading.
     * Advertised other-origin addresses are returned for explicit user review, NEVER probed/persisted.
     * Only same-origin, public-ID-verified routes may become lines. Maximum two advertised candidates.
     */
    /**
     * Same request as refreshCounts, but tells the caller whether the server answered at all.
     * Used to paint dead servers red without triggering an AuthenticateByName (and a login
     * alert on the owner's phone).
     */
    public static boolean probeCounts(Server server) {
        if (server == null || server.token == null || server.token.isEmpty()
                || server.userId == null || server.userId.isEmpty()) return false;
        try {
            JSONObject response = NETWORK.request(server, "GET", "Items/Counts",
                    "UserId=" + URLEncoder.encode(server.userId, "UTF-8"), null, true);
            JSONObject counts = response.optJSONObject("json");
            if (!response.optBoolean("ok", false) || counts == null) return false;
            if (counts.has("MovieCount") && counts.optLong("MovieCount", -1) >= 0)
                server.movieCount = counts.optLong("MovieCount", -1);
            if (counts.has("SeriesCount") && counts.optLong("SeriesCount", -1) >= 0)
                server.seriesCount = counts.optLong("SeriesCount", -1);
            return true;
        } catch (Exception ignored) {
            return false;
        }
    }

    public static void refreshCounts(Server server) { refreshCounts(server,NETWORK); }
    public static void refreshCounts(Server server,Transport transport) {
        if(server==null||!server.signedIn()||server.userId==null||server.userId.isEmpty())return;
        try {
            JSONObject response=transport.request(server,"GET","Items/Counts","UserId="+URLEncoder.encode(server.userId,"UTF-8"),null,true);
            JSONObject counts=response.optJSONObject("json");
            if(!response.optBoolean("ok",false)||counts==null)return;
            if(counts.has("MovieCount")&&counts.optLong("MovieCount",-1)>=0)server.movieCount=counts.optLong("MovieCount",-1);
            if(counts.has("SeriesCount")&&counts.optLong("SeriesCount",-1)>=0)server.seriesCount=counts.optLong("SeriesCount",-1);
        }catch(Exception ignored){}
    }
}
