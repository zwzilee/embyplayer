package com.yamada.embypocket;

import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

/**
 * Segmented resumable downloader.
 *
 * A task is split into N byte ranges, each fetched in parallel with
 * Range: bytes=A-B, written straight into a RandomAccessFile at the right
 * offset. Every completed chunk is recorded in a .parts side file so a killed
 * download resumes exactly where it left off.
 */
public final class DownloadEngine {

    public static final DownloadEngine I = new DownloadEngine();

    public static final String STATE_QUEUED = "queued";
    public static final String STATE_RUNNING = "running";
    public static final String STATE_PAUSED = "paused";
    public static final String STATE_DONE = "done";
    public static final String STATE_ERROR = "error";

    private static final int SEGMENTS = 4;
    private static final int BUF = 128 * 1024;
    private static final int MIN_SEGMENT_BYTES = 512 * 1024;

    private final Map<String, Task> tasks = new ConcurrentHashMap<>();
    private final List<String> order = new CopyOnWriteArrayList<>();
    private ExecutorService pool;
    private File dir;
    private Listener listener;

    public interface Listener {
        void onUpdate(Task t);
    }

    public static final class Part {
        public long start;
        public long end;
        public long done;

        public long size() { return end - start + 1; }
        public boolean complete() { return done >= size(); }
    }

    public static final class Task {
        public String id = "";
        public String serverId = "";
        public String itemId = "";
        public String name = "";
        public String url = "";
        public Map<String, String> headers = new LinkedHashMap<>();
        public String fileName = "";
        public String filePath = "";
        public long total = -1;
        public long recv = 0;
        public String state = STATE_QUEUED;
        public String error = "";
        public long createdAt = System.currentTimeMillis();
        public boolean resumable = true;
        public List<Part> parts = new ArrayList<>();
        public transient volatile boolean cancelRequested = false;
        public transient RandomAccessFile raf;
        public transient final Object lock = new Object();

        public JSONObjectView json() { return new JSONObjectView(this); }

        public org.json.JSONObject toJson() {
            org.json.JSONObject o = new org.json.JSONObject();
            try {
                o.put("id", id);
                o.put("server_id", serverId);
                o.put("item_id", itemId);
                o.put("name", name);
                o.put("url", url);
                o.put("file_name", fileName);
                o.put("file_path", filePath);
                o.put("total", total);
                o.put("recv", recv);
                o.put("state", state);
                o.put("error", error);
                o.put("created_at", createdAt);
                org.json.JSONArray a = new org.json.JSONArray();
                for (Part p : parts) {
                    org.json.JSONObject po = new org.json.JSONObject();
                    po.put("start", p.start);
                    po.put("end", p.end);
                    po.put("done", p.done);
                    a.put(po);
                }
                o.put("parts", a);
                org.json.JSONObject h = new org.json.JSONObject();
                for (Map.Entry<String, String> e : headers.entrySet()) h.put(e.getKey(), e.getValue());
                o.put("headers", h);
            } catch (Exception ignored) {}
            return o;
        }

        public static Task fromJson(org.json.JSONObject o) {
            Task t = new Task();
            t.id = o.optString("id");
            t.serverId = o.optString("server_id");
            t.itemId = o.optString("item_id");
            t.name = o.optString("name");
            t.url = o.optString("url");
            t.fileName = o.optString("file_name");
            t.filePath = o.optString("file_path");
            t.total = o.optLong("total", -1);
            t.recv = o.optLong("recv", 0);
            t.state = o.optString("state", STATE_QUEUED);
            t.error = o.optString("error", "");
            t.createdAt = o.optLong("created_at", System.currentTimeMillis());
            org.json.JSONArray a = o.optJSONArray("parts");
            if (a != null) {
                for (int i = 0; i < a.length(); i++) {
                    org.json.JSONObject po = a.optJSONObject(i);
                    if (po == null) continue;
                    Part p = new Part();
                    p.start = po.optLong("start");
                    p.end = po.optLong("end");
                    p.done = po.optLong("done");
                    t.parts.add(p);
                }
            }
            org.json.JSONObject h = o.optJSONObject("headers");
            if (h != null) {
                Iterator<String> it = h.keys();
                while (it.hasNext()) {
                    String k = it.next();
                    t.headers.put(k, h.optString(k));
                }
            }
            return t;
        }
    }

