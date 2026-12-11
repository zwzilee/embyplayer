package com.yamada.embypocket;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Movie;
import android.util.AtomicFile;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.*;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/** Private, offline icon library. All methods are synchronous: import on a worker thread.
 * Successful icons are committed atomically; broken remote JSON icons are skipped.
 * Callers own (and must close) importStream's input stream.
 * No Emby client, headers, credentials, Server model or shared image cache is used.
 */
public final class ServerIconStore {
    private ServerIconStore() {}
    public static final long MAX_IMAGE_BYTES = 8L * 1024 * 1024;
    public static final long MAX_SOURCE_BYTES = 32L * 1024 * 1024;
    public static final long MAX_IMPORT_BYTES = 256L * 1024 * 1024;
    public static final long MAX_LIBRARY_BYTES = 512L * 1024 * 1024;
    public static final int MAX_IMPORT_ICONS = 2048;
    public static final int MAX_LIBRARY_ICONS = 4096;
    private static final int MAX_JSON_BYTES = 1024 * 1024;
    private static final int FETCH_WORKERS = 4;
    private static final int MAX_EXTERNAL_GIF_FRAMES = 240;
    private static final int MAX_BUNDLED_GIF_FRAMES = 300;
    private static final String BUNDLED_LOCAL_DIR = "server-icons-local";
    private static final String BUNDLED_LOCAL_KEY = "bundledLocalVersion";
    private static final int BUNDLED_LOCAL_VERSION = 1;

    /** Set on the importing thread; callbacks run on that same thread, never fetch workers.
     * UI callers should post updates to the main thread and clear with setProgress(null).
     * done includes failed icons; failed counts remote fetch/validation failures.
     */
    public interface Progress { void update(int done, int total, int failed); }
    private static final ThreadLocal<Progress> PROGRESS = new ThreadLocal<>();
    public static void setProgress(Progress progress) {
        if(progress==null) PROGRESS.remove(); else PROGRESS.set(progress);
    }
    public static final String LOCAL_PACK_ID="local";
    private static final String LOCAL_NAME="本地图标";

    /** Synchronous on the importing thread. Preview entries are provisional: render from
     * Entry.file directly (not find/assign). The stage path is guaranteed during onIcon,
     * not after commit/rollback. Coalesce UI updates; never wait for a UI store lookup. */
    public interface Preview {
        void onPack(String id,String name,String desc);
        void onIcon(Entry entry);
    }
    private static final ThreadLocal<Preview> PREVIEW=new ThreadLocal<>();
    public static void setPreview(Preview preview) {
        if(preview==null) PREVIEW.remove(); else PREVIEW.set(preview);
    }
    private static final class ImportLimitException extends IOException {
        ImportLimitException(String message) { super(message); }
    }

    /** A source category. IDs and membership remain stable across imports. */
    public static final class Pack {
        public final String id, name, description;
        /** Original import address; empty for packs created offline or by older versions. */
        public final String source;
        public final List<String> iconIds;
        private Pack(String id,String name,String description,String source,List<String> iconIds) {
            this.id=id; this.name=name; this.description=description; this.source=source;
            this.iconIds=Collections.unmodifiableList(new ArrayList<>(iconIds));
        }
        public boolean updatable() { return source != null && !source.isEmpty(); }
    }

    public static final class Entry {
        public final String id, name, description, mimeType;
        public final File file;
        public final int width, height;
        public final long bytes;
        private Entry(String id, String name, String description, String mime, File file,
                      int width, int height, long bytes) {
            this.id=id; this.name=name; this.description=description; this.mimeType=mime;
            this.file=file; this.width=width; this.height=height; this.bytes=bytes;
        }
        public boolean isGif() { return "image/gif".equals(mimeType); }
    }

