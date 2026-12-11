package com.yamada.embypocket;

import org.json.JSONObject;
import org.json.JSONArray;

/** Pure model for server-owned resume records (not a local watch-history substitute). */
final class ResumeData {
    private ResumeData() {}
    static boolean valid(JSONObject response) {
        if(response==null) return false;
        int status=response.has("status")?response.optInt("status",0):response.optInt("code",0);
        JSONObject body=response.optJSONObject("json");
        return status>=200&&status<300&&body!=null&&body.optJSONArray("Items")!=null;
    }
    static JSONObject choose(JSONObject fresh,JSONObject cached) {
        return valid(fresh)?fresh:valid(cached)?cached:null;
    }
    static String accountKey(Server s) {
        return s.id+"|"+s.userId+"|"+EmbyApi.base(s);
    }
    static long ticks(JSONObject item) {
        JSONObject data=item.optJSONObject("UserData");
        return data==null?0:Math.max(0,data.optLong("PlaybackPositionTicks",0));
    }
    static String title(JSONObject item) {
        String series=item.optString("SeriesName","");
        return series.isEmpty()?item.optString("Name",""):series;
    }
    static String subtitle(JSONObject item) {
        if("Episode".equals(item.optString("Type",""))) {
            return "S"+item.optInt("ParentIndexNumber",1)+"E"+item.optInt("IndexNumber",0)
                    +" · "+item.optString("Name","");
        }
        long total=item.optLong("RunTimeTicks",0),pos=ticks(item);
        return total>0?"剩余 "+Math.max(0,(total-pos)/600000000L)+" 分钟":"继续播放";
    }
    static float fraction(JSONObject item) {
        long total=item.optLong("RunTimeTicks",0);
        return total<=0?0:Math.max(0,Math.min(1,(float)((double)ticks(item)/total)));
    }
    static final class ImageRef {
        final String id,type,tag;
        ImageRef(String id,String type,String tag) {this.id=id;this.type=type;this.tag=tag;}
    }
    static ImageRef image(JSONObject item) {
        String id=item.optString("Id","");
        JSONObject tags=item.optJSONObject("ImageTags");
        String thumb=tags==null?"":tags.optString("Thumb","");
        if(!thumb.isEmpty()) return new ImageRef(id,"Thumb",thumb);
        JSONArray backs=item.optJSONArray("BackdropImageTags");
        if(backs!=null&&backs.length()>0) return new ImageRef(id,"Backdrop",backs.optString(0,""));
        JSONArray parentBacks=item.optJSONArray("ParentBackdropImageTags");
        if(parentBacks!=null&&parentBacks.length()>0) return new ImageRef(
                item.optString("ParentBackdropItemId",item.optString("SeriesId",id)),"Backdrop",parentBacks.optString(0,""));
        String parentThumb=item.optString("ParentThumbImageTag","");
        if(!parentThumb.isEmpty()) return new ImageRef(item.optString("ParentThumbItemId",id),"Thumb",parentThumb);
        String seriesTag=item.optString("SeriesPrimaryImageTag","");
        if(!seriesTag.isEmpty()) return new ImageRef(item.optString("SeriesId",id),"Primary",seriesTag);
        return new ImageRef(id,"Primary",tags==null?item.optString("PrimaryImageTag",""):tags.optString("Primary",item.optString("PrimaryImageTag","")));
    }
}
