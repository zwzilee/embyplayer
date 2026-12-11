package com.yamada.embypocket;

import java.util.ArrayDeque;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Collections;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;

/** Android-free playback protocol/state machine. No Activity/backend is retained by the worker. */
public final class PlaybackReport {
    /** Runs on the reporting worker after all events already queued have completed their HTTP attempt.
     * Caller must post UI work to main; this is ordering, not a guarantee that an offline server saved data. */
    public static void runAfterPending(Runnable task) { PROCESS.afterPending(task); }
    interface Transport { void send(String endpoint, Map<String, Object> body); }

    static final Dispatcher PROCESS = new Dispatcher(Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "playback-report");
        t.setDaemon(true);
        return t;
    }));

    /** One process-wide FIFO: old Stopped cannot overtake new Playing. Only adjacent heartbeats coalesce. */
    static final class Dispatcher {
        private final Executor executor;
        private final ArrayDeque<Event> pending = new ArrayDeque<>();
        private boolean draining;
        Dispatcher(Executor executor) { this.executor = executor; }
        synchronized void enqueue(Event event) {
            Event last = pending.peekLast();
            if (event.heartbeat && last != null && last.heartbeat && last.owner == event.owner) {
                pending.removeLast();
            }
            pending.addLast(event);
            if (!draining) {
                draining = true;
                executor.execute(this::drain);
            }
        }
        synchronized void afterPending(Runnable task) {
            enqueue(new Event(task));
        }
        private void drain() {
            for (;;) {
                Event event;
                synchronized (this) {
                    event = pending.pollFirst();
                    if (event == null) { draining = false; return; }
                }
                try {
                    if (event.barrier != null) event.barrier.run();
                    else event.transport.send(event.endpoint, event.body);
                }
                catch (Exception ignored) { /* Transport logs only status, never a URL/credential. */ }
            }
        }
    }

    private static final class Event {
        final PlaybackReport owner;
        final Transport transport;
        final String endpoint;
        final Map<String, Object> body;
        final boolean heartbeat;
        final Runnable barrier;
        Event(Runnable barrier) {
            this.owner = null; this.transport = null; this.endpoint = null;
            this.body = null; this.heartbeat = false; this.barrier = barrier;
        }
        Event(PlaybackReport owner, String endpoint, Map<String, Object> body, boolean heartbeat) {
            this.barrier = null;
            this.owner = owner; this.transport = owner.transport; this.endpoint = endpoint;
            this.body = Collections.unmodifiableMap(new LinkedHashMap<>(body));
            this.heartbeat = heartbeat;
        }
    }

    private final Dispatcher dispatcher;
    private final Transport transport;
    private final String userId, itemId, sourceId, playSessionId, liveStreamId, playMethod;
    private boolean started, stopped, lastPaused;
    private long lastMs, runtimeMs;

    synchronized void duration(long ms) { if (ms > 0) runtimeMs = ms; }

    PlaybackReport(Dispatcher dispatcher, Transport transport, String userId, String itemId,
                   String sourceId, String playSessionId, String liveStreamId, String playMethod) {
        this.dispatcher = dispatcher; this.transport = transport;
        this.userId = value(userId); this.itemId = value(itemId); this.sourceId = value(sourceId);
        this.playSessionId = value(playSessionId); this.liveStreamId = value(liveStreamId);
        this.playMethod = method(playMethod);
    }

    static String method(String value) {
        return "Transcode".equals(value) || "DirectPlay".equals(value) ? value : "DirectStream";
    }
    private static String value(String s) { return s == null ? "" : s; }
    static long ticks(long ms) {
        return ms <= 0 ? 0 : ms > Long.MAX_VALUE / 10000L ? Long.MAX_VALUE : ms * 10000L;
    }

    private Map<String, Object> common(long ms) {
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("ItemId", itemId);
        // User binding is provided by the frozen authenticated transport, NOT a Sessions body UserId.
        // Emby/Jellyfin PlaybackProgressInfo do not define a UserId field.
        if (!sourceId.isEmpty()) b.put("MediaSourceId", sourceId);
        if (!playSessionId.isEmpty()) b.put("PlaySessionId", playSessionId);
        if (!liveStreamId.isEmpty()) b.put("LiveStreamId", liveStreamId);
        b.put("PositionTicks", ticks(ms));
        return b;
    }
    private Map<String, Object> playing(long ms, boolean paused, boolean canSeek, boolean muted) {
        Map<String, Object> b = common(ms);
        b.put("IsPaused", paused); b.put("CanSeek", canSeek); b.put("IsMuted", muted);
        b.put("PlayMethod", playMethod);
        if (runtimeMs > 0) b.put("RunTimeTicks", ticks(runtimeMs));
        return b;
    }

    synchronized void start(long ms, boolean paused, boolean canSeek, boolean muted) {
        if (started || stopped || userId.isEmpty() || itemId.isEmpty()) return;
        started = true; lastPaused = paused; lastMs = Math.max(0, ms);
        dispatcher.enqueue(new Event(this, "Sessions/Playing", playing(ms, paused, canSeek, muted), false));
    }

    synchronized void progress(long ms, boolean paused, boolean canSeek, boolean muted, boolean force) {
        if (!started || stopped) return;
        boolean changed = paused != lastPaused;
        Map<String, Object> b = playing(ms, paused, canSeek, muted);
        b.put("EventName", changed ? (paused ? "Pause" : "Unpause") : "TimeUpdate");
        lastPaused = paused; lastMs = Math.max(0, ms);
        dispatcher.enqueue(new Event(this, "Sessions/Playing/Progress", b, !force && !changed));
    }

    synchronized void stop(long ms, boolean failed) {
        if (!started || stopped) return;
        stopped = true; lastMs = Math.max(0, ms);
        Map<String, Object> b = common(lastMs);
        b.put("Failed", failed);
        dispatcher.enqueue(new Event(this, "Sessions/Playing/Stopped", b, false));
    }
    /** Called only at playback exit/end; send required session handshake and final position together. */
    synchronized void finish(long ms,boolean paused,boolean canSeek,boolean muted,boolean failed) {
        if(stopped) return;
        if(!started) start(ms,paused,canSeek,muted);
        stop(ms,failed);
    }
    synchronized boolean isStopped() { return stopped; }
    synchronized boolean isStarted() { return started; }
}
