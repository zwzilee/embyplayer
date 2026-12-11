package com.yamada.embypocket.play;

import android.os.Handler;
import android.os.Looper;
import android.view.ViewGroup;

/**
 * Common surface for the two built-in playback cores.
 *
 * PlayerActivity owns the chrome (seek bar, track pickers, speed, subtitles) and
 * drives whichever backend the user picked in Settings. A backend only has to
 * take a URL + headers, render into the container, and call the listener back.
 */
public abstract class PlaybackBackend {

    public interface Listener {
        void onPrepared(long durationMs);

        void onProgress(long positionMs, long durationMs);

        void onEnded();

        void onError(String message);

        void onTracks(int videoCount, int audioCount, int subCount);

        void onSubtitleText(String text);

        void onVideoSize(int width, int height);

        /** Human readable kernel name shown in the info panel. */
        void onInfo(String text);
    }

    protected final ViewGroup container;
    protected final Listener listener;
    protected final Handler ui = new Handler(Looper.getMainLooper());

    protected boolean prepared;
    protected long durationMs;

    protected PlaybackBackend(ViewGroup container, Listener listener) {
        this.container = container;
        this.listener = listener;
    }

    /** core id, matches the Settings preference value. */
    public abstract String id();

    public abstract String displayName();

    public abstract void open(String url, java.util.Map<String, String> headers,
                              long startPositionMs, String title);

    public abstract void play();

    /** Start caching the next item ahead of time. Cores without such a sink return false. */
    public boolean preloadNext(android.net.Uri uri, java.util.Map<String, String> headers, long durationUs) {
        return false;
    }

    public abstract void pause();

    public abstract void seekTo(long positionMs);

    public abstract void setSpeed(float speed);

    public abstract void setVolume(float volume);

    /** 0 = off, -1 = first matching. */
    public abstract void selectAudioTrack(int index);

    public abstract void selectSubtitle(int index);

    public abstract void setSubtitleEnabled(boolean enabled);

    public abstract boolean isPlaying();

    public abstract long positionMs();

    /**
     * fit (default), crop, ratio16_9 or ratio4_3. Unknown/null modes fall back to fit.
     * Explicit ratios override the source display aspect, then contain it in the box.
     */
    public void setVideoLayout(String mode) {
        // Safe no-op for third-party/older backends implementing this API.
    }

    /** Waiting for playable media, not a user-requested pause. */
    public boolean isBuffering() {
        return false;
    }

    /** Playback-input bytes/second (not bits/second or device-wide traffic). */
    public long networkBytesPerSecond() {
        return 0;
    }

    /** Absolute buffered end on the playback timeline, in milliseconds. */
    public long bufferedPositionMs() {
        return 0;
    }

    public long getDuration() {
        return durationMs;
    }

    public void release() {
        prepared = false;
    }

    /** Video width/height, or null when unknown. */
    public String technicalInfo() {
        return "";
    }
}
