package com.yamada.embypocket;

import org.json.JSONObject;

/** Server-list labels never use connection URLs or account names as fallbacks. */
final class ServerLabels {
    private ServerLabels() {}
    static String trim(String value){return value==null?"":value.trim();}
    static String displayName(Server server){
        String name=server==null?"":trim(server.name);
        if(name.isEmpty()||name.matches("(?i)^https?://.*"))return "Emby 服务器";
        return name;
    }
    static String choose(String remark,JSONObject info){
        String manual=trim(remark);
        if(!manual.isEmpty())return manual;
        JSONObject body=info!=null&&info.optBoolean("ok",false)?info.optJSONObject("json"):null;
        Object value=body==null?null:body.opt("ServerName");
        String remote=value instanceof String?trim((String)value):"";
        return remote.isEmpty()?"Emby 服务器":remote;
    }
    /** Called only on the existing login worker, never on the main/UI thread. */
    static String resolve(Server server,String remark){
        if(!trim(remark).isEmpty())return trim(remark);
        JSONObject info=EmbyApi.raw(server,"GET","System/Info/Public",null,null,8);
        return choose("",info);
    }
}
