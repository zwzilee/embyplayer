package com.yamada.embypocket;

import org.json.*;
import java.text.SimpleDateFormat;
import java.util.*;

/** Immutable, API-24-safe Trakt view models. */
public final class TraktModels {
    private TraktModels() {}
    public static final class Item {
        public final String key,type,title,showTitle,imdbId,episodeImdbId,firstAired,localDate,pausedAt,overview;
        public final long playbackId; public final String posterUrl; // Empty if the official response contains no usable artwork.
        public final int year,season,episode,runtime;
        public final long traktId,tmdbId,tvdbId,episodeTraktId,episodeTmdbId,episodeTvdbId;
        public final double progress;
        Item(JSONObject o) {
            playbackId=o.optLong("playbackId",0);posterUrl=o.optString("image",o.optString("posterUrl", ""));
            key=o.optString("key"); type=o.optString("type"); title=o.optString("title"); showTitle=o.optString("showTitle");
            imdbId=o.optString("imdbId"); episodeImdbId=o.optString("episodeImdbId"); firstAired=o.optString("firstAired"); localDate=o.optString("localDate");
            pausedAt=o.optString("pausedAt"); overview=o.optString("overview"); year=o.optInt("year"); season=o.optInt("season",-1); episode=o.optInt("episode",-1); runtime=o.optInt("runtime");
            traktId=o.optLong("traktId"); tmdbId=o.optLong("tmdbId"); tvdbId=o.optLong("tvdbId"); episodeTraktId=o.optLong("episodeTraktId"); episodeTmdbId=o.optLong("episodeTmdbId"); episodeTvdbId=o.optLong("episodeTvdbId"); progress=o.optDouble("progress",0);
        }
        public JSONObject toJson() {
            JSONObject o=new JSONObject();
            try {
                o.put("key",key).put("type",type).put("title",title).put("showTitle",showTitle).put("imdbId",imdbId).put("episodeImdbId",episodeImdbId).put("firstAired",firstAired).put("localDate",localDate).put("pausedAt",pausedAt).put("overview",overview);
                o.put("image",posterUrl).put("playbackId",playbackId);
                o.put("year",year).put("season",season).put("episode",episode).put("runtime",runtime).put("traktId",traktId).put("tmdbId",tmdbId).put("tvdbId",tvdbId).put("episodeTraktId",episodeTraktId).put("episodeTmdbId",episodeTmdbId).put("episodeTvdbId",episodeTvdbId).put("progress",progress);
            } catch(JSONException impossible) { throw new IllegalStateException(impossible); }
            return o;
        }
    }
    public static String localDate(String iso, TimeZone zone) {
        if(iso==null || iso.length()==0) return "";
        String[] patterns={"yyyy-MM-dd'T'HH:mm:ss.SSSXXX","yyyy-MM-dd'T'HH:mm:ssXXX"};
        for(String p:patterns) try {
            SimpleDateFormat in=new SimpleDateFormat(p,Locale.US); in.setLenient(false);
            Date d=in.parse(iso); SimpleDateFormat out=new SimpleDateFormat("yyyy-MM-dd",Locale.US); out.setTimeZone(zone); return out.format(d);
        } catch(Exception ignored) {}
        return "";
    }
    private static String artwork(JSONObject media,String... kinds) {
        JSONObject images=media==null?null:media.optJSONObject("images");
        if(images!=null)for(String kind:kinds) {
            JSONArray urls=images.optJSONArray(kind);
            for(int i=0;urls!=null && i<urls.length();i++)try {
                String raw=urls.getString(i).trim();
                java.net.URI uri=new java.net.URI(raw.startsWith("//")?"https:"+raw:raw.contains("://")?raw:"https://"+raw);
                String host=uri.getHost();
                if("https".equalsIgnoreCase(uri.getScheme()) && host!=null && host.toLowerCase(Locale.US).endsWith(".trakt.tv") && uri.getUserInfo()==null && uri.getPort()==-1 && uri.getPath().length()>1)return uri.toASCIIString();
            }catch(Exception ignored){}
        }
        return "";
    }
    static Item parse(JSONObject row,TimeZone zone) throws JSONException {
        JSONObject show=row.optJSONObject("show"),ep=row.optJSONObject("episode"),movie=row.optJSONObject("movie");
        JSONObject media=show!=null?show:movie;
        if(media==null) media=row;
        JSONObject ids=media.optJSONObject("ids"); if(ids==null) ids=new JSONObject();
        JSONObject eids=ep==null?new JSONObject():ep.optJSONObject("ids"); if(eids==null)eids=new JSONObject();
        String type=ep!=null?"episode":(movie!=null?"movie":"show");
        String aired=row.optString("first_aired", ep==null?media.optString("first_aired"):ep.optString("first_aired"));
        JSONObject o=new JSONObject().put("type",type).put("title",ep!=null?ep.optString("title"):media.optString("title"))
            .put("showTitle",show==null?"":show.optString("title")).put("year",media.optInt("year"))
            .put("season",ep==null?-1:ep.optInt("season",-1)).put("episode",ep==null?-1:ep.optInt("number",-1))
            .put("traktId",ids.optLong("trakt")).put("tmdbId",ids.optLong("tmdb")).put("tvdbId",ids.optLong("tvdb")).put("imdbId",ids.optString("imdb"))
            .put("episodeTraktId",eids.optLong("trakt")).put("episodeTmdbId",eids.optLong("tmdb")).put("episodeTvdbId",eids.optLong("tvdb")).put("episodeImdbId",eids.optString("imdb"))
            .put("firstAired",aired).put("localDate",localDate(aired,zone)).put("progress",row.optDouble("progress",0))
            .put("pausedAt",row.optString("paused_at")).put("overview",ep==null?media.optString("overview"):ep.optString("overview"))
            .put("runtime",ep==null?media.optInt("runtime"):ep.optInt("runtime"));
        String poster=artwork(media,"poster");
        if(poster.isEmpty())poster=artwork(ep,"screenshot");
        if(poster.isEmpty())poster=artwork(media,"thumb","fanart");
        o.put("posterUrl",poster).put("playbackId",row.optLong("id",0));
        o.put("key",type+":"+ids.optLong("trakt")+":"+(ep==null?"":ep.optInt("season")+":"+ep.optInt("number")));
        return new Item(o);
    }
    static List<Item> parseArray(JSONArray array, TimeZone zone) throws JSONException {
        List<Item> out=new ArrayList<>(); for(int i=0;i<array.length();i++) out.add(parse(array.getJSONObject(i),zone)); return Collections.unmodifiableList(out);
    }
    static String encode(List<Item> items) {JSONArray a=new JSONArray(); for(Item i:items)a.put(i.toJson()); return a.toString();}
    static List<Item> decode(String json) {
        List<Item> out=new ArrayList<>(); try { JSONArray a=new JSONArray(json); for(int i=0;i<a.length();i++)out.add(new Item(a.getJSONObject(i))); } catch(Exception ignored){out.clear();} return Collections.unmodifiableList(out);
    }
}
