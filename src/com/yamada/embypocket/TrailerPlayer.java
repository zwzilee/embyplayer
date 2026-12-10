package com.yamada.embypocket;

import android.content.Context;
import android.graphics.Color;
import android.net.Uri;
import android.view.Gravity;
import android.view.SurfaceView;
import android.view.ViewGroup;
import android.widget.FrameLayout;

import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.Player;
import androidx.media3.datasource.DefaultDataSource;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.exoplayer.source.MediaSource;
import androidx.media3.exoplayer.source.MergingMediaSource;

/**
 * Plays a trailer inside an arbitrary container: a direct file, or a resolved YouTube clip whose
 * video and audio arrive as two separate URLs (merged here so it plays like a single file).
 */
final class TrailerPlayer {

    private final Context context;
    private final FrameLayout host;
    private final SurfaceView surface;
    private ExoPlayer player;
    /** Bumped by stop(); a queued start whose generation is stale must do nothing. */
    private volatile int generation;
    private android.view.View cover;
    private Runnable onEnded;
    private boolean muted = true;

    TrailerPlayer(Context context, ViewGroup parent) {
        this.context = context.getApplicationContext();
        host = new FrameLayout(context);
        host.setBackgroundColor(Color.BLACK);
        host.setVisibility(android.view.View.GONE);
        surface = new SurfaceView(context);
        host.addView(surface, new FrameLayout.LayoutParams(-1, -1));
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER);
        parent.addView(host, lp);
    }

    /** The view this player draws into; add it to the page and manage its z-order. */
    android.view.View view() { return host; }

    void setMuted(boolean value) {
        muted = value;
        if (player != null) player.setVolume(value ? 0f : 1f);
    }

    void setOnEnded(Runnable callback) { onEnded = callback; }

    boolean isPlaying() { return player != null && player.isPlaying(); }

    /** Plays a YouTube watch URL, resolving it first on a worker thread. */
    void playYouTube(final String videoId) {
        final int mine = ++generation;
        new Thread(() -> {
            YouTubeStream.Resolved clip =
                    YouTubeStream.resolve(context, videoId);
            post(() -> {
                if (mine != generation) return;      // stopped while resolving
                if (clip == null || clip.videoUrl.isEmpty()) {
                    stop();
                    if (onEnded != null) onEnded.run();
                    return;
                }
                play(clip.videoUrl, clip.audioUrl);
            });
        }, "detail-trailer").start();
    }

    /** Plays a single progressive URL, optionally merging a separate audio track. */
    void play(final String videoUrl, final String audioUrl) {
        final int mine = generation;   // do not bump: stop() alone invalidates a queued start
        post(() -> {
            if (mine != generation) return;
            try {
                DefaultDataSource.Factory data = new DefaultDataSource.Factory(context);
                DefaultMediaSourceFactory factory = new DefaultMediaSourceFactory(data);
                MediaSource merged = factory.createMediaSource(new MediaItem.Builder()
                        .setUri(Uri.parse(videoUrl))
                        .setMimeType(MimeTypes.VIDEO_MP4)
                        .build());
                if (audioUrl != null && !audioUrl.isEmpty()) {
                    merged = new MergingMediaSource(merged,
                            factory.createMediaSource(new MediaItem.Builder()
                                    .setUri(Uri.parse(audioUrl))
                                    .setMimeType(MimeTypes.AUDIO_AAC)
                                    .build()));
                }
                stopPlayer();
                ExoPlayer exo = new ExoPlayer.Builder(context).build();
                exo.setAudioAttributes(new androidx.media3.common.AudioAttributes.Builder()
                        .setUsage(C.USAGE_MEDIA)
                        .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                        .build(), false);
                exo.setVolume(muted ? 0f : 1f);
                exo.addListener(new Player.Listener() {
                    @Override public void onPlaybackStateChanged(int state) {
                        if (state == Player.STATE_ENDED) {
                            stop();
                            if (onEnded != null) onEnded.run();
                        }
                    }
                    @Override public void onPlayerError(androidx.media3.common.PlaybackException e) {
                        stop();
                        if (onEnded != null) onEnded.run();
                    }
                });
                exo.setMediaSource(merged);
                exo.setVideoScalingMode(C.VIDEO_SCALING_MODE_SCALE_TO_FIT_WITH_CROPPING);
                exo.setVideoSurfaceView(surface);
                exo.prepare();
                exo.setPlayWhenReady(true);
                player = exo;
                host.setVisibility(android.view.View.VISIBLE);
                if (cover != null) cover.setVisibility(android.view.View.INVISIBLE);
            } catch (Throwable ignored) {
                stop();
            }
        });
    }

    private void post(Runnable r) {
        host.post(r);
    }

    private void stopPlayer() {
        if (player != null) {
            try { player.release(); } catch (Throwable ignored) {}
            player = null;
        }
    }

    /** Artwork painted above the surface; it must step aside while a clip is playing. */
    void setCoverView(android.view.View view) { cover = view; }

    void stop() {
        generation++;                 // invalidate any start that is still queued
        stopPlayer();
        host.setVisibility(android.view.View.GONE);
        if (cover != null) cover.setVisibility(android.view.View.VISIBLE);
    }

    void release() {
        stop();
        try {
            ViewGroup parent = (ViewGroup) host.getParent();
            if (parent != null) parent.removeView(host);
        } catch (Throwable ignored) {}
    }
}