    private static File root(Context c) throws IOException {
        File d=new File(c.getApplicationContext().getFilesDir(), "server_icons");
        if (!d.isDirectory() && !d.mkdirs()) throw new IOException("Cannot create icon library");
        return d;
    }
    private static AtomicFile index(File d) { return new AtomicFile(new File(d,"index.json")); }
    private static JSONObject read(File d) throws IOException {
        AtomicFile a=index(d);
        try (InputStream in=a.openRead()) {
            JSONObject obj=new JSONObject(new String(readBytes(in, 2*1024*1024),"UTF-8"));
            if (obj.optInt("version")!=1 || obj.optJSONArray("icons")==null
                    || obj.optJSONObject("assignments")==null) throw new IOException("Invalid icon index");
            ensurePacks(d,obj);
            return obj;
        } catch (FileNotFoundException e) {
            if (new File(d,"index.json").exists() || new File(d,"index.json.bak").exists()) throw e;
            try { return new JSONObject().put("version",1).put("icons",new JSONArray())
                    .put("assignments",new JSONObject()).put("packs",new JSONArray().put(localPack())); }
            catch (Exception impossible) { throw new IOException(impossible); }
        } catch (org.json.JSONException e) { throw new IOException("Corrupt icon index",e); }
    }
    private static JSONObject localPack() throws org.json.JSONException {
        return new JSONObject().put("id",LOCAL_PACK_ID).put("name",LOCAL_NAME)
                .put("description","").put("iconIds",new JSONArray());
    }
    /** Upgrade in memory; the next successful index commit persists the migration. */
    private static void ensurePacks(File d,JSONObject obj) throws IOException,org.json.JSONException {
        JSONArray packs=obj.optJSONArray("packs");
        if(obj.has("packs") && packs==null) throw new IOException("Invalid pack index");
        JSONObject local=localPack(); JSONArray normalized=new JSONArray().put(local);
        Set<String> grouped=new HashSet<>(), localIds=new LinkedHashSet<>();
        for(int i=0;packs!=null && i<packs.length();i++) {
            JSONObject p=packs.optJSONObject(i);
            if(p==null || p.optString("id").length()==0 || p.optJSONArray("iconIds")==null)
                throw new IOException("Invalid pack record");
            String id=p.optString("id");
            if("all".equals(id)) continue; // synthetic aggregate, not ownership
            boolean isLocal=LOCAL_PACK_ID.equals(id) || "legacy".equals(id);
            if(!isLocal) normalized.put(p);
            JSONArray ids=p.optJSONArray("iconIds");
            for(int j=0;j<ids.length();j++) {
                String member=ids.optString(j); grouped.add(member);
                if(isLocal) localIds.add(member);
            }
        }
        JSONArray icons=obj.optJSONArray("icons");
        for(int i=0;i<icons.length();i++) {
            Entry e=entry(d,icons.optJSONObject(i));
            if(!grouped.contains(e.id)) localIds.add(e.id);
        }
        for(String id:localIds) local.optJSONArray("iconIds").put(id);
        obj.put("packs",normalized);
    }
    private static void save(File d, JSONObject obj) throws IOException {
        AtomicFile a=index(d); FileOutputStream out=null;
        byte[] data=obj.toString().getBytes("UTF-8");
        if(data.length>2*1024*1024) throw new IOException("Icon index exceeds read limit");
        try {
            out=a.startWrite(); out.write(data);
            out.getFD().sync(); a.finishWrite(out);
        } catch (IOException | RuntimeException e) { if(out!=null) a.failWrite(out); throw e; }
    }
    private static Entry entry(File d, JSONObject o) throws IOException {
        if(o==null) throw new IOException("Invalid icon record");
        String id=o.optString("id"), mime=o.optString("mime");
        if (!id.matches("[a-f0-9]{64}") || !(mime.equals("image/png") || mime.equals("image/gif")))
            throw new IOException("Invalid icon record");
        return new Entry(id,o.optString("name"),o.optString("description"),mime,
                new File(d,id+(mime.equals("image/gif")?".gif":".png")),
                o.optInt("width"),o.optInt("height"),o.optLong("bytes"));
    }
    /** Returns immutable snapshots; never network-backed URLs. */
    public static synchronized List<Entry> list(Context c) throws IOException {
        File d=root(c); JSONArray a=read(d).optJSONArray("icons"); List<Entry> out=new ArrayList<>();
        for(int i=0;i<a.length();i++) {
            Entry e=entry(d,a.optJSONObject(i));
            if(e.file.isFile() && e.file.length()==e.bytes) out.add(e);
        }
        return Collections.unmodifiableList(out);
    }
    /** Categories in first-import order; membership snapshots include shared icon IDs. */
    public static synchronized List<Pack> packs(Context c) throws IOException {
        JSONArray a=read(root(c)).optJSONArray("packs"); List<Pack> out=new ArrayList<>();
        for(int i=0;i<a.length();i++) {
            JSONObject p=a.optJSONObject(i); JSONArray ids=p.optJSONArray("iconIds");
            List<String> members=new ArrayList<>();
            for(int j=0;j<ids.length();j++) members.add(ids.optString(j));
            out.add(new Pack(p.optString("id"),p.optString("name"),p.optString("description"),
                    p.optString("source",""),members));
        }
        return Collections.unmodifiableList(out);
    }
    /** Available icons in this category's source order; unknown category returns an empty list. */
    public static synchronized List<Entry> list(Context c,String packId) throws IOException {
        File d=root(c); JSONObject obj=read(d); JSONArray packs=obj.optJSONArray("packs");
        Map<String,JSONObject> records=new HashMap<>(); JSONArray icons=obj.optJSONArray("icons");
        for(int i=0;i<icons.length();i++) {
            JSONObject icon=icons.optJSONObject(i); records.put(icon.optString("id"),icon);
        }
        List<Entry> out=new ArrayList<>();
        for(int i=0;i<packs.length();i++) {
            JSONObject p=packs.optJSONObject(i);
            if(!p.optString("id").equals(packId)) continue;
            JSONArray ids=p.optJSONArray("iconIds");
            for(int j=0;j<ids.length();j++) {
                JSONObject record=records.get(ids.optString(j)); if(record==null) continue;
                Entry e=entry(d,record);
                if(e.file.isFile() && e.file.length()==e.bytes) out.add(e);
            }
            break;
        }
        return Collections.unmodifiableList(out);
    }
    /** Unknown/stale assignment returns null. */
    public static synchronized Entry get(Context c,String serverId) throws IOException {
        if(serverId==null) return null;
        File d=root(c); JSONObject obj=read(d);
        String id=obj.optJSONObject("assignments").optString(serverId,"");
        JSONArray a=obj.optJSONArray("icons");
        for(int i=0;i<a.length();i++) if(id.equals(a.optJSONObject(i).optString("id"))) {
            Entry e=entry(d,a.optJSONObject(i));
            return e.file.isFile() && e.file.length()==e.bytes ? e : null;
        }
        return null;
    }
    public static synchronized void assign(Context c,String serverId,String iconId) throws IOException {
        if(serverId==null || serverId.length()==0 || serverId.length()>512)
            throw new IOException("Invalid server ID");
        File d=root(c); JSONObject obj=read(d); JSONObject assignments=obj.optJSONObject("assignments");
        if(iconId==null || iconId.length()==0) assignments.remove(serverId);
        else {
            boolean found=false; JSONArray a=obj.optJSONArray("icons");
            for(int i=0;i<a.length();i++) if(iconId.equals(a.optJSONObject(i).optString("id"))) {
                Entry e=entry(d,a.optJSONObject(i)); found=e.file.isFile() && e.file.length()==e.bytes; break;
            }
            if(!found) throw new IOException("Icon not found");
            try { assignments.put(serverId,iconId); } catch(Exception e) { throw new IOException(e); }
        }
        save(d,obj);
    }
    public static void reset(Context c,String serverId) throws IOException { assign(c,serverId,null); }

