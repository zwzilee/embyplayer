package com.yamada.embypocket;

import android.content.Context;

import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;

/**
 * Last good home payload, so the page paints instantly instead of waiting for
 * three round-trips. Keyed by server + signed-in user: another account on the
 * same server never sees someone else's resume rail.
 *
 * The three stored blobs are the untouched EmbyApi responses ({"code","json"}),
 * so HomePage.itemsOf() parses them exactly like a live reply.
 */
final class HomeCache {

    private static final String DIR = "home-cache";

    private HomeCache() {}

    static File dir(Context c) {
        File d = new File(c.getFilesDir(), DIR);
        if (!d.exists()) d.mkdirs();
        return d;
    }

    static File file(Context c, Server s) { return file(dir(c), s); }

    /**
     * Cache schema version.
     *
     * Bumped whenever the requested Emby fields change shape. A cached resume blob is a
     * verbatim copy of a server reply, so a query that did not ask for ImageTags stores
     * items with no image tags - and ResumeData.image() then resolves to an empty ref,
     * leaving every poster black. Old files are unreadable in that case, not merely stale,
     * so the version goes into the file name instead of being validated on read.
     *
     * v2: resume query gained the image tag fields (2.32.45).
     */
    private static final String SCHEMA = "v2";

    static File file(File base, Server s) {
        String key = SCHEMA + "|" + (s.id == null ? "" : s.id) + "|" + (s.userId == null ? "" : s.userId);
        if (!base.exists()) base.mkdirs();
        return new File(base, Util.md5(key) + ".json");
    }

    /** Null when nothing usable is stored (missing file, empty payload, corrupt json). */
    static JSONObject read(Context c, Server s) { return read(dir(c), s); }

    static JSONObject read(File base, Server s) {
        File f = file(base, s);
        if (!f.exists() || f.length() <= 0) return null;
        FileInputStream in = null;
        try {
            byte[] buf = new byte[(int) f.length()];
            in = new FileInputStream(f);
            int off = 0, n;
            while (off < buf.length && (n = in.read(buf, off, buf.length - off)) > 0) off += n;
            if (off <= 0) return null;
            JSONObject o = new JSONObject(new String(buf, 0, off, "UTF-8"));
            if (o.optLong("at", 0L) <= 0L) return null;
            if (o.optJSONObject("resume") == null && o.optJSONObject("views") == null
                    && o.optJSONObject("rated") == null) return null;
            return o;
        } catch (Throwable ignored) {
            return null;
        } finally {
            try { if (in != null) in.close(); } catch (Exception ignored) {}
        }
    }

    /** Write-then-rename: a half-written file never becomes the cache. */
    static void write(Context c, Server s, JSONObject resume, JSONObject views, JSONObject rated) {
        write(dir(c), s, resume, views, rated);
    }

    /** Keep each last-good response independently; errors must not erase server resume records. */
    static synchronized JSONObject mergeWrite(Context c,Server s,JSONObject resume,JSONObject views,JSONObject rated) {
        JSONObject prior=read(c,s);
        JSONObject merged=new JSONObject();
        try {
            JSONObject r=ResumeData.choose(resume,prior==null?null:prior.optJSONObject("resume"));
            JSONObject v=ResumeData.choose(views,prior==null?null:prior.optJSONObject("views"));
            JSONObject q=ResumeData.choose(rated,prior==null?null:prior.optJSONObject("rated"));
            if(r!=null) merged.put("resume",r);
            if(v!=null) merged.put("views",v);
            if(q!=null) merged.put("rated",q);
            merged.put("at",System.currentTimeMillis());
            write(c,s,r,v,q);
        } catch(Exception ignored) {}
        return merged;
    }

    static synchronized void write(File base, Server s, JSONObject resume, JSONObject views, JSONObject rated) {
        if (resume == null && views == null && rated == null) return;
        File target = file(base, s), tmp = new File(target.getPath() + ".tmp");
        FileOutputStream out = null;
        try {
            JSONObject o = new JSONObject();
            o.put("at", System.currentTimeMillis());
            if (resume != null) o.put("resume", resume);
            if (views != null) o.put("views", views);
            if (rated != null) o.put("rated", rated);
            out = new FileOutputStream(tmp);
            out.write(o.toString().getBytes("UTF-8"));
            out.flush();
            out.close();
            out = null;
            if (target.exists()) target.delete();
            if (!tmp.renameTo(target)) { target.delete(); tmp.renameTo(target); }
        } catch (Throwable ignored) {
        } finally {
            try { if (out != null) out.close(); } catch (Exception ignored) {}
            if (tmp.exists()) tmp.delete();
        }
    }

    static void clear(Context c) { clear(dir(c)); }

    static void clear(File base) {
        File[] files = base.listFiles();
        if (files == null) return;
        for (File f : files) {
            String n = f.getName();
            if (n.endsWith(".json") || n.endsWith(".tmp")) f.delete();
        }
    }
}