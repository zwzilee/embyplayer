package com.yamada.embypocket;

/** One source of truth for "last play + accepted report" per server. */
final class ServerStamp {
    private ServerStamp(){}
    /** Called only after the server accepted the playback report (HTTP 2xx). */
    static void confirmPlayback(String serverId){
        if(serverId==null||serverId.isEmpty())return;
        try{
            Store store=PocketApp.store();
            Server live=store==null?null:store.server(serverId);
            if(live==null)return;
            long now=System.currentTimeMillis();
            if(now-live.lastPlayedAt<30_000L)return;
            live.lastPlayedAt=now;
            store.putServer(live);
        }catch(RuntimeException ignored){}
    }
    /** The later of a confirmed report and a keep-alive success drives the cycle. */
    static long lastConfirmed(Server s){
        return s==null?0:Math.max(s.lastPlayedAt,0);
    }
}
