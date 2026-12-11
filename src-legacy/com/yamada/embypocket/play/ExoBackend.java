package com.yamada.embypocket.play;

import android.content.Context;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.net.Uri;
import android.view.Gravity;
import android.view.SurfaceView;
import android.view.ViewGroup;
import android.widget.FrameLayout;

import java.util.Map;

/**
 * Playback core for the legacy (API 14+) build.
 *
 * It keeps the ExoBackend class name so PlayerActivity and its preload call sites
 * compile unchanged, but everything below runs on the platform MediaPlayer: HTTP
 * progressive and the codecs the ROM's own decoder supports. Track switching,
 * external subtitles and queueing the next item are not available; the callers
 * already treat those as optional.
 */
public class ExoBackend extends PlaybackBackend {

    private final Context context;
    private SurfaceView surface;
    private boolean surfaceReady;
    private Runnable pendingOpen;
    private MediaPlayer player;
    private float volume = 1f;
    private float speed = 1f;
    private String externalSubUrl;
    private String externalSubLang;

    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            if (player == null || !prepared) return;
            try {
                long pos = player.getCurrentPosition();
                long dur = player.getDuration();
                if (dur > 0) durationMs = dur;
                listener.onProgress(pos, durationMs);
            } catch (Throwable ignored) {
            }
            ui.postDelayed(this, 500);
        }
    };

    public ExoBackend(Context context, ViewGroup container, Listener listener) {
        super(container, listener);
        this.context = context;
    }

    @Override
    public String id() {
        return "exo";
    }

    @Override
    public String displayName() {
        return "系统播放器";
    }

    @Override
    public void open(String url, Map<String, String> headers, long startPositionMs, String title) {
        stopPlayer();
        android.util.Log.i("EP_MP", "open " + url);
        final long startAt = startPositionMs;
        final String t = title;
        pendingOpen = () -> doOpen(url, startAt, t);
        ensureSurface();
        if (surfaceReady) flushPending();
    }

    private void doOpen(String url, long startAt, String title) {
        try {
            if (surface == null || !surfaceReady) return;
            player = new MediaPlayer();
            player.setOnPreparedListener(mp -> {
                prepared = true;
                try {
                    durationMs = mp.getDuration();
                } catch (Throwable ignored) {
                }
                if (startAt > 0) mp.seekTo((int) startAt);
                listener.onPrepared(durationMs);
                listener.onTracks(0, 0, 0);
                listener.onInfo("系统播放器 · " + (title == null ? "" : title));
                try {
                    mp.start();
                } catch (Throwable ignored) {
                }
                ui.post(ticker);
            });
            player.setOnCompletionListener(mp -> {
                prepared = false;
                listener.onEnded();
            });
            player.setOnErrorListener((mp, what, extra) -> {
                prepared = false;
                android.util.Log.i("EP_MP", "error what=" + what + " extra=" + extra);
                listener.onError("播放失败（" + what + "," + extra + "）");
                return true;
            });
            player.setOnVideoSizeChangedListener((mp, w, h) -> listener.onVideoSize(w, h));
            player.setAudioStreamType(AudioManager.STREAM_MUSIC);
            player.setDisplay(surface.getHolder());
            player.setVolume(volume, volume);
            player.setDataSource(url);
            player.prepareAsync();
        } catch (Throwable t) {
            android.util.Log.i("EP_MP", "open failed: " + t);
            listener.onError("播放失败（" + t.getMessage() + "）");
        }
    }

    private void ensureSurface() {
        if (surface != null) return;
        surface = new SurfaceView(context);
        surface.getHolder().addCallback(new android.view.SurfaceHolder.Callback() {
            @Override
            public void surfaceCreated(android.view.SurfaceHolder holder) {
                surfaceReady = true;
                flushPending();
            }

            @Override
            public void surfaceChanged(android.view.SurfaceHolder holder, int format, int w, int h) {
            }

            @Override
            public void surfaceDestroyed(android.view.SurfaceHolder holder) {
                surfaceReady = false;
            }
        });
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        lp.gravity = Gravity.CENTER;
        container.addView(surface, lp);
    }

    private void flushPending() {
        Runnable r = pendingOpen;
        pendingOpen = null;
        if (r != null) ui.post(r);
    }

    @Override
    public void play() {
        try {
            if (player != null) player.start();
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void pause() {
        try {
            if (player != null && player.isPlaying()) player.pause();
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void seekTo(long positionMs) {
        try {
            if (player != null) player.seekTo((int) positionMs);
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void setSpeed(float s) {
        speed = s;
        // PlaybackParams arrived in API 23; older ROMs simply play at 1x.
    }

    @Override
    public void setVolume(float v) {
        volume = v;
        try {
            if (player != null) player.setVolume(v, v);
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void selectAudioTrack(int index) {
    }

    @Override
    public void selectSubtitle(int index) {
    }

    @Override
    public void setSubtitleEnabled(boolean enabled) {
    }

    @Override
    public boolean isPlaying() {
        try {
            return player != null && player.isPlaying();
        } catch (Throwable t) {
            return false;
        }
    }

    @Override
    public long positionMs() {
        try {
            return player == null ? 0 : player.getCurrentPosition();
        } catch (Throwable t) {
            return 0;
        }
    }

    @Override
    public void setVideoLayout(String mode) {
        if (surface == null) return;
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) surface.getLayoutParams();
        if (lp == null) return;
        if ("crop".equals(mode)) {
            lp.gravity = Gravity.FILL;
        } else {
            lp.gravity = Gravity.CENTER;
            lp.width = ViewGroup.LayoutParams.MATCH_PARENT;
            lp.height = ViewGroup.LayoutParams.MATCH_PARENT;
        }
        surface.setLayoutParams(lp);
    }

    /* --- optional surface used by PlayerActivity, all no-ops here --- */

    public void setExternalSubtitle(String url, String lang) {
        externalSubUrl = url;
        externalSubLang = lang;
    }

    public boolean appendNext(String url, String title) {
        return false;
    }

    public boolean seekToAppendedNext() {
        return false;
    }

    @Override
    public void release() {
        stopPlayer();
        prepared = false;
        super.release();
    }

    private void stopPlayer() {
        pendingOpen = null;
        ui.removeCallbacks(ticker);
        try {
            if (player != null) {
                player.reset();
                player.release();
            }
        } catch (Throwable ignored) {
        }
        player = null;
        prepared = false;
        if (surface != null) {
            try {
                container.removeView(surface);
            } catch (Throwable ignored) {
            }
            surface = null;
        }
    }
}
