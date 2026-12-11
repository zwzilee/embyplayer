package com.yamada.embypocket;

/** Limits for a full-window search page, independent of the home navigation row. */
final class SearchFrameGeometry {
    private SearchFrameGeometry() {}

    /** System and IME insets share a screen boundary. ADJUST_RESIZE may already cover it. */
    static int bottomOverlap(int fullWindowBottom, int overlayBottom, int nav, int ime) {
        int inset = Math.max(0, Math.max(nav, ime));
        int resizedBy = Math.max(0, fullWindowBottom - overlayBottom);
        return Math.max(0, inset - resizedBy);
    }

    static int columns(int width, int gap, int preferredWidth) {
        return Math.max(1, Math.min(6, (width + gap) / Math.max(1, preferredWidth + gap)));
    }
}
