package com.yamada.embypocket;

/**
 * Touch classification for the player surface. Pure math, no Android types, so
 * the mapping can be asserted on a plain JVM.
 *
 * Zones: left half = rewind / brightness, right half = forward / volume.
 * Horizontal drag anywhere scrubs the timeline.
 *
 * Mapping ported from findroid (GPL-3.0) PlayerGestureHelper: horizontal drag
 * decides the mode only when |dx| clearly beats |dy|, vertical drag splits on
 * the mid-line, and a hold only fires when the finger never travelled. The
 * seek scale keeps their 90ms-per-pixel feel, clamped to 1-10 minutes across
 * the screen width so a 2h film is not a 30s sweep.
 */
final class PlayerGestures {

    static final int NONE = 0;
    static final int SEEK = 1;
    static final int BRIGHTNESS = 2;
    static final int VOLUME = 3;
    static final int HOLD_BACK = 4;
    static final int HOLD_FORWARD = 5;

    private final int slop;
    private int mode = NONE;
    private int side;
    private float downX, downY;
    private boolean moved;

    PlayerGestures(int slop) {
        this.slop = Math.max(2, slop);
    }

    void begin(float x, float y, int width) {
        downX = x;
        downY = y;
        mode = NONE;
        moved = false;
        side = x < width / 2f ? 0 : 1;
    }

    int side() { return side; }
    int mode() { return mode; }
    boolean moved() { return moved; }

    /** Classify once the finger passes the touch slop; returns the current mode. */
    int move(float x, float y, int width, int height) {
        if (mode == HOLD_BACK || mode == HOLD_FORWARD) return mode;
        float dx = x - downX, dy = y - downY;
        if (!moved) {
            if (Math.hypot(dx, dy) < slop) return mode;
            moved = true;
        }
        if (mode == NONE) {
            mode = Math.abs(dx) > Math.abs(dy) * 1.15f ? SEEK
                    : (side == 0 ? BRIGHTNESS : VOLUME);
        }
        return mode;
    }

    /** Fired by the long-press timeout: only when the finger never travelled. */
    boolean longPress() {
        if (mode != NONE || moved) return false;
        mode = side == 0 ? HOLD_BACK : HOLD_FORWARD;
        return true;
    }

    void cancel() {
        mode = NONE;
        moved = false;
    }

    /** How much timeline one full screen width covers: 10% of the film, 1–10 min. */
    static long seekSpan(long durationMs) {
        if (durationMs <= 0L) return 180_000L;
        return Math.max(60_000L, Math.min(600_000L, durationMs / 10L));
    }

    /** Positive ms when dragging right (later), negative when dragging left. */
    static long seekDelta(float dx, int width, long durationMs) {
        if (width <= 0) return 0L;
        return Math.round((dx / width) * seekSpan(durationMs));
    }

    /** Signed 0..1 sweep for a vertical drag; up is positive. */
    static float fraction(float dy, int height) {
        if (height <= 0) return 0f;
        float f = -dy / height;
        return Math.max(-1f, Math.min(1f, f));
    }

    static int clampPercent(float value) {
        return Math.round(Math.max(0f, Math.min(1f, value)) * 100f);
    }
}