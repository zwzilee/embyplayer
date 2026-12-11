package com.yamada.embypocket;

import android.os.Handler;
import android.os.Looper;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONObject;

/** Startup authentication, bounded parallel workers and UI-thread-only Store writes. */
final class ServerConnections {
    static final int UNKNOWN=0,CHECKING=1,READY=2,FAILED=3;
    interface Listener {void changed(String id,int state);}
    private final Store store;
    private final Listener listener;
    private final Handler main=new Handler(Looper.getMainLooper());
    private final Map<String,Integer> states=new ConcurrentHashMap<>();
    private final Map<String,Integer> generations=new ConcurrentHashMap<>();
    private final ExecutorService workers=Executors.newFixedThreadPool(3,r->{Thread t=new Thread(r,"server-login");t.setDaemon(true);return t;});
    private volatile boolean closed;
    ServerConnections(Store store,Listener listener){this.store=store;this.listener=listener;}
    int state(String id){Integer s=id==null?null:states.get(id);return s==null?UNKNOWN:s;}
    boolean failed(String id){return state(id)==FAILED;}
    void startAll(){for(Server s:store.servers())authenticate(s,false);}
    /** Only accounts whose token is missing, old, or previously failed get a fresh login. */
    void refreshStale(){for(Server s:store.servers()){
        if(state(s.id)==READY)continue;
        if(state(s.id)==FAILED&&System.currentTimeMillis()-lastFailure(s.id)<5*60_000L)continue;
        authenticate(s,false);
    }}
    private final Map<String,Long> failures=new ConcurrentHashMap<>();
    private long lastFailure(String id){Long v=failures.get(id);return v==null?0:v;}
    private void noteFailure(String id){failures.put(id,System.currentTimeMillis());}
    /** Explicit "log in again": the only path that is allowed to ask the server for a new token. */
    void retry(String id){Server s=store.server(id);if(s!=null&&state(id)!=CHECKING)authenticate(s,true);}
    void forget(String id){
        Integer generation=generations.get(id);generations.put(id,generation==null?1:generation+1);
        states.remove(id);
    }
    void manualSuccess(String id){Integer g=generations.get(id);generations.put(id,g==null?1:g+1);states.put(id,READY);listener.changed(id,READY);}
    /** Re-using a live token avoids a fresh AuthenticateByName (and a login alert) on every resume. */
    private static final long TOKEN_FRESH_MS = 6L * 3600_000L;

    private void authenticate(Server original){ authenticate(original, false); }

