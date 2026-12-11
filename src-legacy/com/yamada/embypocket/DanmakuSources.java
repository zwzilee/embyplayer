package com.yamada.embypocket;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/** Multiple danmaku API sources, persisted in SharedPreferences("danmaku") key "sources". */
public final class DanmakuSources {
    public static final String PREFS="danmaku";
    public static final String KEY_SOURCES="sources";
    /** Pinned source URL chosen from the player panel; empty means "let the app choose". */
    public static final String KEY_ACTIVE="active";
    public static final String KEY_LEGACY_API="api";
    public static final String KEY_LEGACY_APP_ID="app_id";
    public static final String KEY_LEGACY_SECRET="app_secret";
    public static final String STATE_OK="OK";
    public static final String STATE_DOWN="DOWN";
    public static final String STATE_UNKNOWN="UNKNOWN";
    private static final int TIMEOUT_MS=6000;
    private static final ExecutorService POOL=Executors.newFixedThreadPool(3);
    private static final Handler MAIN=new Handler(Looper.getMainLooper());

    private DanmakuSources(){}

    public static final class Source {
        public String url="";
        public String name="";
        public String appId="";
        public String appSecret="";
        public String state=STATE_UNKNOWN;
        public long lastChecked;

        public Source() {}
        public Source(String url,String name,String appId,String appSecret){
            this.url=url==null?"":url;this.name=name==null?"":name;
            this.appId=appId==null?"":appId;this.appSecret=appSecret==null?"":appSecret;
        }
        public String host(){
            String u=url==null?"":url.trim();
            int i=u.indexOf("://");if(i>=0)u=u.substring(i+3);
            int s=u.indexOf('/');if(s>=0)u=u.substring(0,s);
            return u;
        }
        JSONObject toJson()throws Exception{
            JSONObject o=new JSONObject();o.put("url",url);o.put("name",name);
            o.put("appId",appId);o.put("appSecret",appSecret);
            o.put("state",state);o.put("lastChecked",lastChecked);return o;
        }
        static Source fromJson(JSONObject o){
            Source s=new Source(o.optString("url"),o.optString("name"),o.optString("appId"),o.optString("appSecret"));
            s.state=o.optString("state",STATE_UNKNOWN);s.lastChecked=o.optLong("lastChecked",0L);return s;
        }
    }

    private static SharedPreferences prefs(Context ctx){
        return ctx.getApplicationContext().getSharedPreferences(PREFS,Context.MODE_PRIVATE);
    }

    public static List<Source> list(Context ctx){
        List<Source> out=new ArrayList<>();
        SharedPreferences p=prefs(ctx);
        String raw=p.getString(KEY_SOURCES,null);
        if(raw!=null&&raw.trim().length()>0){
            try{
                JSONArray arr=new JSONArray(raw);
                for(int i=0;i<arr.length();i++){
                    JSONObject o=arr.optJSONObject(i);if(o!=null)out.add(Source.fromJson(o));
                }
            }catch(Exception ignored){}
        }
        if(out.isEmpty()){
            Source legacy=migrateLegacy(p);
            if(legacy!=null){
                out.add(legacy);
                save(ctx,out);
            }
        }
        return out;
    }

    /** Old single-source keys stay readable; they are never deleted. */
    private static Source migrateLegacy(SharedPreferences p){
        String api=p.getString(KEY_LEGACY_API,null);
        if(api==null||api.trim().length()==0)return null;
        Source s=new Source(api.trim(),"默认弹幕源",p.getString(KEY_LEGACY_APP_ID,""),p.getString(KEY_LEGACY_SECRET,""));
        return s;
    }

    public static void save(Context ctx,List<Source> sources){
        JSONArray arr=new JSONArray();
        if(sources!=null){
            for(Source s:sources){
                if(s==null)continue;
                try{arr.put(s.toJson());}catch(Exception ignored){}
            }
        }
        prefs(ctx).edit().putString(KEY_SOURCES,arr.toString()).apply();
    }

    public static Source add(Context ctx,Source source){
        List<Source> all=list(ctx);
        if(source==null)source=new Source("","","","");
        all.add(source);
        save(ctx,all);
        return source;
    }

    public static int firstOk(Context ctx){
        List<Source> all=list(ctx);
        for(int i=0;i<all.size();i++){
            if(STATE_OK.equals(all.get(i).state))return i;
        }
        return -1;
    }

