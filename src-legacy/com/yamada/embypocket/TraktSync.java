package com.yamada.embypocket;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import org.json.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.concurrent.*;

/** Public-client Trakt browser and device OAuth. No client secret, WebView, credential logging or fake success. */
public final class TraktSync {
    public enum State { CONFIGURATION_NEEDED, DISCONNECTED, AUTHORIZING, CONNECTED, SYNCING, ERROR }
    public interface Listener {void onTraktChanged(TraktSync sync);}
    /** First delivery is the sorted month; subsequent snapshots may enrich titles without changing dates. */
    public interface CalendarCallback {void onResult(List<TraktModels.Item> items,String error);}
    public interface MutationCallback {void onResult(boolean success,String error);}
    private static TraktSync instance;
    public static synchronized TraktSync get(Context c) {if(instance==null || instance.closed)instance=new TraktSync(c.getApplicationContext());return instance;}
    public static void configure(Context c,String clientId) {get(c).setClientId(clientId);}
    private final Context context;
    private final TraktStore store;
    private final TraktBrowserAuth browser;
    private volatile boolean browserSession;
    private boolean browserWaiting;
    private final Handler main=new Handler(Looper.getMainLooper());
    private final ScheduledThreadPoolExecutor worker=new ScheduledThreadPoolExecutor(1);
    private final Set<Listener> listeners=new CopyOnWriteArraySet<>();
    private volatile State state;
    private volatile String error="",clientId="",username="",account="",access="",refreshToken="",userCode="",verificationUrl="";
    private volatile long expiresAt;
    private volatile boolean closed;
    private volatile int generation;
    // A newer month request supersedes pending optional metadata work.
    private final java.util.concurrent.atomic.AtomicLong calendarRequest=new java.util.concurrent.atomic.AtomicLong();
    private long translationRetryAfter; // worker-confined (elapsed realtime)
    private final android.util.LruCache<String,JSONObject> translations=new android.util.LruCache<>(1024);
    private volatile HttpURLConnection activeConnection;
    private int translationGeneration=-1;
    // Read one encrypted snapshot per session, not a disk lookup per episode.
    private void loadTranslations(int g)throws IOException {
        require(g);
        if(translationGeneration==g)return;
        translations.evictAll();translationGeneration=g;translationRetryAfter=0;
        try {
            JSONObject saved=new JSONObject(store.read(cacheKey("metadata:zh")));
            Iterator<String> keys=saved.keys();while(keys.hasNext()) {
                String path=keys.next();JSONObject value=saved.getJSONObject(path);
                if(value.optLong("_until")>System.currentTimeMillis())translations.put(path,value);
            }
        }catch(JSONException ignored){}
    }
    private synchronized void saveTranslations(int g)throws Exception {
        require(g);store.write(cacheKey("metadata:zh"),new JSONObject(translations.snapshot()).toString());
    }
    private final Map<String,List<TraktModels.Item>> memory=new ConcurrentHashMap<>();
    private ScheduledFuture<?> pollTask;
    private TraktSync(Context c) {
        context=c;store=new TraktStore(c);browser=new TraktBrowserAuth(store);worker.setRemoveOnCancelPolicy(true);
        // 不再内置任何 client_id：开源版由使用者自己在 trakt.tv 申请后填入。
        clientId=store.read("client_id");
        try {
            JSONObject t=new JSONObject(store.read("session"));
            if(clientId.equals(t.optString("client_id"))) {
                access=t.optString("access_token");refreshToken=t.optString("refresh_token");account=t.optString("account");username=t.optString("username");expiresAt=t.optLong("expires_at");browserSession=t.optBoolean("browser",false);
            }
        } catch(Exception ignored) {}
        state=clientId.length()==0?State.CONFIGURATION_NEEDED:(access.length()>0&&account.length()>0?State.CONNECTED:State.DISCONNECTED);
        browserWaiting=isConfigured() && browser.waiting(clientId);
        if(browserWaiting)state=State.AUTHORIZING;
        if(state==State.CONFIGURATION_NEEDED)error="请先配置自己的 Trakt Client ID";
    }
    public State state(){return state;}
    public String username(){return username;}
    public String error(){return error;}
    public String userCode(){return userCode;}
    public String verificationUrl(){return verificationUrl;}
    public boolean isConnected(){return !closed && access.length()>0 && account.length()>0;}
    public boolean isConfigured(){return clientId.length()>0;}