    /** Trivial view helper so Task can render itself as JSON. */
    public static final class JSONObjectView {
        private final Task t;
        JSONObjectView(Task t) { this.t = t; }
        public org.json.JSONObject get() { return t.toJson(); }
    }

    public synchronized void init(File downloadDir, Listener l) {
        this.dir = downloadDir;
        if (!dir.exists()) dir.mkdirs();
        this.listener = l;
        int cores = Math.max(2, Math.min(6, Runtime.getRuntime().availableProcessors()));
        pool = Executors.newFixedThreadPool(cores, r -> {
            Thread th = new Thread(r, "dl-worker");
            th.setDaemon(true);
            return th;
        });
        loadIndex();
    }

    public File dir() { return dir; }

    private File indexPath() { return new File(dir, "_index.json"); }

    private void loadIndex() {
        try {
            File f = indexPath();
            if (!f.exists()) return;
            byte[] b = new byte[(int) f.length()];
            FileInputStream in = new FileInputStream(f);
            int off = 0, n;
            while (off < b.length && (n = in.read(b, off, b.length - off)) > 0) off += n;
            in.close();
            org.json.JSONArray a = new org.json.JSONArray(new String(b, 0, off, "UTF-8"));
            for (int i = 0; i < a.length(); i++) {
                org.json.JSONObject o = a.optJSONObject(i);
                if (o == null) continue;
                Task t = Task.fromJson(o);
                if (STATE_RUNNING.equals(t.state)) t.state = STATE_PAUSED;
                tasks.put(t.id, t);
                order.add(t.id);
            }
        } catch (Exception ignored) {}
    }

    private synchronized void saveIndex() {
        try {
            if (dir == null) return;
            org.json.JSONArray a = new org.json.JSONArray();
            for (String id : order) {
                Task t = tasks.get(id);
                if (t != null) a.put(t.toJson());
            }
            File f = indexPath();
            File tmp = new File(dir, "_index.tmp");
            FileOutputStream out = new FileOutputStream(tmp);
            out.write(a.toString().getBytes("UTF-8"));
            out.flush();
            out.close();
            if (f.exists() && !f.delete()) { /* best effort */ }
            tmp.renameTo(f);
        } catch (Exception ignored) {}
    }

    public List<Task> list() {
        List<Task> out = new ArrayList<>();
        for (String id : order) {
            Task t = tasks.get(id);
            if (t != null) out.add(t);
        }
        Collections.sort(out, (a, b) -> Long.compare(b.createdAt, a.createdAt));
        return out;
    }

    public Task get(String id) { return tasks.get(id); }

    public Task add(String serverId, String itemId, String name, String url,
                    Map<String, String> headers, String fileName) {
        Task t = new Task();
        t.id = UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        t.serverId = serverId;
        t.itemId = itemId;
        t.name = name;
        t.url = url;
        t.fileName = sanitize(fileName == null || fileName.isEmpty() ? name : fileName);
        if (t.fileName.isEmpty()) t.fileName = t.id;
        if (headers != null) t.headers.putAll(headers);
        t.filePath = new File(dir, t.fileName).getAbsolutePath();
        t.state = STATE_QUEUED;
        tasks.put(t.id, t);
        order.add(0, t.id);
        saveIndex();
        notifyChanged(t);
        start(t);
        return t;
    }

