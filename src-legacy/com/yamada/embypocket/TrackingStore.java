package com.yamada.embypocket;

import android.content.Context;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.*;
import java.util.*;

/** Device-local follows, independent of both Emby favorites and Trakt mutations. */
public final class TrackingStore {
    private static final Object LOCK = new Object();
    private final File file;
    public TrackingStore(Context context) { file = new File(context.getApplicationContext().getFilesDir(), "watch-follows.json"); }
    private JSONArray read() {
        try (FileInputStream in = new FileInputStream(file); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] b = new byte[4096]; int n; while ((n=in.read(b))!=-1) out.write(b,0,n);
            return new JSONArray(out.toString("UTF-8"));
        } catch (Exception e) { return new JSONArray(); }
    }
    private void write(JSONArray a) {
        File tmp = new File(file.getPath()+".tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(a.toString().getBytes("UTF-8")); out.flush(); out.getFD().sync();
        } catch (Exception e) { throw new IllegalStateException("无法保存追更",e); }
        if (!tmp.renameTo(file)) throw new IllegalStateException("无法保存追更");
    }
    public static String key(String sid, JSONObject item) {
        String stored=item.optString("_tracking_key", ""); if(!stored.isEmpty()) return stored;
        boolean episode="Episode".equalsIgnoreCase(item.optString("Type"));
        JSONObject ids=episode?item.optJSONObject("SeriesProviderIds"):item.optJSONObject("ProviderIds");
        if(ids!=null) for(String provider:new String[]{"tmdb","tvdb","imdb","trakt"}) {
            Iterator<String> keys=ids.keys(); while(keys.hasNext()) { String k=keys.next(); String value=ids.optString(k,"");
                if(provider.equalsIgnoreCase(k)&&!value.isEmpty()&&!"0".equals(value))
                    return (episode||"Series".equalsIgnoreCase(item.optString("Type"))?"show":"movie")+":"+provider+":"+value.toLowerCase(Locale.US);
            }
        }
        String id=episode?item.optString("SeriesId",item.optString("Id")):item.optString("Id");
        return "emby:"+sid+":"+id;
    }
    public boolean contains(String sid, JSONObject item) {
        synchronized(LOCK) { String key=key(sid,item); JSONArray a=read(); for(int i=0;i<a.length();i++) if(key.equals(a.optJSONObject(i).optString("_tracking_key"))) return true; return false; }
    }
    public boolean toggle(String sid, JSONObject item) { synchronized(LOCK) { boolean next=!contains(sid,item); set(sid,item,next); return next; } }
    public void set(String sid, JSONObject item, boolean on) {
        synchronized(LOCK) { try {
            String key=key(sid,item); JSONArray a=read(), out=new JSONArray();
            for(int i=0;i<a.length();i++) { JSONObject o=a.optJSONObject(i); if(o!=null&&!key.equals(o.optString("_tracking_key"))) out.put(o); }
            if(on) { JSONObject copy=new JSONObject(item.toString());
                if("Episode".equalsIgnoreCase(copy.optString("Type"))&&!copy.optString("SeriesId").isEmpty()) {
                    copy.put("Id",copy.optString("SeriesId")); copy.put("Name",copy.optString("SeriesName",copy.optString("Name"))); copy.put("Type","Series");
                    copy.remove("SeriesName"); copy.remove("ParentIndexNumber"); copy.remove("IndexNumber"); copy.remove("UserData");
                    copy.remove("ProviderIds"); if(item.optJSONObject("SeriesProviderIds")!=null) copy.put("ProviderIds",item.optJSONObject("SeriesProviderIds"));
                }
                copy.put("_tracking_key",key); copy.put("_server_id",sid); copy.put("_tracking_at",System.currentTimeMillis()); out.put(copy);
            } write(out);
        } catch(org.json.JSONException e) { throw new IllegalArgumentException(e); } }
    }
    public void remove(String key) { synchronized(LOCK) { JSONArray a=read(),out=new JSONArray(); for(int i=0;i<a.length();i++) { JSONObject o=a.optJSONObject(i); if(o!=null&&!key.equals(o.optString("_tracking_key"))) out.put(o); } write(out); } }
    public List<JSONObject> items() { synchronized(LOCK) { List<JSONObject> out=new ArrayList<>(); JSONArray a=read(); for(int i=a.length()-1;i>=0;i--) if(a.optJSONObject(i)!=null) out.add(a.optJSONObject(i)); return out; } }
}