    /** Unknown pack IDs are no-ops. The local pack can be cleared but never deleted. */
    public static synchronized void clearPack(Context c,String id) throws IOException {
        changePack(c,id,false);
    }
    public static synchronized void deletePack(Context c,String id) throws IOException {
        if(LOCAL_PACK_ID.equals(id)) throw new IOException("Cannot delete local pack");
        changePack(c,id,true);
    }
    /** Remove one membership from the local library. A copy shared with an imported pack
     * remains available and keeps its assignments; otherwise all its assignments reset. */
    public static synchronized boolean deleteLocalIcon(Context c,String iconId) throws IOException {
        if(iconId==null || !iconId.matches("[a-f0-9]{64}")) return false;
        File d=root(c); JSONObject obj=read(d); JSONArray packs=obj.optJSONArray("packs");
        try {
            JSONObject local=packs.getJSONObject(0); // read() always normalizes local to first
            JSONArray ids=local.getJSONArray("iconIds"), keep=new JSONArray();
            boolean found=false;
            for(int i=0;i<ids.length();i++) {
                String id=ids.getString(i);
                if(iconId.equals(id)) found=true; else keep.put(id);
            }
            if(!found) return false;
            local.put("iconIds",keep);
            commitPackRemoval(d,obj,packs,Collections.singleton(iconId));
            return true;
        } catch(org.json.JSONException e) { throw new IOException("Invalid icon library",e); }
    }
    private static void changePack(Context c,String id,boolean delete) throws IOException {
        File d=root(c); JSONObject obj=read(d); JSONArray packs=obj.optJSONArray("packs");
        Set<String> candidates=new HashSet<>();
        JSONArray next=new JSONArray(); boolean found=false;
        try {
            for(int i=0;i<packs.length();i++) {
                JSONObject pack=packs.getJSONObject(i);
                if(pack.optString("id").equals(id)) {
                    found=true;
                    JSONArray ids=pack.getJSONArray("iconIds");
                    for(int j=0;j<ids.length();j++) candidates.add(ids.getString(j));
                    if(delete) continue;
                    pack.put("iconIds",new JSONArray());
                }
                next.put(pack);
            }
            if(found) commitPackRemoval(d,obj,next,candidates);
        } catch(org.json.JSONException e) { throw new IOException("Invalid icon library",e); }
    }
    /** Unlink only identities that no remaining pack owns, after the index commits. */
    private static void commitPackRemoval(File d,JSONObject obj,JSONArray packs,Set<String> candidates)
            throws IOException,org.json.JSONException {
        Set<String> removed=new HashSet<>(candidates);
        for(int i=0;i<packs.length();i++) {
            JSONArray ids=packs.getJSONObject(i).getJSONArray("iconIds");
            for(int j=0;j<ids.length();j++) removed.remove(ids.getString(j));
        }
        JSONArray icons=obj.getJSONArray("icons"), keep=new JSONArray(); List<File> garbage=new ArrayList<>();
        for(int i=0;i<icons.length();i++) {
            JSONObject record=icons.getJSONObject(i); Entry e=entry(d,record);
            if(removed.contains(e.id)) garbage.add(e.file); else keep.put(record);
        }
        JSONObject assignments=obj.getJSONObject("assignments"); List<String> reset=new ArrayList<>();
        for(Iterator<String> it=assignments.keys();it.hasNext();) {
            String key=it.next(); if(removed.contains(assignments.optString(key))) reset.add(key);
        }
        for(String key:reset) assignments.remove(key);
        save(d,obj.put("icons",keep).put("packs",packs));
        for(File file:garbage) file.delete(); // best effort; never unlink before commit
    }