    private static String sanitize(String s) {
        StringBuilder sb = new StringBuilder();
        for (char c : s.toCharArray()) {
            if (c == '/' || c == '\\' || c == ':' || c == '*' || c == '?' || c == '"' ||
                    c == '<' || c == '>' || c == '|' || c < 32) sb.append('_');
            else sb.append(c);
        }
        String out = sb.toString().trim();
        if (out.length() > 150) out = out.substring(0, 150);
        return out;
    }

    public void pause(String id) {
        Task t = tasks.get(id);
        if (t == null) return;
        t.cancelRequested = true;
        t.state = STATE_PAUSED;
        closeRaf(t);
        saveIndex();
        notifyChanged(t);
    }

    public void resume(String id) {
        Task t = tasks.get(id);
        if (t == null || STATE_DONE.equals(t.state)) return;
        t.cancelRequested = false;
        t.state = STATE_QUEUED;
        start(t);
        notifyChanged(t);
    }

    public void cancel(String id) {
        Task t = tasks.get(id);
        if (t == null) return;
        t.cancelRequested = true;
        t.state = STATE_PAUSED;
        closeRaf(t);
        saveIndex();
        notifyChanged(t);
    }

    public void remove(String id, boolean deleteFile) {
        Task t = tasks.get(id);
        if (t == null) return;
        t.cancelRequested = true;
        closeRaf(t);
        if (deleteFile && t.filePath != null) {
            try { new File(t.filePath).delete(); } catch (Exception ignored) {}
            try { new File(t.filePath + ".parts").delete(); } catch (Exception ignored) {}
        }
        tasks.remove(id);
        order.remove(id);
        saveIndex();
        notifyChanged(t);
    }

    private void closeRaf(Task t) {
        synchronized (t.lock) {
            if (t.raf != null) {
                try { t.raf.close(); } catch (Exception ignored) {}
                t.raf = null;
            }
        }
    }

    private void notifyChanged(Task t) {
        if (listener != null && t != null) {
            try { listener.onUpdate(t); } catch (Exception ignored) {}
        }
    }

    /** Kick off (or resume) the segmented fetch. */
    private void start(Task t) {
        if (pool == null) return;
        pool.submit(() -> run(t));
    }

    private void run(Task t) {
        if (STATE_DONE.equals(t.state)) { notifyChanged(t); return; }
        t.state = STATE_RUNNING;
        t.error = "";
        t.cancelRequested = false;
        notifyChanged(t);
        try {
            // 1. Probe size + range support when we don't have it yet.
            if (t.total <= 0 || t.parts.isEmpty()) {
                long total = probe(t);
                if (t.cancelRequested || STATE_PAUSED.equals(t.state)) return;
                if (total <= 0) {
                    // Unknown length: single stream, no resume.
                    t.resumable = false;
                    downloadSingle(t);
                    return;
                }
                t.total = total;
                t.parts = plan(total);
                t.recv = 0;
                loadPartProgress(t);
                saveIndex();
                notifyChanged(t);
            }

            RandomAccessFile raf;
            synchronized (t.lock) {
                raf = new RandomAccessFile(t.filePath, "rw");
                t.raf = raf;
            }

            List<Part> todo = new ArrayList<>();
            for (Part p : t.parts) if (!p.complete()) todo.add(p);
            if (todo.isEmpty()) {
                finish(t);
                return;
            }

            // 2. Fan out over the remaining segments.
            Map<Part, Future<?>> futures = new LinkedHashMap<>();
            for (Part p : todo) {
                if (t.cancelRequested) break;
                futures.put(p, pool.submit(() -> fetchSegment(t, p)));
            }
            for (Future<?> f : futures.values()) {
                try { f.get(); } catch (Exception ignored) {}
            }

            if (t.cancelRequested || STATE_PAUSED.equals(t.state)) {
                persistParts(t);
                closeRaf(t);
                saveIndex();
                notifyChanged(t);
                return;
            }

            boolean all = true;
            for (Part p : t.parts) if (!p.complete()) { all = false; break; }
            if (all) finish(t);
            else {
                t.state = STATE_ERROR;
                t.error = t.error.isEmpty() ? "incomplete" : t.error;
                closeRaf(t);
                saveIndex();
                notifyChanged(t);
            }
        } catch (Throwable e) {
            t.state = STATE_ERROR;
            t.error = String.valueOf(e);
            closeRaf(t);
            saveIndex();
            notifyChanged(t);
        }
    }

