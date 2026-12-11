package com.yamada.embypocket;

import android.content.Context;
import android.media.MediaPlayer;
import android.net.Uri;
import android.view.Gravity;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;

/**
 * Hero clip player for the legacy build: platform MediaPlayer, no media3.
 * YouTube clips are skipped — 4.x cannot negotiate TLS with YouTube's endpoints,
 * and shipping a WebView trailer would flash an error page inside the hero.
 */
final class TrailerPlayer {

    private final Context context;
    private final ViewGroup parent;
    private SurfaceView surface;
    private MediaPlayer player;
    private View cover;
    private boolean muted;

    TrailerPlayer(Context context, ViewGroup parent) {
        this.context = context;
        this.parent = parent;
    }

    void setCoverView(View v) {
        cover = v;
    }

    void setMuted(boolean m) {
        muted = m;
        try {
            if (player != null) player.setVolume(m ? 0f : 1f, m ? 0f : 1f);
        } catch (Throwable ignored) {
        }
    }

    void play(String url, String hint) {
        stop();
        if (url == null || url.isEmpty()) return;
        try {
            if (surface == null) {
                surface = new SurfaceView(context);
                FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
                lp.gravity = Gravity.FILL;
                parent.addView(surface, 0, lp);
            }
            player = new MediaPlayer();
            player.setAudioStreamType(android.media.AudioManager.STREAM_MUSIC);
            player.setDataSource(context, Uri.parse(url));
            player.setDisplay(surface.getHolder());
            player.setLooping(true);
            player.setVolume(muted ? 0f : 1f, muted ? 0f : 1f);
            player.setOnPreparedListener(mp -> {
                try {
                    mp.start();
                    if (cover != null) cover.setVisibility(View.GONE);
                } catch (Throwable ignored) {
                }
            });
            player.setOnErrorListener((mp, what, extra) -> {
                stop();
                return true;
            });
            player.prepareAsync();
        } catch (Throwable t) {
            stop();
        }
    }

    void playYouTube(String id) {
        // Not supported on this build.
    }

    void stop() {
        try {
            if (player != null) {
                player.stop();
                player.release();
            }
        } catch (Throwable ignored) {
        }
        player = null;
        if (cover != null) cover.setVisibility(View.VISIBLE);
    }

    void release() {
        stop();
        if (surface != null) {
            try {
                parent.removeView(surface);
            } catch (Throwable ignored) {
            }
            surface = null;
        }
    }
}