    public static synchronized List<Entry> importStream(Context c,InputStream in,String name) throws IOException {
        if(in==null) throw new IOException("Missing input");
        String filename=name==null?"":name.replace('\\','/');
        filename=filename.substring(filename.lastIndexOf('/')+1).trim();
        if(filename.length()==0) filename="Icon";
        return perform(c,readBytes(in,MAX_SOURCE_BYTES),filename,null,
                hash(("file:"+filename).getBytes("UTF-8")));
    }
    public static synchronized List<Entry> importUrl(Context c,String address) throws IOException {
        URL url=safeUrl(address); String source=normalizedSource(url);
        Download dl=download(url,MAX_SOURCE_BYTES);
        return perform(c,dl.data,url.getPath(),dl.url,hash(source.getBytes("UTF-8")));
    }
    /** Keep query strings and paths: only canonicalize URL syntax and drop the fragment. */
    private static String normalizedSource(URL url) throws IOException {
        try {
            String protocol=url.getProtocol().toLowerCase(Locale.US);
            String host=url.getHost().toLowerCase(Locale.US);
            int port=url.getPort()==url.getDefaultPort()?-1:url.getPort();
            String path=url.getPath(); if(path.length()==0) path="/";
            return new URL(protocol,host,port,path+(url.getQuery()==null?"":"?"+url.getQuery()))
                    .toURI().normalize().toASCIIString();
        } catch(java.net.URISyntaxException e) { throw new IOException("Invalid icon URL",e); }
    }
    private static final class Download {
        final byte[] data; final URL url;
        Download(byte[] data,URL url) { this.data=data; this.url=url; }
    }
    private static URL safeUrl(String s) throws IOException {
        if(s==null || s.length()>8192) throw new IOException("Invalid icon URL");
        URL u=new URL(s);
        if (!("https".equalsIgnoreCase(u.getProtocol()) || "http".equalsIgnoreCase(u.getProtocol()))
                || u.getHost().length()==0 || u.getUserInfo()!=null)
            throw new IOException("Only HTTP(S) icon URLs without credentials are supported");
        return u;
    }
    private static Download download(URL start,long max) throws IOException {
        URL url=start;
        for(int redirect=0;redirect<=5;redirect++) {
            HttpURLConnection h=(HttpURLConnection)url.openConnection();
            try {
                h.setConnectTimeout(15000); h.setReadTimeout(20000); h.setInstanceFollowRedirects(false);
                h.setUseCaches(false); h.setRequestProperty("Accept-Encoding","identity");
                h.setRequestProperty("User-Agent","OfflineIconLibrary/1");
                // Explicitly empty: never inherit Emby authorization, cookies or referrers.
                h.setRequestProperty("Authorization",""); h.setRequestProperty("Cookie","");
                h.setRequestProperty("Referer","");
                int status=h.getResponseCode();
                if(status==301 || status==302 || status==303 || status==307 || status==308) {
                    String location=h.getHeaderField("Location");
                    if(location==null) throw new IOException("Missing redirect location");
                    URL next=safeUrl(new URL(url,location).toExternalForm());
                    if("https".equalsIgnoreCase(url.getProtocol()) && "http".equalsIgnoreCase(next.getProtocol()))
                        throw new IOException("Insecure icon redirect");
                    url=next; continue;
                }
                if(status!=200) throw new IOException("Icon HTTP status "+status);
                long length=h.getContentLengthLong();
                if(length>max) throw new IOException("Icon download exceeds limit");
                try(InputStream in=h.getInputStream()) { return new Download(readBytes(in,max),url); }
            } finally { h.disconnect(); }
        }
        throw new IOException("Too many icon redirects");
    }
    private static byte[] readBytes(InputStream in,long max) throws IOException {
        ByteArrayOutputStream out=new ByteArrayOutputStream(); byte[] b=new byte[16384]; int n; long total=0;
        while((n=in.read(b))!=-1) {
            if(Thread.currentThread().isInterrupted()) throw new InterruptedIOException("Icon import cancelled");
            if(n==0) continue;
            total+=n; if(total>max) throw new IOException("Icon resource exceeds size limit");
            out.write(b,0,n);
        }
        return out.toByteArray();
    }
    private static String label(String s) {
        if(s==null) return "Icon";
        s=s.replace('\\','/'); s=s.substring(s.lastIndexOf('/')+1).trim();
        return s.length()==0?"Icon":s.substring(0,Math.min(160,s.length()));
    }
    /** Bound animation work as well as compressed bytes (small GIFs can contain huge frame counts). */
    private static void validateGif(byte[] b,int maxFrames) throws IOException {
        if(b.length<14) throw new IOException("Truncated GIF");
        int p=13, packed=b[10]&255, frames=0;
        long pixels=0;
        if((packed&128)!=0) p+=3*(1<<((packed&7)+1));
        while(p<b.length) {
            int marker=b[p++]&255;
            if(marker==59) {
                if(frames==0) throw new IOException("GIF has no frames");
                return;
            }
            if(marker==33) {
                if(p>=b.length) throw new IOException("Truncated GIF extension");
                p++; // extension label, followed by length-prefixed sub-blocks
            } else if(marker==44) {
                if(p+9>b.length) throw new IOException("Truncated GIF frame");
                int w=(b[p+4]&255)|((b[p+5]&255)<<8);
                int h=(b[p+6]&255)|((b[p+7]&255)<<8);
                int flags=b[p+8]&255; p+=9;
                if(w==0 || h==0 || ++frames>maxFrames || (pixels+=(long)w*h)>32L*1024*1024)
                    throw new IOException("GIF exceeds "+maxFrames+" frames / 32 MP total frame area");
                if((flags&128)!=0) p+=3*(1<<((flags&7)+1));
                if(p>=b.length) throw new IOException("Truncated GIF color table");
                int code=b[p++]&255;
                if(code<2 || code>8) throw new IOException("Invalid GIF compression");
            } else throw new IOException("Invalid GIF block");
            while(true) {
                if(p>=b.length) throw new IOException("Truncated GIF sub-block");
                int n=b[p++]&255;
                if(n==0) break;
                p+=n;
                if(p>b.length) throw new IOException("Truncated GIF data");
            }
        }
        throw new IOException("GIF trailer missing");
    }
    private static String hash(byte[] data) throws IOException {
        try {
            byte[] digest=MessageDigest.getInstance("SHA-256").digest(data);
            StringBuilder s=new StringBuilder(64);
            for(byte b:digest) s.append(String.format(Locale.US,"%02x",b&255));
            return s.toString();
        } catch(Exception e) { throw new IOException(e); }
    }
    private static final class Batch {
        final File stage; final LinkedHashMap<String,JSONObject> records=new LinkedHashMap<>();
        final Map<String,Integer> positions=new HashMap<>();
        String packId, packName, packDescription=""; boolean announced, bundled;
        final Set<String> previewed=new HashSet<>();
        void preview(Entry e) {
            Preview listener=PREVIEW.get();
            if(listener==null || e==null || !previewed.add(e.id)) return;
            if(!announced) { announced=true; listener.onPack(packId,packName,packDescription); }
            listener.onIcon(e);
        }
        long total; int count;
        Batch(File stage) { this.stage=stage; }
        synchronized void add(byte[] data,String name,String description) throws IOException {
            preview(add(data,name,description,count));
        }
        synchronized Entry add(byte[] data,String name,String description,int position) throws IOException {
            if(Thread.currentThread().isInterrupted()) throw new InterruptedIOException("Icon import cancelled");
            if(++count>MAX_IMPORT_ICONS || (total+=data.length)>MAX_IMPORT_BYTES)
                throw new ImportLimitException("Icon pack exceeds import limit");
            if(data.length>MAX_IMAGE_BYTES) throw new IOException("Image exceeds 8 MiB");
            boolean png=data.length>=8 && data[0]==(byte)137 && data[1]==80 && data[2]==78
                    && data[3]==71 && data[4]==13 && data[5]==10 && data[6]==26 && data[7]==10;
            boolean gif=data.length>=6 && data[0]=='G' && data[1]=='I' && data[2]=='F'
                    && data[3]=='8' && (data[4]=='7'||data[4]=='9') && data[5]=='a';
            if(!png && !gif) throw new IOException("Only PNG and GIF images are supported");
            BitmapFactory.Options opts=new BitmapFactory.Options(); opts.inJustDecodeBounds=true;
            BitmapFactory.decodeByteArray(data,0,data.length,opts);
            if(opts.outWidth<=0 || opts.outHeight<=0 || opts.outWidth>2048 || opts.outHeight>2048
                    || (long)opts.outWidth*opts.outHeight>4L*1024*1024)
                throw new IOException("Invalid image or dimensions exceed 2048 px / 4 MP");
            // Fully decode before staging; malformed remote JSON icons may be skipped.
            if(gif) {
                validateGif(data,bundled?MAX_BUNDLED_GIF_FRAMES:MAX_EXTERNAL_GIF_FRAMES);
                Movie movie=Movie.decodeByteArray(data,0,data.length);
                if(movie==null || movie.width()!=opts.outWidth || movie.height()!=opts.outHeight)
                    throw new IOException("Invalid GIF image");
            } else {
                Bitmap bitmap=BitmapFactory.decodeByteArray(data,0,data.length);
                if(bitmap==null) throw new IOException("Invalid PNG image");
                bitmap.recycle();
            }
            String id=hash(data);
            if(records.containsKey(id) && positions.get(id)<=position) return entry(stage,records.get(id));
            positions.put(id,position);
            String ext=gif?".gif":".png";
            File f=new File(stage,id+ext);
            if(!records.containsKey(id)) try(FileOutputStream out=new FileOutputStream(f)) { out.write(data); out.getFD().sync(); }
            try {
                records.put(id,new JSONObject().put("id",id).put("name",label(name))
                        .put("description",description==null?"":description.substring(0,Math.min(1024,description.length())))
                        .put("mime",gif?"image/gif":"image/png").put("width",opts.outWidth)
                        .put("height",opts.outHeight).put("bytes",data.length));
                return entry(stage,records.get(id));
            } catch(Exception e) { throw new IOException(e); }
        }
    }