    private void finish(Task t) throws IOException {
        long recv = 0;
        for (Part p : t.parts) recv += p.size();
        t.recv = recv > 0 ? recv : t.total;
        synchronized (t.lock) {
            if (t.raf != null) {
                try { t.raf.close(); } catch (Exception ignored) {}
                t.raf = null;
            }
        }
        t.state = STATE_DONE;
        saveIndex();
        notifyChanged(t);
    }

    private List<Part> plan(long total) {
        List<Part> list = new ArrayList<>();
        int n = SEGMENTS;
        if (total < MIN_SEGMENT_BYTES * 2) n = 1;
        else if (total < MIN_SEGMENT_BYTES * 4) n = 2;
        long chunk = total / n;
        long pos = 0;
        for (int i = 0; i < n; i++) {
            Part p = new Part();
            p.start = pos;
            p.end = (i == n - 1) ? total - 1 : pos + chunk - 1;
            p.done = 0;
            list.add(p);
            pos = p.end + 1;
        }
        return list;
    }

    private void loadPartProgress(Task t) {
        // A .parts side file holds "<index>:<done>" lines from a previous run.
        File pf = new File(t.filePath + ".parts");
        if (!pf.exists()) return;
        try {
            BufferedReader r = new BufferedReader(new FileReader(pf));
            String line;
            while ((line = r.readLine()) != null) {
                int c = line.indexOf(':');
                if (c <= 0) continue;
                int idx = Integer.parseInt(line.substring(0, c).trim());
                long done = Long.parseLong(line.substring(c + 1).trim());
                if (idx >= 0 && idx < t.parts.size()) t.parts.get(idx).done = done;
            }
            r.close();
        } catch (Exception ignored) {}
        long recv = 0;
        for (Part p : t.parts) recv += p.done;
        t.recv = recv;
    }