    /** 当前配置的 client_id（可能为空）；设置页用它回填输入框。 */
    public String clientId(){return clientId;}
    public void addListener(Listener listener){if(listener!=null&&!closed){listeners.add(listener);main.post(()->{if(listeners.contains(listener)&&!closed)listener.onTraktChanged(this);});}}
    public void removeListener(Listener listener){listeners.remove(listener);}
    private void changed(){main.post(()->{if(!closed)for(Listener l:listeners)try{l.onTraktChanged(this);}catch(RuntimeException ignored){}});}
    private boolean valid(int g){return !closed && generation==g;}
    private void require(int g) throws IOException {if(!valid(g)||Thread.currentThread().isInterrupted())throw new IOException("操作已取消");}
    private synchronized void setClientId(String id) {
        id=id==null?"":id.trim(); if(id.equals(clientId))return;
        invalidate(); store.clearAccount();memory.clear();access="";refreshToken="";account="";username="";clientId=id;
        try {store.write("client_id",id);error=id.length()==0?"请先配置自己的 Trakt Client ID":"";state=id.length()==0?State.CONFIGURATION_NEEDED:State.DISCONNECTED;}
        catch(Exception e){error="无法安全保存 Trakt 配置";state=State.ERROR;} changed();
    }
    private synchronized void invalidate(){
        browserWaiting=false;
        try {browser.clear();}catch(Exception ignored){} // in-memory gate also rejects stale callbacks
        invalidateWork();
    }
    private void invalidateWork(){generation++;if(pollTask!=null)pollTask.cancel(true);pollTask=null;HttpURLConnection c=activeConnection;if(c!=null)c.disconnect();worker.getQueue().clear();userCode="";verificationUrl="";}
    public synchronized void disconnect(){invalidate();store.clearAccount();memory.clear();access="";refreshToken="";account="";username="";expiresAt=0;error="";state=clientId.length()==0?State.CONFIGURATION_NEEDED:State.DISCONNECTED;changed();}
    public synchronized void cancelAuthorization(){if(state==State.AUTHORIZING){invalidate();state=isConnected()?State.CONNECTED:State.DISCONNECTED;error="授权已取消";changed();}}
    public synchronized void close(){if(closed)return;invalidateWork();closed=true;access="";refreshToken="";memory.clear();listeners.clear();worker.shutdownNow();}
    private synchronized void fail(int g,String message){if(!valid(g))return;error=clientId.length()==0?"请先配置自己的 Trakt Client ID":message;state=clientId.length()==0?State.CONFIGURATION_NEEDED:State.ERROR;changed();}
    private void submit(Runnable task){if(!closed)try{worker.execute(task);}catch(RejectedExecutionException ignored){}}

    /** Return the URL to open in the external browser, or null (see error()). */
    public synchronized String startBrowserAuth() {
        if(closed || !isConfigured()){fail(generation,"");return null;}
        invalidate();
        try {
            String url=browser.start(clientId);browserWaiting=true;state=State.AUTHORIZING;error="";changed();return url;
        }catch(Exception e){fail(generation,"无法安全保存 Trakt 授权请求");return null;}
    }

    /** True means a matching terminal callback was handled, not that an account is connected. */
    public synchronized boolean handleBrowserCallback(Uri uri) {
        if(closed || !browserWaiting)return false;
        final int g=generation;
        final TraktBrowserAuth.Reply reply;
        try {reply=browser.consume(uri,clientId);}catch(Exception e){browserWaiting=false;fail(g,"无法安全确认 Trakt 授权请求");return false;}
        if(reply==null)return false;
        browserWaiting=false;
        if(reply.code==null){fail(g,"Trakt 浏览器授权未获批准");return true;}
        submit(()->{try {
            JSONObject b=new JSONObject().put("grant_type","authorization_code").put("client_id",clientId)
                .put("redirect_uri",TraktBrowserAuth.REDIRECT).put("code",reply.code).put("code_verifier",reply.verifier);
            JSONObject token;
            try {token=new JSONObject(http("POST","/oauth/token",b,"",g,false));}
            catch(ApiException e){if(e.status==400||e.status==401||e.status==403){fail(g,"Trakt 未接受公开客户端兑换，请使用设备码授权");return;}throw e;}
            finishAuthorization(token,true,g);
        }catch(Exception e){fail(g,safe(e));}});
        return true;
    }

