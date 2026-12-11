package com.yamada.embypocket.play;

/** Pure-Java display-aspect math, shared by the backends and JVM checks. */
public final class VideoAspect {
    private VideoAspect() {}

    public static String normalizeMode(String mode) {
        return "crop".equals(mode) || "ratio16_9".equals(mode) || "ratio4_3".equals(mode)
                ? mode : "fit";
    }

    /** Display aspect, including anamorphic pixels and remaining decoder rotation. */
    public static double sourceRatio(int width, int height, double pixelAspect, int rotation) {
        if (width <= 0 || height <= 0) return 0;
        if (!(pixelAspect > 0) || Double.isInfinite(pixelAspect) || Double.isNaN(pixelAspect)) {
            pixelAspect = 1;
        }
        double ratio = width * pixelAspect / height;
        int degrees = ((rotation % 360) + 360) % 360;
        if (degrees == 90 || degrees == 270) ratio = 1 / ratio;
        return ratio > 0 && !Double.isInfinite(ratio) && !Double.isNaN(ratio) ? ratio : 0;
    }

    public static double displayRatio(String mode, double sourceRatio) {
        if ("ratio16_9".equals(mode)) return 16.0 / 9;
        if ("ratio4_3".equals(mode)) return 4.0 / 3;
        return sourceRatio;
    }

    /** Centered child bounds; crop deliberately exceeds the box and must be clipped. */
    public static Bounds measure(int boxWidth, int boxHeight, double sourceRatio, String mode) {
        if (boxWidth <= 0 || boxHeight <= 0) return new Bounds(0, 0, 0, 0);
        double ratio = displayRatio(mode, sourceRatio);
        if (!(ratio > 0) || Double.isNaN(ratio) || Double.isInfinite(ratio)) {
            ratio = (double) boxWidth / boxHeight;
        }
        boolean crop = "crop".equals(mode);
        double width = boxWidth, height = width / ratio;
        if ((crop && height < boxHeight) || (!crop && height > boxHeight)) {
            height = boxHeight;
            width = height * ratio;
        }
        int w = dimension(width), h = dimension(height);
        if (crop) {
            w = Math.max(boxWidth, w);
            h = Math.max(boxHeight, h);
        } else {
            w = Math.min(boxWidth, w);
            h = Math.min(boxHeight, h);
        }
        return new Bounds(w, h, (boxWidth - w) / 2, (boxHeight - h) / 2);
    }

    private static int dimension(double value) {
        return (int) Math.max(1, Math.min(Integer.MAX_VALUE, Math.round(value)));
    }

    public static final class Bounds {
        public final int width, height, left, top;
        private Bounds(int width, int height, int left, int top) {
            this.width = width;
            this.height = height;
            this.left = left;
            this.top = top;
        }
    }
}