    private void persistParts(Task t) {
        try {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < t.parts.size(); i++) {
                sb.append(i).append(':').append(t.parts.get(i).done).append('\n');
            }
            FileOutputStream out = new FileOutputStream(t.filePath + ".parts");
            out.write(sb.toString().getBytes("UTF-8"));
            out.flush();
            out.close();
        } catch (Exception ignored) {}
    }

    private long probe(Task t) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(t.url.replace(" ", "%20")).openConnection(Proxy.NO_PROXY);
            c.setRequestMethod("GET");
            c.setConnectTimeout(20000);
            c.setReadTimeout(30000);
            c.setInstanceFollowRedirects(true);
            for (Map.Entry<String, String> e : t.headers.entrySet()) {
                if (e.getKey() == null || e.getValue() == null) continue;
                if (e.getKey().equalsIgnoreCase("Host")) continue;
                c.setRequestProperty(e.getKey(), e.getValue());
            }
            c.setRequestProperty("User-Agent",PlaybackUa.current());
            c.setRequestProperty("Range", "bytes=0-0");
            int code = c.getResponseCode();
            String cr = c.getHeaderField("Content-Range");
            long total = -1;
            if (cr != null) {
                int slash = cr.lastIndexOf('/');
                if (slash > 0) {
                    try { total = Long.parseLong(cr.substring(slash + 1).trim()); } catch (Exception ignored) {}
                }
                t.resumable = true;
            } else {
                String len = c.getHeaderField("Content-Length");
                if (len != null) {
                    try { total = Long.parseLong(len.trim()); } catch (Exception ignored) {}
                }
                t.resumable = (code == 206);
            }
            if (code != 206 && code < 200) t.resumable = false;
            return total;
        } catch (Exception e) {
            t.error = String.valueOf(e);
            return -1;
        } finally {
            if (c != null) try { c.disconnect(); } catch (Exception ignored) {}
        }
    }

    private void downloadSingle(Task t) {
        HttpURLConnection c = null;
        InputStream in = null;
        FileOutputStream out = null;
        try {
            c = (HttpURLConnection) new URL(t.url.replace(" ", "%20")).openConnection(Proxy.NO_PROXY);
            c.setConnectTimeout(20000);
            c.setReadTimeout(60000);
            c.setInstanceFollowRedirects(true);
            for (Map.Entry<String, String> e : t.headers.entrySet()) {
                if (e.getKey() == null || e.getValue() == null) continue;
                if (e.getKey().equalsIgnoreCase("Host")) continue;
                c.setRequestProperty(e.getKey(), e.getValue());
            }
            c.setRequestProperty("User-Agent",PlaybackUa.current());
            int code = c.getResponseCode();
            if (code >= 400) throw new IOException("HTTP " + code);
            long len = c.getContentLengthLong();
            t.total = len;
            in = new BufferedInputStream(c.getInputStream(), BUF);
            out = new FileOutputStream(t.filePath);
            byte[] buf = new byte[BUF];
            int n;
            long got = 0;
            long lastTick = 0;
            while ((n = in.read(buf)) > 0) {
                if (t.cancelRequested) return;
                out.write(buf, 0, n);
                got += n;
                t.recv = got;
                long now = System.currentTimeMillis();
                if (now - lastTick > 500) { lastTick = now; notifyChanged(t); }
            }
            t.state = STATE_DONE;
            saveIndex();
            notifyChanged(t);
        } catch (Exception e) {
            t.state = STATE_ERROR;
            t.error = String.valueOf(e);
            saveIndex();
            notifyChanged(t);
        } finally {
            Util.close(in);
            Util.close(out);
            if (c != null) try { c.disconnect(); } catch (Exception ignored) {}
        }
    }

    private void fetchSegment(Task t, Part p) {
        HttpURLConnection c = null;
        InputStream in = null;
        try {
            long from = p.start + p.done;
            long to = p.end;
            if (from > to) { p.done = p.size(); return; }
            c = (HttpURLConnection) new URL(t.url.replace(" ", "%20")).openConnection(Proxy.NO_PROXY);
            c.setRequestMethod("GET");
            c.setConnectTimeout(20000);
            c.setReadTimeout(60000);
            c.setInstanceFollowRedirects(true);
            for (Map.Entry<String, String> e : t.headers.entrySet()) {
                if (e.getKey() == null || e.getValue() == null) continue;
                if (e.getKey().equalsIgnoreCase("Host")) continue;
                c.setRequestProperty(e.getKey(), e.getValue());
            }
            c.setRequestProperty("User-Agent",PlaybackUa.current());
            c.setRequestProperty("Range", "bytes=" + from + "-" + to);
            int code = c.getResponseCode();
            if (code >= 400) throw new IOException("HTTP " + code + " for " + from + "-" + to);
            in = new BufferedInputStream(c.getInputStream(), BUF);
            byte[] buf = new byte[BUF];
            int n;
            long lastTick = 0;
            while ((n = in.read(buf)) > 0) {
                if (t.cancelRequested) return;
                synchronized (t.lock) {
                    if (t.raf == null) return;
                    t.raf.seek(from);
                    t.raf.write(buf, 0, n);
                }
                from += n;
                p.done += n;
                synchronized (t) { t.recv += n; }
                long now = System.currentTimeMillis();
                if (now - lastTick > 400) { lastTick = now; notifyChanged(t); }
                if (from > to) break;
            }
            persistParts(t);
        } catch (Exception e) {
            t.error = String.valueOf(e);
        } finally {
            Util.close(in);
            if (c != null) try { c.disconnect(); } catch (Exception ignored) {}
        }
    }
}