    /**
     * @param force true only for a user-initiated re-login. Otherwise a stored token is used as
     *        is: Emby never expires tokens, and every AuthenticateByName sends the owner a
     *        "new login" alert, so re-authenticating on each resume is both pointless and noisy.
     */
    private void authenticate(Server original, boolean force){
        if(closed||original.id==null||original.id.isEmpty())return;
        if(!force&&original.token!=null&&!original.token.isEmpty()
                &&original.userId!=null&&!original.userId.isEmpty()){
            // Trust the token the reference way: no AuthenticateByName, no login alert.
            // We still probe Items/Counts in the background so the card shows 电影/剧集 numbers
            // and a dead server turns red instead of sitting on "—" forever.
            states.put(original.id,READY);
            main.post(()->listener.changed(original.id,READY));
            final String trustId=original.id;
            final Server probe=Server.fromJson(original.toJson());
            workers.execute(()->{
                boolean alive=ServerDiscovery.probeCounts(probe);
                main.post(()->{
                    if(closed)return;
                    Server live=store.server(trustId);
                    if(live==null)return;
                    if(alive){
                        live.movieCount=probe.movieCount;
                        live.seriesCount=probe.seriesCount;
                        store.putServer(live);
                        states.put(trustId,READY);
                        listener.changed(trustId,READY);
                    }else{
                        // Token kept but the server does not answer: show it as failed (red).
                        states.put(trustId,FAILED);
                        listener.changed(trustId,FAILED);
                    }
                });
            });
            return;
        }
        if(original.token!=null&&!original.token.isEmpty()&&original.userId!=null&&!original.userId.isEmpty()){
            Integer knownBox=states.get(original.id);
            int known=knownBox==null?UNKNOWN:knownBox;
            if(known==READY)return;
            boolean fresh=System.currentTimeMillis()-(original.tokenAt>0?original.tokenAt:0)<TOKEN_FRESH_MS;
            // Compare ints, never the boxed values: `known != FAILED` unboxes a null map entry
            // and crashed the app on launch.
            if(fresh&&known!=FAILED&&known!=CHECKING){
                states.put(original.id,READY);
                main.post(()->listener.changed(original.id,READY));
                return;
            }
        }
        final String id=original.id;
        final Server attempt=Server.fromJson(original.toJson());
        final String fingerprint=identity(original);
        Integer previous=generations.get(id);final int generation=previous==null?1:previous+1;generations.put(id,generation);
        states.put(id,CHECKING);listener.changed(id,CHECKING);
        workers.execute(()->{
            JSONObject result=authenticateSnapshot(attempt);boolean ok=result!=null&&result.optBoolean("ok",false);
            if(ok){
                ServerDiscovery.refreshCounts(attempt);
            }
            main.post(()->{
                if(closed||!Integer.valueOf(generation).equals(generations.get(id)))return;
                Server current=store.server(id);
                if(current==null)return;
                if(!fingerprint.equals(identity(current))){states.remove(id);return;}
                if(ok){failures.remove(id);String oldToken=current.token;current.token=attempt.token;current.userId=attempt.userId;current.serverId=attempt.serverId;current.isAdmin=attempt.isAdmin;
                    if(oldToken==null?current.token!=null:!oldToken.equals(current.token)||current.tokenAt<=0)
                        current.tokenAt=System.currentTimeMillis();
                    current.activeLineId=attempt.activeLineId;current.lines=attempt.lines;
                    current.movieCount=attempt.movieCount;current.seriesCount=attempt.seriesCount;
                    store.putServer(current);states.put(id,READY);
                }else {states.put(id,FAILED);noteFailure(id);}
                listener.changed(id,ok?READY:FAILED);
            });
        });
    }
    /** Usable stored password -> login. Legacy token-only records -> authenticated /Users/Me. */
    static JSONObject authenticateSnapshot(Server server){
        return authenticateSnapshot(server,ServerDiscovery.NETWORK);
    }
    /** Failover is startup/retry only, never a global interceptor for playback/API traffic. */
    static JSONObject authenticateSnapshot(Server server,ServerDiscovery.Transport transport){
        JSONObject result=authenticateOnce(server,transport);
        if(server==null||!server.autoFailover||!ServerDiscovery.networkFailure(result))return result;
        if(server.serverId==null||server.serverId.isEmpty())return result;
        // Only user-configured SAME-ORIGIN routes are eligible. Discovery never grants new trust.
        int tried=0;
        List<String> ids=new ArrayList<>();ids.add("");
        for(Server.Line line:server.lines)if(line.id!=null&&!line.id.isEmpty())ids.add(line.id);
        for(String id:ids){
            if(id.equals(server.activeLineId))continue;
            Server candidate=Server.fromJson(server.toJson());candidate.activeLineId=id;
            if(!ServerAddress.sameOrigin(server.root(),candidate.root())||candidate.root().equals(server.root()))continue;
            if(++tried>3)break;
            if(!ServerDiscovery.verify(candidate,server.serverId,transport))continue;
            JSONObject next=authenticateOnce(candidate,transport);
            if(next.optBoolean("ok",false)){
                server.activeLineId=id;server.token=candidate.token;server.userId=candidate.userId;
                server.serverId=candidate.serverId;server.isAdmin=candidate.isAdmin;return next;
            }
            if(!ServerDiscovery.networkFailure(next))return next;
        }
        return result;
    }
    private static JSONObject authenticateOnce(Server server,ServerDiscovery.Transport transport){
        try{
            if(server==null)return new JSONObject().put("ok",false);
            JSONObject response;
            boolean hasPw=server.passwordStored||(server.password!=null&&!server.password.isEmpty());
            if(hasPw){
                // An account may legitimately have an empty password; sending Pw="" is the only
                // way to obtain a token for it, so never skip this branch just because it is blank.
                String pw=server.password==null?"":server.password;
                JSONObject body=new JSONObject().put("Username",server.username).put("Pw",pw);
                response=transport.request(server,"POST","Users/AuthenticateByName",null,body.toString(),true);
                JSONObject json=response.optJSONObject("json");
                String token=json==null?"":json.optString("AccessToken","");JSONObject user=json==null?null:json.optJSONObject("User");
                if(!response.optBoolean("ok"))return response;
                if(token.isEmpty()||user==null||user.optString("Id","").isEmpty())return new JSONObject().put("ok",false);
                String returnedId=json.optString("ServerId","");
                if(!server.serverId.isEmpty()&&!returnedId.isEmpty()&&!server.serverId.equals(returnedId))return new JSONObject().put("ok",false).put("error","server_identity_mismatch");
                server.token=token;server.userId=user.optString("Id");server.serverId=json.optString("ServerId",server.serverId);
                JSONObject policy=user.optJSONObject("Policy");if(policy!=null)server.isAdmin=policy.optBoolean("IsAdministrator",false);
            }else{
                if(server.token==null||server.token.isEmpty())return new JSONObject().put("ok",false);
                // /Users/Me 500s on some Emby builds ("Guid should contain 32 digits with 4 dashes"),
                // so validate against the concrete user record first and only then fall back.
                JSONObject user=null;
                if(server.userId!=null&&!server.userId.isEmpty()){
                    response=transport.request(server,"GET","Users/"+java.net.URLEncoder.encode(server.userId,"UTF-8"),null,null,true);
                    if(!response.optBoolean("ok")&&(ServerDiscovery.networkFailure(response)||response.optInt("status")==401||response.optInt("status")==403))return response;
                    JSONObject u=response.optJSONObject("json");
                    if(response.optBoolean("ok")&&u!=null&&!u.optString("Id","").isEmpty())user=u;
                }
                if(user==null){
                    response=transport.request(server,"GET","Users/Me",null,null,true);
                    if(!response.optBoolean("ok"))return response;
                    JSONObject u=response.optJSONObject("json");
                    if(response.optBoolean("ok")&&u!=null&&!u.optString("Id","").isEmpty())user=u;
                }
                if(user==null)return new JSONObject().put("ok",false);
                server.userId=user.optString("Id");
            }
            return new JSONObject().put("ok",true);
        }catch(Exception ignored){return new JSONObject();}
    }
    static String identity(Server s){
        if(s==null)return "";
        StringBuilder routes=new StringBuilder();
        for(Server.Line l:s.lines)routes.append('|').append(l.id).append('|').append(l.url).append('|').append(l.path).append('|').append(l.reverseProxy);
        return Util.md5(String.valueOf(s.url)+"|"+s.path+"|"+s.activeLineId+"|"+s.username+"|"+s.password+"|"+s.passwordStored+"|"+s.token+"|"+s.userId+"|"+s.serverId+"|"+s.autoFailover+routes);
    }
    static Theme failureTheme(Theme base){
        Theme red=base.copy();red.glass=true;red.glassTint=0x59E74659;
        red.surface=0xC06F182B;red.accent=0xFFFF8792;
        return red;
    }
    void close(){closed=true;workers.shutdownNow();main.removeCallbacksAndMessages(null);}
}