    public synchronized void authorize(Activity activity) {
        if(closed)return;
        if(clientId.length()==0){state=State.CONFIGURATION_NEEDED;error="请先配置自己的 Trakt Client ID";changed();return;}
        invalidate();final int g=generation;state=State.AUTHORIZING;error="";changed();
        // Activity argument intentionally not captured: pending authorization never retains a screen.
        submit(()->{try {
            JSONObject request=new JSONObject().put("client_id",clientId);
            JSONObject code=new JSONObject(http("POST","/oauth/device/code",request,"",g,false));require(g);
            final String device=code.getString("device_code");
            final String url=TraktAuthUrl.validate(code.getString("verification_url"));
            Uri uri=Uri.parse(url);
            final int interval=Math.max(1,code.optInt("interval",5));
            final long deadline=android.os.SystemClock.elapsedRealtime()+Math.min(3600,Math.max(1,code.optInt("expires_in",600)))*1000L;
            synchronized(this){require(g);userCode=code.getString("user_code");verificationUrl=url;changed();}
            main.post(()->{if(!valid(g))return;try {Intent intent=new Intent(Intent.ACTION_VIEW,uri).addCategory(Intent.CATEGORY_BROWSABLE).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);context.startActivity(intent);}
                catch(Exception e){fail(g,"无法打开系统浏览器，请手动访问 "+url+" 并输入设备码");}});
            schedulePoll(device,interval,deadline,g);
        }catch(Exception e){fail(g,safe(e));}});
    }
    private synchronized void schedulePoll(String device,int interval,long deadline,int g){if(valid(g))pollTask=worker.schedule(()->poll(device,interval,deadline,g),interval,TimeUnit.SECONDS);}
    private void poll(String device,int interval,long deadline,int g) {
        if(!valid(g))return;if(android.os.SystemClock.elapsedRealtime()>=deadline){fail(g,"设备码已过期，请重新授权");return;}
        try {
            JSONObject body=new JSONObject().put("code",device).put("client_id",clientId);
            JSONObject token=new JSONObject(http("POST","/oauth/device/token",body,"",g,false));require(g);
            finishAuthorization(token,false,g);
        } catch(ApiException e) {
            if(e.status==400){schedulePoll(device,interval,deadline,g);return;}
            if(e.status==429){schedulePoll(device,Math.max(interval+5,e.retryAfter),deadline,g);return;}
            fail(g,e.status==403?"用户拒绝了 Trakt 授权":e.status==404?"设备码无效，请重试":e.status==409?"设备码已使用，请重新授权":e.status==410?"设备码已过期，请重新授权":safe(e));
        } catch(Exception e){fail(g,safe(e));}
    }
    private void finishAuthorization(JSONObject token,boolean fromBrowser,int g)throws Exception {
        if(!(token.opt("access_token") instanceof String) || token.getString("access_token").trim().isEmpty()
            || !(token.opt("refresh_token") instanceof String) || token.getString("refresh_token").trim().isEmpty())throw new IOException("授权响应缺少令牌");
        String bearer=token.getString("access_token");
        JSONObject settings=new JSONObject(http("GET","/users/settings",null,bearer,g,true));
        JSONObject user=settings.getJSONObject("user");JSONObject ids=user.getJSONObject("ids");
        String who=ids.optString("uuid",ids.optString("slug",user.optString("username")));
        if(who.length()==0)throw new IOException("Trakt 未返回账号标识");
        synchronized(this){require(g);store.clearAccount();memory.clear();saveSession(token,who,user.getString("username"),fromBrowser,g);state=State.CONNECTED;error="";userCode="";verificationUrl="";changed();}
        refresh(null);
    }
    private synchronized void saveSession(JSONObject token,String who,String name,boolean fromBrowser,int g) throws Exception {
        require(g);long expiry=System.currentTimeMillis()+Math.max(0,token.optLong("expires_in",0))*1000L;
        String a=token.getString("access_token"),r=token.optString("refresh_token",refreshToken);
        JSONObject saved=new JSONObject().put("browser",fromBrowser).put("client_id",clientId).put("account",who).put("username",name).put("access_token",a).put("refresh_token",r).put("expires_at",expiry);
        store.write("session",saved.toString());browserSession=fromBrowser;account=who;username=name;access=a;refreshToken=r;expiresAt=expiry;
    }
    private void ensureToken(int g) throws Exception {
        require(g);if(!isConnected())throw new IOException("请先连接 Trakt 账号");
        if(expiresAt>System.currentTimeMillis()+60000)return;
        refreshAccess(g);
    }
    private void refreshAccess(int g) throws Exception {
        require(g);if(refreshToken.length()==0)throw new IOException("Trakt 会话已过期，请重新授权");
        try {
            // Trakt public-client compatibility: do not embed a secret. Servers requiring one return an explicit reauth error.
            JSONObject b=new JSONObject().put("refresh_token",refreshToken).put("client_id",clientId).put("grant_type","refresh_token").put("redirect_uri",browserSession?TraktBrowserAuth.REDIRECT:"urn:ietf:wg:oauth:2.0:oob");
            JSONObject t=new JSONObject(http("POST","/oauth/token",b,"",g,true));saveSession(t,account,username,browserSession,g);
        } catch(ApiException e) {
            if(e.status==400||e.status==401||e.status==403){synchronized(this){require(g);access="";refreshToken="";store.write("session","");}throw new IOException("Trakt 需要重新授权（公开客户端刷新未获支持或会话已撤销）");}throw e;
        }
    }
    private String authed(String method,String path,JSONObject body,int g) throws Exception {
        ensureToken(g);try{return http(method,path,body,access,g,true);}catch(ApiException e){if(e.status!=401)throw e;refreshAccess(g);return http(method,path,body,access,g,true);}
    }

    private String cacheKey(String kind){return "cache:"+TraktStore.scope(account)+":"+kind;}
    private synchronized List<TraktModels.Item> cached(String kind){if(!isConnected())return Collections.emptyList();String k=cacheKey(kind);List<TraktModels.Item> out=memory.get(k);if(out==null){out=TraktModels.decode(store.read(k));memory.put(k,out);}return out;}
    private synchronized void cache(String kind,List<TraktModels.Item> items,int g) throws Exception {require(g);String k=cacheKey(kind);store.write(k,TraktModels.encode(items));memory.put(k,items);}
    public List<TraktModels.Item> cachedPlayback(){return cached("playback");}
    public List<TraktModels.Item> cachedFavorites(){return cached("favorites");}
    public List<TraktModels.Item> cachedWatchlist(){return cached("watchlist");}
    private static String month(int year,int month){if(year<1900||year>2200||month<1||month>12)throw new IllegalArgumentException("月份无效");return String.format(Locale.US,"%04d-%02d",year,month);}
    private static String validMonth(String value){if(value==null||!value.matches("[0-9]{4}-[0-9]{2}"))throw new IllegalArgumentException("月份格式应为 yyyy-MM");return month(Integer.parseInt(value.substring(0,4)),Integer.parseInt(value.substring(5,7)));}
    private static String calendarKey(String m){return "calendar:"+m+":"+TimeZone.getDefault().getID();}
    public List<TraktModels.Item> cachedCalendar(int year,int month){return cachedCalendar(month(year,month));}
    public List<TraktModels.Item> cachedCalendar(String yyyyMM){return cached(calendarKey(validMonth(yyyyMM)));}
    public void refresh(Runnable completion) {
        final int g=generation;submit(()->{
            if(!valid(g))return;
            if(state==State.AUTHORIZING){if(completion!=null)main.post(()->{if(valid(g))completion.run();});return;}
            try {
                ensureToken(g);synchronized(this){require(g);state=State.SYNCING;error="";changed();}
                fetchList("playback","/sync/playback?extended=full,images",g);
                fetchList("favorites","/sync/favorites?extended=full",g);
                fetchList("watchlist","/sync/watchlist/shows?extended=full",g);
                synchronized(this){require(g);state=State.CONNECTED;error="";changed();}
            }catch(Exception e){fail(g,safe(e));}
            finally {if(completion!=null)main.post(()->{if(valid(g))completion.run();});}
        });
    }
    private long playbackVersion;
    private void fetchList(String kind,String path,int g) throws Exception {
        // Explicit pagination avoids silently truncating large libraries.
        List<TraktModels.Item> all=new ArrayList<>();
        boolean pb=kind.equals("playback"); CalendarMetadata md=pb?new CalendarMetadata(kind,g,++playbackVersion,(items,err)->changed()):null; if(pb)loadTranslations(g);
        for(int page=1;page<=100;page++) {
            JSONArray rows=new JSONArray(authed("GET",path+"&limit=100&page="+page,null,g));
            for(int j=0;j<rows.length();j++){JSONObject row=rows.getJSONObject(j);TraktModels.Item i=TraktModels.parse(row,TimeZone.getDefault());all.add(pb?md.prepare(i,row):i);}if(rows.length()<100){cache(kind,Collections.unmodifiableList(all),g);if(pb&&!md.paths.isEmpty())md.start(all);return;}
        }
        throw new IOException("Trakt 列表超过同步上限，未覆盖现有缓存");
    }
    public void calendar(int year,int month,CalendarCallback cb){calendar(month(year,month),cb);}
    public void calendar(String yyyyMM,CalendarCallback cb) {
        final String m=validMonth(yyyyMM);final TimeZone zone=TimeZone.getDefault();final String key="calendar:"+m+":"+zone.getID();final int g=generation;
        final long request=calendarRequest.incrementAndGet();
        submit(()->{List<TraktModels.Item> result=Collections.emptyList();String message=null;
            CalendarMetadata metadata=new CalendarMetadata(key,g,request,cb);
            if(state==State.AUTHORIZING){if(cb!=null)main.post(()->{if(valid(g))cb.onResult(cached(key),"请先完成 Trakt 授权");});return;}
            try {
                Calendar c=Calendar.getInstance(TimeZone.getTimeZone("UTC"),Locale.US);c.clear();c.set(Integer.parseInt(m.substring(0,4)),Integer.parseInt(m.substring(5))-1,1);
                int length=c.getActualMaximum(Calendar.DAY_OF_MONTH)+2;c.add(Calendar.DATE,-1);
                SimpleDateFormat f=new SimpleDateFormat("yyyy-MM-dd",Locale.US);f.setTimeZone(TimeZone.getTimeZone("UTC"));
                // Trakt calendar max span is 33 days; one UTC day padding on both sides covers local offsets.
                JSONArray rows=new JSONArray(authed("GET","/calendars/my/shows/"+f.format(c.getTime())+"/"+length+"?extended=full,images",null,g));
                loadTranslations(g);
                List<TraktModels.Item> out=new ArrayList<>();
                for(int n=0;n<rows.length();n++) {
                    JSONObject row=rows.getJSONObject(n);
                    TraktModels.Item item=TraktModels.parse(row,zone);
                    if(item.localDate.startsWith(m+"-"))out.add(metadata.prepare(item,row));
                }
                Collections.sort(out,(a,b)->{int n=a.localDate.compareTo(b.localDate);return n==0?a.firstAired.compareTo(b.firstAired):n;});
                result=Collections.unmodifiableList(out);cache(key,result,g);changed();
            }catch(Exception e){message=safe(e);fail(g,message);result=cached(key);}
            final List<TraktModels.Item> items=result;final String err=message;
            if(cb!=null)main.post(()->{if(valid(g))cb.onResult(items,err);});
            if(err==null && !metadata.paths.isEmpty())metadata.start(items);
        });
    }

    private static boolean mayHaveChinese(JSONObject obj) {
        if(obj==null)return false;
        JSONArray langs=obj.optJSONArray("available_translations");
        if(langs==null)return true; // Embedded summaries sometimes omit this list.
        for(int i=0;i<langs.length();i++)if("zh".equalsIgnoreCase(langs.optString(i)))return true;
        return false;
    }
    private static String showPath(TraktModels.Item i){return ("movie".equals(i.type)?"/movies/":"/shows/")+i.traktId;}
    private static String episodePath(TraktModels.Item i){return showPath(i)+"/seasons/"+i.season+"/episodes/"+i.episode;}
    private static JSONObject chinese(JSONArray rows) {
        JSONObject best=new JSONObject();int score=-1;
        for(int i=0;i<rows.length();i++) {
            JSONObject r=rows.optJSONObject(i);
            if(r==null || !"zh".equalsIgnoreCase(r.optString("language")))continue;
            boolean title=!r.isNull("title")&&!r.optString("title").trim().isEmpty();
            if(!title && (r.isNull("overview")||r.optString("overview").trim().isEmpty()))continue;
            int rank=(title?2:0)+("cn".equalsIgnoreCase(r.optString("country"))?1:0);
            if(rank>score){best=r;score=rank;}
        }
        return best;
    }
    private static void overlay(JSONObject dst,String key,JSONObject src,String field)throws JSONException {
        if(src!=null && !src.isNull(field) && !src.optString(field).trim().isEmpty())dst.put(key,src.getString(field));
    }
    // Deliver dates immediately; fetch one unique official translation route per worker turn.
    // Pending user operations can run between turns. No bearer is sent to public metadata routes.
    private final class CalendarMetadata {
        final String key; final int g; final long request; final CalendarCallback cb;
        final Set<String> paths=new LinkedHashSet<>();
        final Map<String,JSONObject> values=new HashMap<>();
        Iterator<String> pending; List<TraktModels.Item> base; int dirty,fetched;
        CalendarMetadata(String key,int g,long request,CalendarCallback cb){this.key=key;this.g=g;this.request=request;this.cb=cb;}
        boolean current(){return valid(g)&&request==(key.equals("playback")?playbackVersion:calendarRequest.get());}
        void consider(String path,JSONObject obj) {
            JSONObject hit=translations.get(path);
            if(hit!=null && hit.optLong("_until")>System.currentTimeMillis())values.put(path,hit);
            else if(mayHaveChinese(obj))paths.add(path);
        }
        TraktModels.Item prepare(TraktModels.Item i,JSONObject row)throws JSONException {
            if(i.traktId<=0)return i;
            consider(showPath(i),row.optJSONObject("movie".equals(i.type)?"movie":"show"));
            if(i.season>=0 && i.episode>=0)consider(episodePath(i),row.optJSONObject("episode"));
            return apply(i);
        }
        TraktModels.Item apply(TraktModels.Item i)throws JSONException {
            JSONObject show=values.get(showPath(i)),ep=values.get(episodePath(i));
            if(show==null && ep==null)return i;
            JSONObject json=i.toJson();overlay(json,"movie".equals(i.type)?"title":"showTitle",show,"title");
            overlay(json,"title",ep,"title");overlay(json,"overview",ep,"overview");return new TraktModels.Item(json);
        }
        void start(List<TraktModels.Item> items){base=items;pending=paths.iterator();submit(this::next);}
        void publish()throws Exception {
            if(dirty==0 || !current())return;
            List<TraktModels.Item> out=new ArrayList<>(base.size());for(TraktModels.Item i:base)out.add(apply(i));
            List<TraktModels.Item> snapshot=Collections.unmodifiableList(out);cache(key,snapshot,g);dirty=0;
            if(cb!=null)main.post(()->{if(current())cb.onResult(snapshot,null);});
        }
        void next(){
            if(!current() || android.os.SystemClock.elapsedRealtime()<translationRetryAfter)return;
            try {
                String path=pending.next();JSONObject value;
                try {value=chinese(new JSONArray(http("GET",path+"/translations?language=zh",null,"",g,false)));}
                catch(ApiException e){if(e.status==404)value=new JSONObject();else throw e;}
                if(!current())return;
                boolean found=value.length()>0;
                value.put("_until",System.currentTimeMillis()+(found?7L:1L)*86400000L);
                translations.put(path,value);values.put(path,value);if(found)dirty++;
                if(dirty>=4 || !pending.hasNext())publish();
                if(!pending.hasNext() || ++fetched%32==0)saveTranslations(g);
                if(pending.hasNext())submit(this::next);
            }catch(Exception e){
                if(e instanceof ApiException && ((ApiException)e).status==429)
                    translationRetryAfter=android.os.SystemClock.elapsedRealtime()+((ApiException)e).retryAfter*1000L;
                try{publish();}catch(Exception ignored){} // Optional metadata never invalidates the calendar.
            }
        }
    }
    void removePlayback(long id,MutationCallback cb){final int g=generation;submit(()->{try{if(id<=0)throw new IOException("请刷新观看进度后重试");authed("DELETE","/sync/playback/"+id,null,g);++playbackVersion;List<TraktModels.Item> remaining=new ArrayList<>();for(TraktModels.Item i:cachedPlayback())if(i.playbackId!=id)remaining.add(i);cache("playback",Collections.unmodifiableList(remaining),g);changed();main.post(()->{if(valid(g))cb.onResult(true,"");});}catch(Exception ex){main.post(()->{if(valid(g))cb.onResult(false,safe(ex));});}});}
    public void addWatchlist(TraktModels.Item item,MutationCallback cb){mutate(item,false,cb);}
    public void addFavorite(TraktModels.Item item,MutationCallback cb){mutate(item,true,cb);}
    private void mutate(TraktModels.Item item,boolean favorite,MutationCallback cb) {
        final int g=generation;submit(()->{boolean ok=false;String message=null;
            try {
                if(item==null)throw new IOException("缺少媒体信息");
                if(favorite&&"episode".equals(item.type))throw new IOException("Trakt 喜爱列表仅支持电影或剧集，请选择整部剧集");
                JSONObject ids=new JSONObject();boolean episode="episode".equals(item.type);
                long tid=episode?item.episodeTraktId:item.traktId,tmdb=episode?item.episodeTmdbId:item.tmdbId,tvdb=episode?item.episodeTvdbId:item.tvdbId;
                String imdb=episode?item.episodeImdbId:item.imdbId;
                if(tid>0)ids.put("trakt",tid);if(tmdb>0)ids.put("tmdb",tmdb);if(tvdb>0)ids.put("tvdb",tvdb);if(!imdb.isEmpty())ids.put("imdb",imdb);
                if(ids.length()==0)throw new IOException("缺少 Trakt/TMDB/TVDB/IMDb 标识，不能添加");
                String kind=episode?"episodes":("movie".equals(item.type)?"movies":"shows");
                JSONObject payload=new JSONObject().put(kind,new JSONArray().put(new JSONObject().put("ids",ids)));
                JSONObject response=new JSONObject(authed("POST",favorite?"/sync/favorites":"/sync/watchlist",payload,g));
                JSONObject missing=response.optJSONObject("not_found");if(missing!=null){Iterator<String> keys=missing.keys();while(keys.hasNext()){JSONArray a=missing.optJSONArray(keys.next());if(a!=null&&a.length()>0)throw new IOException("Trakt 无法匹配该媒体");}}
                JSONObject added=response.optJSONObject("added"),existing=response.optJSONObject("existing");
                if((added==null?0:added.optInt(kind))+(existing==null?0:existing.optInt(kind))<1)throw new IOException("Trakt 未确认添加结果");
                ok=true;
                try {fetchList(favorite?"favorites":"watchlist",favorite?"/sync/favorites?extended=full":"/sync/watchlist/shows?extended=full",g);}catch(Exception cacheError){message="已保存至 Trakt，但列表更新失败，请刷新";}
                changed();
            }catch(Exception e){message=safe(e);}
            final boolean success=ok;final String err=message;if(cb!=null)main.post(()->{if(valid(g))cb.onResult(success,err);});
        });
    }

    private static final class ApiException extends IOException {
        final int status,retryAfter;
        ApiException(int status,int retryAfter){super("HTTP "+status);this.status=status;this.retryAfter=retryAfter;}
    }
    private static String read(InputStream input,int limit) throws IOException {
        if(input==null)return "";ByteArrayOutputStream out=new ByteArrayOutputStream();byte[] buffer=new byte[4096];int n;
        while((n=input.read(buffer))!=-1){if(out.size()+n>limit)throw new IOException("Trakt 响应过大");out.write(buffer,0,n);}return new String(out.toByteArray(),StandardCharsets.UTF_8);
    }
    private static int retryAfter(String header) {
        if(header==null)return 5;
        try {return Math.max(1,Integer.parseInt(header));}catch(NumberFormatException ignored){}
        try {SimpleDateFormat f=new SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz",Locale.US);return (int)Math.min(Integer.MAX_VALUE,Math.max(1,(f.parse(header).getTime()-System.currentTimeMillis()+999)/1000));}catch(Exception ignored){return 5;}
    }
    private String http(String method,String path,JSONObject body,String bearer,int g,boolean retry) throws Exception {
        for(int attempt=0;;attempt++) {
            require(g);HttpURLConnection conn=(HttpURLConnection)new URL("https://api.trakt.tv"+path).openConnection();activeConnection=conn;
            try {
                conn.setConnectTimeout(15000);conn.setReadTimeout(20000);conn.setInstanceFollowRedirects(false);conn.setRequestMethod(method);
                conn.setRequestProperty("Content-Type","application/json");conn.setRequestProperty("Accept","application/json");
                conn.setRequestProperty("trakt-api-key",clientId);conn.setRequestProperty("trakt-api-version","2");conn.setRequestProperty("User-Agent","BPPLAYER/2.34.1 (Android; Trakt public client)");
                if(bearer.length()>0)conn.setRequestProperty("Authorization","Bearer "+bearer);
                if(body!=null){byte[] data=body.toString().getBytes(StandardCharsets.UTF_8);conn.setDoOutput(true);conn.setFixedLengthStreamingMode(data.length);try(OutputStream out=conn.getOutputStream()){out.write(data);}}
                int status=conn.getResponseCode();require(g);
                if(status>=200&&status<300){try(InputStream in=conn.getInputStream()){return read(in,8*1024*1024);}}
                int wait=retryAfter(conn.getHeaderField("Retry-After"));
                if(status==429&&retry&&attempt<2&&wait<=60){conn.disconnect();activeConnection=null;for(int second=0;second<wait;second++){require(g);Thread.sleep(1000);}continue;}
                // Error payloads may contain credentials or arbitrary text: never log or propagate them.
                throw new ApiException(status,wait);
            } finally {conn.disconnect();if(activeConnection==conn)activeConnection=null;}
        }
    }
    private static String safe(Exception e) {
        if(e instanceof ApiException) {
            int status=((ApiException)e).status;
            if(status==429)return "Trakt 请求频率受限，请稍后刷新";
            if(status==401)return "Trakt 会话已失效，请重新授权";
            if(status==403)return "Trakt 拒绝访问，请检查客户端配置和账号权限";
            if(status>=500)return "Trakt 服务暂不可用，请稍后重试";
            return "Trakt 请求失败（HTTP "+status+"）";
        }
        if(e instanceof java.net.SocketTimeoutException)return "连接 Trakt 超时，请重试";
        if(e instanceof java.net.UnknownHostException)return "无法连接 Trakt，请检查网络";
        if(e instanceof InterruptedException)return "操作已取消";
        if(e instanceof JSONException)return "Trakt 返回的数据格式无效";
        // Only explicitly authored Chinese IOException messages can reach UI.
        if(e instanceof IOException && e.getMessage()!=null && e.getMessage().matches("[\\p{IsHan}].*"))return e.getMessage();
        return "Trakt 操作失败，请检查网络或重新授权";
    }
}