    public static String summary(Context ctx){
        java.util.List<Source> a=list(ctx);
        if(a.isEmpty())return "未配置 · 点击添加";
        int ok=0;for(Source x:a)if(STATE_OK.equals(x.state))ok++;
        return a.size()+" 个源 · "+ok+" 可用";
    }

    /** The source the player is pinned to; empty means "let the app choose". */
    public static String activeUrl(Context ctx){
        String v=prefs(ctx).getString(KEY_ACTIVE,"");
        return v==null?"":v.trim();
    }

    public static void setActive(Context ctx,String url){
        prefs(ctx).edit().putString(KEY_ACTIVE,url==null?"":url.trim()).apply();
    }

    public static int indexOf(Context ctx,String url){
        String want=url==null?"":url.trim();
        List<Source> all=list(ctx);
        for(int i=0;i<all.size();i++){
            Source s=all.get(i);
            if(s!=null&&want.equals(s.url==null?"":s.url.trim()))return i;
        }
        return -1;
    }

    /** Explicit choice wins even when its probe is red; a reachable source is only the fallback. */
    public static Source primary(Context ctx){
        List<Source> all=list(ctx);
        if(all.isEmpty())return new Source("","","","");
        String active=activeUrl(ctx);
        if(active.length()>0){
            int i=indexOf(ctx,active);
            if(i>=0)return all.get(i);
        }
        for(Source s:all)if(STATE_OK.equals(s.state))return s;
        return all.get(0);
    }

    /** Probe the real v2 endpoint: a search answer counts, a reachable host is the fallback. */
    public static boolean probe(Context ctx,Source source){
        if(source==null||source.url==null||source.url.trim().length()==0)return false;
        String base=source.url.trim();
        if(!base.startsWith("http://")&&!base.startsWith("https://"))base="https://"+base;
        return apiAlive(base)||hostAlive(base);
    }

    /** Many deployments answer 404 on the bare root and only serve /api/v2/search/*. */
    private static boolean apiAlive(String base){
        HttpURLConnection conn=null;
        java.io.InputStream in=null;
        try{
            String root=base;
            while(root.endsWith("/"))root=root.substring(0,root.length()-1);
            if(!root.toLowerCase(java.util.Locale.ROOT).endsWith("/api/v2"))root+="/api/v2";
            URL url=new URL(root+"/search/episodes?anime="+java.net.URLEncoder.encode("测试","UTF-8"));
            conn=(HttpURLConnection)url.openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(TIMEOUT_MS);
            conn.setReadTimeout(TIMEOUT_MS);
            conn.setInstanceFollowRedirects(false);
            conn.setRequestProperty("User-Agent","BP PLAYER");
            conn.setRequestProperty("Accept","application/json");
            if(conn.getResponseCode()!=200)return false;
            in=conn.getInputStream();
            byte[] buf=new byte[512];
            int read=in.read(buf);
            if(read<=0)return false;
            String body=new String(buf,0,read,"UTF-8");
            return body.contains("errorCode")||body.contains("animes")||body.contains("episodeId");
        }catch(Exception e){
            return false;
        }finally{
            if(in!=null)try{in.close();}catch(Exception ignored){}
            if(conn!=null)try{conn.disconnect();}catch(Exception ignored){}
        }
    }

    /** GET the host root; 2xx/3xx and 401/403 all mean the host is reachable. */
    private static boolean hostAlive(String base){
        HttpURLConnection conn=null;
        try{
            conn=(HttpURLConnection)new URL(base).openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(TIMEOUT_MS);
            conn.setReadTimeout(TIMEOUT_MS);
            conn.setInstanceFollowRedirects(false);
            conn.setRequestProperty("User-Agent","BP PLAYER");
            int code=conn.getResponseCode();
            return (code>=200&&code<400)||code==401||code==403||code==404;
        }catch(Exception e){
            return false;
        }finally{
            if(conn!=null)try{conn.disconnect();}catch(Exception ignored){}
        }
    }

    public static void probeAll(Context ctx,Runnable done){
        final Context app=ctx.getApplicationContext();
        final List<Source> all=list(app);
        if(all.isEmpty()){if(done!=null)MAIN.post(done);return;}
        final AtomicInteger left=new AtomicInteger(all.size());
        for(final Source s:all){
            POOL.execute(() -> {
                boolean ok=probe(app,s);
                s.state=ok?STATE_OK:STATE_DOWN;
                s.lastChecked=System.currentTimeMillis();
                if(left.decrementAndGet()==0){
                    save(app,all);
                    if(done!=null)MAIN.post(done);
                }
            });
        }
    }
}
