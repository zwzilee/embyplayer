package com.yamada.embypocket;

/** Pixel geometry of the two bottom controls. No view or renderer dependency. */
final class NavChromeGeometry {
    static final int MATCH_PARENT = -1;
    final int expandedWidth, compactWidth, barHeight, barStart, barEnd, barBottom;
    final int searchSize, searchEnd, occupiedBottom;
    final boolean rtl;

    NavChromeGeometry(float density, int width, int systemStart, int systemEnd, int systemBottom,
                      boolean full, float height, float margin, float bottom, int tabCount, boolean rtl) {
        this.rtl = rtl;
        int available = Math.max(2, width - systemStart - systemEnd);
        int gap = Math.min(dp(density, 8f), available / 8);
        int endPad = full ? gap : 0;
        // Keep equal heights while preserving 48dp tabs wherever the viewport can fit them.
        int minTab = dp(density, 48f);
        int usable = available - gap - endPad;
        int allowedHeight = Math.min(usable / 2, Math.max(minTab, usable - minTab * tabCount));
        barHeight = Math.min(dp(density, Math.max(48f, height)), allowedHeight);
        compactWidth = searchSize = barHeight;
        int reserve = searchSize + gap + endPad;
        int wanted = Math.max(compactWidth, minTab * tabCount);
        int side = full ? 0 : Math.min(dp(density, margin), Math.max(0, (available - reserve - wanted) / 2));
        barStart = systemStart + side;
        barEnd = systemEnd + side + reserve;
        searchEnd = systemEnd + side + endPad;
        expandedWidth = available - 2 * side - reserve;
        barBottom = systemBottom + (full ? 0 : dp(density, bottom));
        occupiedBottom = barBottom + barHeight;
    }

    /** A single curve sampled forwards or backwards, including after a mid-flight reversal. */
    static float ease(float phase) {
        float t = Math.max(0f, Math.min(1f, phase));
        return t * t * (3f - 2f * t);
    }

    int opticalWidth(float reveal) {
        return Math.round(compactWidth + (expandedWidth - compactWidth) * reveal);
    }

    float compactCenter(int stripWidth) {
        return rtl ? stripWidth - compactWidth * .5f : compactWidth * .5f;
    }

    private static int dp(float density, float value) { return Math.max(0, Math.round(density * value)); }
}
