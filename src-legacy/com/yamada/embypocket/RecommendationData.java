package com.yamada.embypocket;

import org.json.*;
import java.util.*;

/** Displays the Emby server's ordered Suggestions response. Never builds a local featured playlist. */
final class RecommendationData {
    static final int VERSION=4;
    static final int LIMIT=5;
    static final String SOURCE="emby-user-suggestions";
    static String artTag(JSONObject item,String type) {
        if(type.equals("Backdrop")) {
            JSONArray backs=item.optJSONArray("BackdropImageTags");
            if(backs!=null&&backs.length()>0) return backs.optString(0,"");
        }
        JSONObject tags=item.optJSONObject("ImageTags");
        return tags==null?"":tags.optString(type,"");
    }
    static List<JSONObject> select(JSONObject response,int count) {
        List<JSONObject> result=new ArrayList<>();
        if(response==null||response.optInt("recommendationVersion",0)!=VERSION
                ||!SOURCE.equals(response.optString("recommendationSource",""))||!ResumeData.valid(response)) return result;
        JSONArray items=response.optJSONObject("json").optJSONArray("Items");
        if(items==null) return result;
        Set<String> seen=new HashSet<>();
        for(int i=0;i<items.length()&&result.size()<Math.min(LIMIT,count);i++) {
            JSONObject item=items.optJSONObject(i);
            if(item==null||!playableType(item.optString("Type",""))) continue;
            // Preserve server order. Invalid/duplicate IDs may be dropped but never filled with local picks.
            if(!item.optString("Id","").isEmpty()&&seen.add(item.optString("Id"))) result.add(item);
        }
        return result;
    }

    /**
     * Suggestions can answer with Studios, Genres, Tags or BoxSets when a server
     * ignores the type filter. Those have no backdrop and no play button, so a
     * carousel built on them shows a wall of company names. Only real titles pass.
     */
    static boolean playableType(String type) {
        return "Movie".equals(type)||"Series".equals(type)||"Episode".equals(type)
                ||"Video".equals(type)||"MusicVideo".equals(type);
    }
    static String query() {
        // Suggestions on this server kind ignores IncludeItemTypes and answers with
        // Studios/Genres/Tags instead of titles, which is what put production company
        // names in the carousel. Only Type is honoured, so send both spellings and
        // filter the response again in select().
        return "Type=Movie,Series&IncludeItemTypes=Movie,Series&Recursive=true&Limit="+LIMIT
                +"&Fields=Overview,Genres,CommunityRating,ProductionYear,RunTimeTicks,UserData"
                +"&ImageTypeLimit=1&EnableImageTypes=Primary,Backdrop,Thumb,Logo";
    }
    static JSONObject fetch(Server server,JSONObject ignoredViews) {
        // Suggestions has no stable ordering: the same query answers with different
        // titles every call. Holding the answer for a while keeps the carousel from
        // reshuffling (and re-decoding every backdrop) on each home refresh.
        final String key=(server.id==null?"":server.id)+"|"+(server.userId==null?"":server.userId);
        if(held!=null&&key.equals(heldKey)&&System.currentTimeMillis()-heldAt<TTL_MS) return held;
        JSONObject result=EmbyApi.raw(server,"GET","Users/"+EmbyApi.enc(server.userId)+"/Suggestions",query(),null,20);
        try {
            result.put("recommendationVersion",VERSION);
            result.put("recommendationSource",SOURCE);
            if(ResumeData.valid(result)&&!select(result,LIMIT).isEmpty()) {
                held=result; heldKey=key; heldAt=System.currentTimeMillis();
            }
        } catch(Exception ignored) {}
        return result;
    }

    private static final long TTL_MS=20L*60L*1000L;
    private static String heldKey;
    private static long heldAt;
    private static JSONObject held;
}