    /** UI convenience: empty string means use the default server glyph. */
    public static synchronized String selected(Context c,String serverId) {
        try { Entry e=get(c,serverId); return e==null?"":e.id; }
        catch(IOException e) { return ""; }
    }
    public static synchronized Entry find(Context c,String iconId) throws IOException {
        if(iconId==null) return null;
        for(Entry e:list(c)) if(iconId.equals(e.id)) return e;
        return null;
    }
    private static List<Entry> perform(Context c,byte[] bytes,String name,URL base,String packId) throws IOException {
        return perform(c,bytes,name,base,packId,null,true);
    }
    /** Re-fetch a pack from the address it was imported from. Icon identity is content hashed,
     * so unchanged icons stay assigned and only new/changed ones are added. */
    public static synchronized List<Entry> refreshPack(Context c,String packId) throws IOException {
        if(packId==null||packId.isEmpty()||LOCAL_PACK_ID.equals(packId))
            throw new IOException("这个分组没有可更新的来源");
        JSONObject obj=read(root(c)); JSONArray packs=obj.optJSONArray("packs");
        String source="";
        for(int i=0;packs!=null&&i<packs.length();i++) {
            JSONObject p=packs.optJSONObject(i);
            if(p!=null&&packId.equals(p.optString("id"))) { source=p.optString("source",""); break; }
        }
        if(source.isEmpty()) throw new IOException("这个分组没有保存来源地址");
        URL url=safeUrl(source);
        Download dl=download(url,MAX_SOURCE_BYTES);
        return perform(c,dl.data,url.getPath(),dl.url,packId,null,false);
    }
    public static synchronized void ensureBundledLocal(Context c) throws IOException {
        if(read(root(c)).optInt(BUNDLED_LOCAL_KEY)>=BUNDLED_LOCAL_VERSION) return;
        String[] names=c.getAssets().list(BUNDLED_LOCAL_DIR);
        if(names==null||names.length==0) return;
        Arrays.sort(names);
        perform(c,null,LOCAL_NAME,null,LOCAL_PACK_ID,names,true);
    }
    private static List<Entry> perform(Context c,byte[] bytes,String name,URL base,String packId,
                                       String[] bundledNames,boolean replaceMeta) throws IOException {
        File d=root(c), stage=new File(d,"stage-"+UUID.randomUUID());
        if(!stage.mkdir()) throw new IOException("Cannot stage icons");
        List<File> installed=new ArrayList<>(); boolean committed=false;
        try {
            Batch batch=new Batch(stage); batch.packId=packId; batch.packName=label(name);
            if(bundledNames!=null) {
                batch.bundled=true;
                for(String asset:bundledNames) if(asset.matches("[0-9]+\\.gif")) {
                    try(InputStream in=c.getAssets().open(BUNDLED_LOCAL_DIR+"/"+asset)) {
                        batch.add(readBytes(in,MAX_IMAGE_BYTES),"动图 "+asset.substring(0,asset.length()-4).substring(6),"");
                    }
                }
            } else if(bytes.length>=4 && bytes[0]=='P' && bytes[1]=='K') unpack(batch,bytes);
            else {
                int p=0; if(bytes.length>=3 && bytes[0]==(byte)239 && bytes[1]==(byte)187 && bytes[2]==(byte)191) p=3;
                while(p<bytes.length && (bytes[p]==' '||bytes[p]=='\r'||bytes[p]=='\n'||bytes[p]=='\t')) p++;
                if(p<bytes.length && bytes[p]=='{') jsonPack(batch,bytes,p,base);
                else {
                    packId=LOCAL_PACK_ID; batch.packId=packId; batch.packName=LOCAL_NAME;
                    batch.add(bytes,name,"");
                }
            }
            if(batch.records.isEmpty()) throw new IOException("No PNG/GIF icons in pack");
            List<JSONObject> ordered=new ArrayList<>(batch.records.values());
            Collections.sort(ordered,(a,b) -> Integer.compare(batch.positions.get(a.optString("id")),
                    batch.positions.get(b.optString("id"))));
            JSONObject obj=read(d); JSONArray icons=obj.optJSONArray("icons");
            Map<String,JSONObject> existing=new HashMap<>(); long libraryBytes=0;
            for(int i=0;i<icons.length();i++) {
                JSONObject o=icons.optJSONObject(i); entry(d,o);
                existing.put(o.optString("id"),o); libraryBytes+=o.optLong("bytes");
            }
            int added=0; long extra=0;
            for(JSONObject o:ordered) if(!existing.containsKey(o.optString("id"))) {
                added++; extra+=o.optLong("bytes");
            }
            if(icons.length()+added>MAX_LIBRARY_ICONS || libraryBytes+extra>MAX_LIBRARY_BYTES)
                throw new IOException("Offline icon library is full");
            List<Entry> result=new ArrayList<>();
            for(JSONObject o:ordered) {
                String id=o.optString("id"); Entry e=entry(d,o);
                if(existing.containsKey(id)) {
                    Entry old=entry(d,existing.get(id));
                    if(!old.file.isFile() || !id.equals(hash(readFile(old.file,MAX_IMAGE_BYTES))))
                        throw new IOException("Existing icon is damaged; original library preserved");
                    result.add(old); continue;
                }
                if(e.file.exists()) {
                    if(!id.equals(hash(readFile(e.file,MAX_IMAGE_BYTES)))) throw new IOException("Icon file collision");
                } else {
                    if(!new File(stage,e.file.getName()).renameTo(e.file)) throw new IOException("Cannot install icon");
                    installed.add(e.file);
                }
                icons.put(o); result.add(e);
            }
            JSONArray packs=obj.optJSONArray("packs"); JSONObject pack=null;
            for(int i=0;i<packs.length();i++) {
                JSONObject p=packs.optJSONObject(i);
                if(packId.equals(p.optString("id"))) { pack=p; break; }
            }
            if(pack==null) { pack=new JSONObject().put("id",packId); packs.put(pack); }
            // Refresh source order without deleting previously imported members or assignments.
            LinkedHashSet<String> membership=new LinkedHashSet<>();
            for(JSONObject o:ordered) membership.add(o.optString("id"));
            JSONArray previous=pack.optJSONArray("iconIds");
            if(previous!=null) for(int i=0;i<previous.length();i++) membership.add(previous.optString(i));
            JSONArray members=new JSONArray(); for(String id:membership) members.put(id);
            if(replaceMeta||pack.length()==0||!pack.has("name")) {
                pack.put("name",batch.packName).put("description",batch.packDescription);
            }
            String source="";
            if(base!=null) try { source=normalizedSource(base); } catch(IOException ignored) {}
            if(!source.isEmpty()) pack.put("source",source);
            pack.put("iconIds",members);
            if(bundledNames!=null) obj.put(BUNDLED_LOCAL_KEY,BUNDLED_LOCAL_VERSION);
            save(d,obj); committed=true;
            return Collections.unmodifiableList(result);
        } catch(org.json.JSONException e) { throw new IOException("Invalid icon pack JSON",e); }
        finally {
            if(!committed) for(File f:installed) f.delete();
            File[] files=stage.listFiles(); if(files!=null) for(File f:files) f.delete();
            stage.delete();
        }
    }
    private static byte[] readFile(File f,long max) throws IOException {
        try(InputStream in=new FileInputStream(f)) { return readBytes(in,max); }
    }
    private static void unpack(Batch batch,byte[] data) throws IOException {
        int count=0; long expanded=0; Set<String> paths=new HashSet<>();
        try(ZipInputStream zip=new ZipInputStream(new ByteArrayInputStream(data))) {
            ZipEntry e;
            while((e=zip.getNextEntry())!=null) {
                if(++count>4096) throw new IOException("Too many ZIP entries");
                String path=e.getName();
                if(path==null || path.length()>512 || path.startsWith("/") || path.indexOf('\\')>=0
                        || path.indexOf(':')>=0 || path.indexOf('\0')>=0)
                    throw new IOException("Unsafe ZIP path");
                for(String part:path.split("/")) if(part.equals("..") || part.equals("."))
                    throw new IOException("Unsafe ZIP traversal");
                File target=new File(batch.stage,path);
                if(!target.getCanonicalPath().startsWith(batch.stage.getCanonicalPath()+File.separator))
                    throw new IOException("ZIP path escapes staging directory");
                if(!paths.add(path)) throw new IOException("Duplicate ZIP path");
                if(e.isDirectory()) { zip.closeEntry(); continue; }
                String lower=path.toLowerCase(Locale.US);
                boolean image=lower.endsWith(".png") || lower.endsWith(".gif");
                byte[] bytes=readBytes(zip,image?MAX_IMAGE_BYTES:MAX_SOURCE_BYTES);
                expanded+=bytes.length;
                if(expanded>MAX_IMPORT_BYTES) throw new IOException("ZIP expansion exceeds limit");
                if(image) batch.add(bytes,path,"");
                zip.closeEntry();
            }
        }
    }
    private static void jsonPack(Batch batch,byte[] data,int offset,URL base) throws IOException,org.json.JSONException {
        if(data.length>MAX_JSON_BYTES) throw new IOException("Icon JSON exceeds 1 MiB");
        JSONObject obj=new JSONObject(new String(data,offset,data.length-offset,"UTF-8"));
        JSONArray icons=obj.optJSONArray("icons");
        if(icons==null || icons.length()==0 || icons.length()>MAX_IMPORT_ICONS)
            throw new IOException("Invalid icons array (1..2048 required)");
        final String description=obj.optString("description","");
        String packName=obj.optString("name","").trim();
        if(packName.length()>0) batch.packName=packName.substring(0,Math.min(160,packName.length()));
        batch.packDescription=description.substring(0,Math.min(1024,description.length()));
        final Progress progress=PROGRESS.get();
        final int total=icons.length();
        int submitted=0, done=0, failed=0;
        ExecutorService workers=Executors.newFixedThreadPool(FETCH_WORKERS);
        CompletionService<Entry> completed=new ExecutorCompletionService<>(workers);
        try {
            if(progress!=null) progress.update(0,total,0);
            while(done<total) {
                // Bound outstanding work as well as active downloads: no pack-sized queue
                // or list of downloaded byte arrays is retained in memory.
                while(submitted<total && submitted-done<FETCH_WORKERS) {
                    final int position=submitted++;
                    final JSONObject icon=icons.optJSONObject(position);
                    if(icon==null) throw new IOException("Invalid icon entry");
                    completed.submit(() -> fetchIcon(batch,icon,description,base,position));
                }
                Entry staged;
                try { staged=completed.take().get(); }
                catch(InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new InterruptedIOException("Icon import cancelled");
                } catch(ExecutionException e) {
                    Throwable cause=e.getCause();
                    if(cause instanceof IOException) throw (IOException)cause;
                    if(cause instanceof Error) throw (Error)cause;
                    throw new IOException("Icon worker failed",cause);
                }
                done++;
                if(staged==null) failed++; else batch.preview(staged);
                if(progress!=null) progress.update(done,total,failed);
            }
            if(done==failed) throw new IOException("No PNG/GIF icons could be imported ("+failed+" failed)");
        } finally {
            workers.shutdownNow();
            // Do not let perform() remove staging files while a worker still uses them.
            boolean interrupted=Thread.interrupted();
            for(;;) {
                try { if(workers.awaitTermination(1,TimeUnit.SECONDS)) break; }
                catch(InterruptedException e) { interrupted=true; }
            }
            if(interrupted) Thread.currentThread().interrupt();
        }
    }
    private static Entry fetchIcon(Batch batch,JSONObject icon,String description,URL base,int position) throws IOException {
        try {
            String ref=icon.optString("url",""); if(ref.length()==0) ref=icon.optString("icon","");
            if(ref.length()==0) throw new IOException("Icon URL missing");
            URL url=safeUrl(base==null?ref:new URL(base,ref).toExternalForm());
            Download download=download(url,MAX_IMAGE_BYTES);
            return batch.add(download.data,icon.optString("name",label(url.getPath())),description,position);
        } catch(ImportLimitException e) {
            // Aggregate limits are fatal, not a reason to silently truncate a pack.
            throw e;
        } catch(IOException e) {
            if(Thread.currentThread().isInterrupted()) throw new InterruptedIOException("Icon import cancelled");
            // A 404, timeout, unsupported or malformed image affects only this icon.
            return null;
        }
    }
}
